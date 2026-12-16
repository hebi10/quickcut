import sqlite3
import unittest
from datetime import datetime, timezone

from subscriptions import verify


class PlayFixture:
    def __init__(self):
        self.row = {
            "testPurchase": {},
            "subscriptionState": "SUBSCRIPTION_STATE_ACTIVE",
            "acknowledgementState": "ACKNOWLEDGEMENT_STATE_PENDING",
            "externalAccountIdentifiers": {"obfuscatedExternalAccountId": "a" * 64},
            "lineItems": [{
                "productId": "quickcut_ad_free", "expiryTime": "2030-01-02T00:00:00Z",
                "offerDetails": {"basePlanId": "monthly"},
                "autoRenewingPlan": {"autoRenewEnabled": True},
            }],
        }
        self.acknowledged = []
        self.offline = False

    def get(self, token):
        if self.offline:
            raise TimeoutError
        return self.row

    def acknowledge(self, token):
        if self.offline:
            raise TimeoutError
        self.acknowledged.append(token)
        self.row["acknowledgementState"] = "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"


class SubscriptionTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.play = PlayFixture()
        self.line = self.play.row["lineItems"][0]

    def check(self, account="a" * 64, token="purchase-1"):
        return verify(self.play, self.db, account, token, datetime(2030, 1, 1, tzinfo=timezone.utc))

    def test_initial_grant_restores_without_double_acknowledgement(self):
        for plan in ("monthly", "yearly"):
            self.line["offerDetails"]["basePlanId"] = plan
            self.assertEqual(self.check(), {
                "status": "verified", "plan": plan, "expiresMs": 1893542400000, "renewing": True,
            })
        self.assertEqual(self.play.acknowledged, ["purchase-1"])
        self.assertNotIn("purchase-1", "".join(self.db.iterdump()))

    def test_cancellation_and_grace_keep_access_until_the_validated_end(self):
        for state in ("CANCELED", "IN_GRACE_PERIOD"):
            self.play.row["subscriptionState"] = "SUBSCRIPTION_STATE_" + state
            self.line["autoRenewingPlan"]["autoRenewEnabled"] = False
            result = self.check()
            self.assertEqual(result["status"], "verified")
            self.assertFalse(result["renewing"])
        self.line["expiryTime"] = "2030-01-01T00:00:00Z"
        self.assertEqual(self.check(), {"status": "free"})

    def test_refund_hold_pause_and_pending_never_grant_or_acknowledge(self):
        for state in ("EXPIRED", "ON_HOLD", "PAUSED", "PENDING", "PENDING_PURCHASE_CANCELED"):
            self.play.row["subscriptionState"] = "SUBSCRIPTION_STATE_" + state
            self.assertNotEqual(self.check()["status"], "verified")
        self.assertFalse(self.play.acknowledged)

    def test_no_ack_for_another_account_or_wrong_product_or_plan(self):
        self.assertEqual(self.check("b" * 64)["status"], "retry")
        self.line["offerDetails"]["basePlanId"] = "weekly"
        self.assertEqual(self.check()["status"], "retry")
        self.line["offerDetails"]["basePlanId"] = "monthly"
        self.line["productId"] = "unrelated"
        self.assertEqual(self.check()["status"], "retry")
        self.assertFalse(self.play.acknowledged)

    def test_live_purchases_and_invalid_inputs_are_out_of_scope(self):
        self.assertEqual(self.check(token="")["status"], "retry")
        self.assertEqual(self.check(account="")["status"], "retry")
        self.play.row.pop("testPurchase")
        self.assertEqual(self.check()["status"], "retry")
        self.assertFalse(self.play.acknowledged)

    def test_network_failure_is_not_expiry_and_does_not_replay_cached_success(self):
        self.assertEqual(self.check()["status"], "verified")
        self.play.offline = True
        self.assertEqual(self.check(), {"status": "retry"})
        self.play.offline = False
        self.play.row["subscriptionState"] = "SUBSCRIPTION_STATE_EXPIRED"
        self.assertEqual(self.check(), {"status": "free"})

    def test_replaced_token_never_restores_a_second_entitlement(self):
        self.assertEqual(self.check()["status"], "verified")
        self.play.row["linkedPurchaseToken"] = "purchase-1"
        self.assertEqual(self.check(token="purchase-2")["status"], "verified")
        self.play.row.pop("linkedPurchaseToken")
        self.assertNotEqual(self.check()["status"], "verified")
        self.assertEqual(self.check(token="purchase-2")["status"], "verified")

    def test_corrupt_or_ambiguous_response_never_grants(self):
        self.line["expiryTime"] = "invalid"
        self.assertEqual(self.check()["status"], "retry")
        self.line["expiryTime"] = "2030-02-12T00:00:00Z"
        self.play.row["lineItems"].append(dict(self.line))
        self.assertEqual(self.check()["status"], "retry")
        self.assertFalse(self.play.acknowledged)
