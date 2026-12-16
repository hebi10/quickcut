"""Trusted, test-only verification boundary for QuickCut. No public HTTP listener."""

import hashlib
from http.client import HTTPSConnection, HTTPException
import json
import re
import sqlite3
from datetime import datetime, timezone
from urllib.parse import quote

PRODUCT = "quickcut_ad_free"
PERMANENT = "quickcut_ad_free_lifetime"
ROOT = "/androidpublisher/v3/applications/com.hebi.quickcut/purchases/"
RETRY = {"status": "retry"}
FREE = {"status": "free"}


class Publisher:
    """Inject a server-side short-lived OAuth provider. Never accept credentials from Android."""

    def __init__(self, oauth, connect=HTTPSConnection):
        self.oauth = oauth
        self.connect = connect

    def _send(self, method, suffix):
        connection = self.connect("androidpublisher.googleapis.com", timeout=8)
        try:
            connection.request(method, ROOT + suffix, b"{}" if method == "POST" else None,
                               {"Authorization": "Bearer " + self.oauth(),
                                "Content-Type": "application/json"})
            response = connection.getresponse()
            if response.status not in (200, 204):
                raise OSError("Publisher request failed")
            if method == "GET":
                return json.loads(response.read(65536))
        finally:
            connection.close()

    def get(self, token):
        return self._send("GET", "subscriptionsv2/tokens/" + quote(token, safe=""))

    def acknowledge(self, token):
        self._send("POST", f"subscriptions/{PRODUCT}/tokens/{quote(token, safe='')}:acknowledge")

    def get_product(self, token):
        return self._send("GET", "productsv2/tokens/" + quote(token, safe=""))

    def acknowledge_product(self, token):
        self._send("POST", f"products/{PERMANENT}/tokens/{quote(token, safe='')}:acknowledge")


def _hash(token):
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _valid_token(token):
    return isinstance(token, str) and 0 < len(token) <= 4096 and token.isprintable() and (
        not any(c.isspace() for c in token) and token not in {".", ".."})


def _record(db, account, key, previous, expiry):
    # A unique token cannot move between accounts. Persist the grant and retire its
    # predecessor before acknowledgement. Only a fresh Publisher lookup may restore.
    with db:
        db.execute("""CREATE TABLE IF NOT EXISTS purchases (
            digest TEXT PRIMARY KEY, owner TEXT NOT NULL, expires INTEGER NOT NULL,
            retired INTEGER NOT NULL DEFAULT 0)""")
        db.execute("INSERT OR IGNORE INTO purchases(digest, owner, expires) VALUES(?, ?, 0)",
                   (key, account))
        owner, retired = db.execute("SELECT owner, retired FROM purchases WHERE digest=?",
                                    (key,)).fetchone()
        if owner != account or retired:
            return False
        if previous:
            old_key = _hash(previous)
            if old_key == key:
                return False
            db.execute("INSERT OR IGNORE INTO purchases(digest, owner, expires) VALUES(?, ?, 0)",
                       (old_key, account))
            if db.execute("UPDATE purchases SET retired=1, expires=0 WHERE digest=? AND owner=?",
                          (old_key, account)).rowcount != 1:
                raise ValueError("Invalid replacement")
        db.execute("UPDATE purchases SET expires=? WHERE digest=?", (expiry, key))
        return True


