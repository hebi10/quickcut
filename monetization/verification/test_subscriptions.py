import sqlite3
import unittest
from datetime import datetime, timezone

from subscriptions import Publisher, handle, verify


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

    def one_time(self):
        self.play.row = {
            "testPurchaseContext": {"fopType": "TEST"},
            "obfuscatedExternalAccountId": "a"*64,
            "purchaseStateContext": {"purchaseState": "PURCHASED"},
            "acknowledgementState": "ACKNOWLEDGEMENT_STATE_PENDING",
            "productLineItem": [{
                "productId": "quickcut_ad_free_lifetime",
                "productOfferDetails": {
                    "purchaseOptionId": "lifetime", "quantity": 1, "refundableQuantity": 1,
                    "consumptionState": "CONSUMPTION_STATE_YET_TO_BE_CONSUMED",
                },
            }],
        }
        self.play.get_product = self.play.get
        self.play.acknowledge_product = self.play.acknowledge
        return self.play.row["productLineItem"][0]["productOfferDetails"]

    def lifetime(self):
        return handle(b'{"product":"quickcut_ad_free_lifetime","purchaseToken":"one"}',
                      "a"*64, self.play, self.db)

    def test_lifetime_restores_after_reinstall_and_stops_after_full_refund(self):
        line = self.one_time()
        self.assertEqual(self.lifetime(), {"status": "lifetime"})
        self.assertEqual(self.lifetime(), {"status": "lifetime"})
        self.assertEqual(self.play.acknowledged, ["one"])
        line["refundableQuantity"] = 0
        self.assertEqual(self.lifetime(), {"status": "free"})

    def test_lifetime_rejects_consumed_or_foreign_or_pending(self):
        detail = self.one_time()
        detail["consumptionState"] = "CONSUMPTION_STATE_CONSUMED"
        self.assertNotEqual(self.lifetime()["status"], "lifetime")
        self.one_time()
        self.play.row["purchaseStateContext"]["purchaseState"] = "PENDING"
        self.assertNotEqual(self.lifetime()["status"], "lifetime")
        self.one_time()
        self.play.row["productLineItem"][0]["productId"] = "other"
        self.assertNotEqual(self.lifetime()["status"], "lifetime")
        self.one_time()
        self.play.row.pop("testPurchaseContext")
        self.assertFalse(self.lifetime()["status"] == "lifetime")
        self.assertFalse(self.play.acknowledged)

    def test_lifetime_cancel_does_not_acknowledge(self):
        self.one_time()
        self.play.row["purchaseStateContext"]["purchaseState"] = "CANCELLED"
        self.assertEqual(self.lifetime(), {"status": "free"})
        self.assertFalse(self.play.acknowledged)

    def test_late_success_cannot_revive_a_refunded_permanent_purchase(self):
        details = self.one_time()
        self.assertEqual(self.lifetime()["status"], "lifetime")
        details["refundableQuantity"] = 0
        self.assertEqual(self.lifetime()["status"], "free")
        details["refundableQuantity"] = 1
        self.assertNotEqual(self.lifetime()["status"], "lifetime")

    def test_only_test_cards_and_non_rental_non_preorder_products_are_eligible(self):
        for payment in ({}, {"fopType": "FOP_TYPE_UNSPECIFIED"}):
            self.one_time()
            self.play.row["testPurchaseContext"] = payment
            self.assertEqual(self.lifetime()["status"], "retry")
        for field in ("preorderOfferDetails", "rentOfferDetails"):
            details = self.one_time()
            details[field] = {}
            self.assertEqual(self.lifetime()["status"], "retry")
        self.assertFalse(self.play.acknowledged)

    def test_failed_upgrade_checks_the_prior_purchase_and_detects_cycles(self):
        previous = self.play.row
        aborted = dict(previous, subscriptionState="SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED",
                       linkedPurchaseToken="original")
        self.play.get = lambda token: previous if token == "original" else aborted
        self.assertEqual(self.check()["status"], "verified")
        self.assertEqual(self.play.acknowledged, ["original"])
        self.play.get = lambda token: aborted
        self.assertEqual(self.check()["status"], "retry")

    def test_recheck_after_lost_ack_result_is_idempotent(self):
        ack = self.play.acknowledge

        def lost(token):
            ack(token)
            raise TimeoutError

        self.play.acknowledge = lost
        self.assertEqual(self.check()["status"], "verified")
        self.play.row["acknowledgementState"] = "ACKNOWLEDGEMENT_STATE_PENDING"
        self.assertEqual(self.check()["status"], "verified")
        self.assertEqual(self.play.acknowledged, ["purchase-1"])

    def test_suspended_or_paused_subscription_never_unlocks_new_purchases(self):
        for state in ("ON_HOLD", "PAUSED"):
            self.play.row["subscriptionState"] = "SUBSCRIPTION_STATE_" + state
            self.assertEqual(self.check()["status"], "retry")

    def test_unknown_product_cannot_select_a_verification_api(self):
        self.assertEqual(handle(b'{"product":"unknown","purchaseToken":"one"}',
                                "a"*64, self.play, self.db), {"status": "retry"})
        self.assertFalse(self.play.acknowledged)

    def test_purchase_rejects_cross_product_switch_on_an_existing_token(self):
        self.assertEqual(self.check(token="one")["status"], "verified")
        self.one_time()
        self.assertEqual(self.lifetime(), {"status": "retry"})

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

    def test_ack_failure_then_retry(self):
        def fail(token):
            raise TimeoutError

        self.play.acknowledge = fail
        self.assertEqual(self.check()["status"], "retry")
        self.play = PlayFixture()
        self.assertEqual(self.check()["status"], "verified")
        self.assertEqual(self.play.acknowledged, ["purchase-1"])

    def test_database_rejects_replay_for_another_owner(self):
        self.assertEqual(self.check()["status"], "verified")
        self.play.row["externalAccountIdentifiers"]["obfuscatedExternalAccountId"] = "b" * 64
        self.assertEqual(self.check("b" * 64)["status"], "retry")

    def test_request_cannot_set_the_account_or_forge_a_grant(self):
        for body in (b'{"purchaseToken":"t","account":"a"}', b'{}', b'[1]', b'bad', b'x'*8193):
            self.assertEqual(handle(body, "a"*64, self.play, self.db), {"status": "retry"})
        self.assertFalse(self.play.acknowledged)

    def test_publisher_uses_fixed_package_and_escapes_tokens(self):
        calls = []

        class Transport:
            status = 200

            def __init__(self, host, timeout):
                self.host = host

            def request(self, method, path, body, headers):
                calls.append((self.host, method, path, body))

            def getresponse(self):
                return self

            def read(self, limit):
                return b'{"testPurchase":{}}'

            def close(self):
                pass

        publisher = Publisher(lambda: "fixture", Transport)
        self.assertEqual(publisher.get("r/a?b"), {"testPurchase": {}})
        publisher.acknowledge("r/a?b")
        root = "/androidpublisher/v3/applications/com.hebi.quickcut/purchases/"
        self.assertEqual(calls, [
            ("androidpublisher.googleapis.com", "GET", root+"subscriptionsv2/tokens/r%2Fa%3Fb", None),
            ("androidpublisher.googleapis.com", "POST",
             root+"subscriptions/quickcut_ad_free/tokens/r%2Fa%3Fb:acknowledge", b"{}"),
        ])