def verify(play, database, account, token, now):
    """account is the opaque ID from the authenticated server session, never the request body."""
    if not isinstance(account, str) or not re.fullmatch("[0-9a-f]{64}", account) or not _valid_token(token):
        return RETRY
    try:
        item = play.get(token)
        if not isinstance(item.get("testPurchase"), dict):
            return RETRY
        if item["externalAccountIdentifiers"].get("obfuscatedExternalAccountId") != account:
            return RETRY
        line, = item["lineItems"]
        plan = line["offerDetails"]["basePlanId"]
        if line["productId"] != PRODUCT or plan not in ("monthly", "yearly"):
            return RETRY
        state = item["subscriptionState"]
        active = state in ("SUBSCRIPTION_STATE_ACTIVE", "SUBSCRIPTION_STATE_IN_GRACE_PERIOD",
                           "SUBSCRIPTION_STATE_CANCELED")
        if not active and state not in ("SUBSCRIPTION_STATE_EXPIRED",
                                        "SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED"):
            # Account hold, pause, pending and unknown states cannot start a second purchase.
            return RETRY
        expiry = datetime.fromisoformat(line["expiryTime"])
        if expiry.tzinfo is None or now.tzinfo is None:
            return RETRY
        key = _hash(token)
        if not active or expiry <= now:
            return FREE if _record(database, account, key, None, 0) else RETRY
        renewing = line["autoRenewingPlan"]["autoRenewEnabled"]
        ack = item["acknowledgementState"]
        if type(renewing) is not bool or ack not in ("ACKNOWLEDGEMENT_STATE_PENDING",
                                                      "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"):
            return RETRY
        previous = item.get("linkedPurchaseToken")
        if previous is not None and not _valid_token(previous):
            return RETRY
        ends = int(expiry.timestamp() * 1000)
        if not _record(database, account, key, previous, ends):
            return RETRY
        if ack == "ACKNOWLEDGEMENT_STATE_PENDING":
            play.acknowledge(token)
        return {"status": "verified", "plan": plan, "expiresMs": ends,
                "renewing": renewing and state != "SUBSCRIPTION_STATE_CANCELED"}
    except (ValueError, OverflowError, KeyError, TypeError, AttributeError,
            OSError, HTTPException, sqlite3.Error):
        return RETRY


def verify_lifetime(play, database, account, token):
    """The single purchase is non-consumable. Never call consume, even for a test account."""
    if not isinstance(account, str) or not re.fullmatch("[0-9a-f]{64}", account) or not _valid_token(token):
        return RETRY
    try:
        item = play.get_product(token)
        if not isinstance(item.get("testPurchaseContext"), dict):
            return RETRY
        if item.get("obfuscatedExternalAccountId") != account:
            return RETRY
        line, = item["productLineItem"]
        if line["productId"] != PERMANENT:
            return RETRY
        state = item["purchaseStateContext"]["purchaseState"]
        key = _hash(token)
        if state == "CANCELLED":
            return FREE if _record(database, account, key, None, 0) else RETRY
        details = line["productOfferDetails"]
        if (state != "PURCHASED" or details["purchaseOptionId"] != "lifetime"
                or details.get("rentOfferDetails") is not None or details.get("offerId")
                or details["consumptionState"] != "CONSUMPTION_STATE_YET_TO_BE_CONSUMED"
                or type(details["quantity"]) is not int or details["quantity"] != 1
                or type(details["refundableQuantity"]) is not int):
            return RETRY
        if details["refundableQuantity"] == 0:
            return FREE if _record(database, account, key, None, 0) else RETRY
        ack = item["acknowledgementState"]
        if details["refundableQuantity"] != 1 or ack not in (
                "ACKNOWLEDGEMENT_STATE_PENDING", "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"):
            return RETRY
        # Dedicated sentinel for a verified non-expiring grant. Recheck every restoration.
        if not _record(database, account, key, None, -1):
            return RETRY
        if ack == "ACKNOWLEDGEMENT_STATE_PENDING":
            play.acknowledge_product(token)
        return {"status": "lifetime"}
    except (ValueError, KeyError, TypeError, AttributeError, OSError, HTTPException, sqlite3.Error):
        return RETRY


def handle(body, authenticated_account, play, database):
    """Called after the host verifies the session. Do not log the request or purchase token."""
    if len(body) > 8192:
        return RETRY
    try:
        data = json.loads(body)
    except (ValueError, TypeError, RecursionError):
        return RETRY
    if not isinstance(data, dict) or set(data) != {"purchaseToken", "product"}:
        return RETRY
    if data["product"] == PERMANENT:
        return verify_lifetime(play, database, authenticated_account, data["purchaseToken"])
    if data["product"] != PRODUCT:
        return RETRY
    return verify(play, database, authenticated_account, data["purchaseToken"], datetime.now(timezone.utc))
