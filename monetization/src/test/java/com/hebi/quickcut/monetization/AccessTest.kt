package com.hebi.quickcut.monetization

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AccessTest {
    private val month = Rate("monthly", "P1M", "₩1,000", 1000000000, "KRW", "m")
    private val year = Rate("yearly", "P1Y", "₩9,900", 9900000000, "KRW", "y")
    private val active = Access.Verified(Plan.YEARLY, 101, false)
    private val paid = Evidence("quickcut_ad_free", "a", false)
    private val full = Evidence("quickcut_ad_free_lifetime", "buy-once", false)
    private val once = Rate("lifetime", "once", "₩20,000", 20000000000, "KRW", "l")

    @Test fun singlePaymentIsAvailableOnlyForTwentyThousandWon() {
        assertEquals(3, rates(listOf(month, year, once)).size)
        assertTrue(rates(listOf(once.copy(micros = 19900000000))).isEmpty())
        assertTrue(rates(listOf(once.copy(period = "P1Y"))).isEmpty())
    }

    @Test fun pendingLifetimePaymentAlsoBlocksSubscriptionCheckout() = runBlocking {
        val status = resolve(listOf(full.copy(pending = true)), 100) { error("pending") }
        assertEquals(Access.Pending, status)
        assertFalse(status.canStart(Plan.YEARLY, rates(listOf(year)), false))
    }

    @Test fun permanentReceiptIsNeverTreatedAsMissingWhenItsVerifierIsUnavailable() = runBlocking {
        assertEquals(Access.Unknown, resolve(listOf(full), 100) { Access.Unknown })
    }

    @Test fun mapsOnlyTheTwoConfiguredBasePlansAndUsesPlayLabels() {
        val result = rates(listOf(year, month, month.copy(introductory = true)))
        assertEquals("₩1,000", result[Plan.MONTHLY]?.price)
        assertEquals("y", result[Plan.YEARLY]?.token)
    }

    @Test fun newPurchaseNeverStartsWhileEitherInventoryIsIncomplete() = runBlocking {
        val catalog = rates(listOf(month, year, once))
        val status = resolve(emptyList(), 100, incomplete = true) { active }
        assertFalse(Plan.entries.any { status.canStart(it, catalog, busy = false) })
        assertFalse(status.allowBanner(true, true, true))
        assertEquals(Access.Lifetime(true),
            resolve(listOf(full), 100, incomplete = true) { Access.Lifetime(false) })
        assertEquals(active, resolve(listOf(paid), 100, incomplete = true) { active })
    }

    @Test fun duplicateOrInvalidOffersNeverFallBackToTheWrongPlan() {
        assertEquals(setOf(Plan.YEARLY), rates(listOf(year, month, month.copy(token = "m2"))).keys)
        for (offer in listOf(month.copy(period = "P1Y"), year.copy(currency = "USD"),
            month.copy(micros = 999000000), year.copy(planId = "student"),
            year.copy(price = ""), month.copy(token = ""))) {
            assertTrue(rates(listOf(offer)).isEmpty())
        }
    }

    @Test fun pendingAndUnrelatedPurchasesNeverGoToVerification() = runBlocking {
        assertEquals(Access.Pending, resolve(listOf(paid.copy(pending = true)), 100) { error("pending") })
        assertEquals(Access.Free, resolve(listOf(paid.copy(product = "other")), 100) { error("foreign") })
    }

    @Test fun restoreRequiresAValidResponseAndChecksExpiryAtTheBoundary() = runBlocking {
        assertEquals(active, resolve(listOf(paid), 100) { active })
        assertEquals(Access.Unknown, resolve(listOf(paid), 101) { active })
        assertEquals(Access.Free, resolve(listOf(paid), 100) { Access.Free })
        assertEquals(Access.Unknown, resolve(listOf(paid.copy(token = "")), 100) { active })
    }

    @Test fun retainedAccessWinsOverPendingAndHandlesTokenRotation() = runBlocking {
        val result = resolve(listOf(paid, paid.copy(token = "b"), paid.copy(pending = true)), 100) {
            if (it.token == "b") active else Access.Free
        }
        assertEquals(active, result)
    }

    @Test fun queryFailureIsDifferentFromAnEmptyPlayLibrary() = runBlocking {
        assertEquals(Access.Unknown, resolve(null, 100) { active })
        assertEquals(Access.Free, resolve(emptyList(), 100) { active })
        assertEquals(Access.Unknown, resolve(listOf(paid), 100) { Access.Unknown })
    }

    @Test fun noSecondCheckoutOrPaidBannerWhileVerifying() {
        val offers = rates(listOf(month))
        assertTrue(Access.Free.canStart(Plan.MONTHLY, offers, false))
        assertFalse(Access.Free.canStart(Plan.YEARLY, offers, false))
        assertFalse(Access.Free.canStart(Plan.MONTHLY, offers, true))
        for (state in listOf(Access.Unknown, Access.Checking, Access.Pending, active)) {
            assertFalse(state.canStart(Plan.MONTHLY, offers, false))
            assertFalse(state.allowBanner(true, true, true))
        }
    }

    @Test fun onlyConfirmedFreeHomeWithConsentAndInitializedSdkCanRequestAds() {
        for (mask in 0..7) {
            assertEquals(mask == 7, Access.Free.allowBanner(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0))
        }
    }

    @Test fun lifetimeWinsAndWarnsIfTheUserAlsoHoldsASubscription() = runBlocking {
        val result = resolve(listOf(paid, full), 100) {
            if (it.product == PERMANENT) Access.Lifetime(false) else active
        }
        assertEquals(Access.Lifetime(true), result)
        assertFalse(result.allowBanner(true, true, true))
        for (plan in Plan.entries) assertFalse(result.canStart(plan, rates(listOf(month, year, once)), false))
        assertEquals(Access.Unknown, resolve(listOf(paid), 100) { Access.Lifetime(false) })
        assertEquals(Access.Unknown, resolve(listOf(full), 100) { active })
    }

    @Test fun everySubscriptionBlocksAnotherSubscriptionAndAOneTimePayment() {
        val plans = rates(listOf(month, year, once))
        for (choice in Plan.entries) {
            assertFalse(active.canStart(choice, plans, false))
            assertFalse(Access.Pending.canStart(choice, plans, false))
            assertFalse(Access.Unknown.canStart(choice, plans, false))
        }
    }

    @Test fun completedPlayQueryBeatsPendingCallbackForSamePurchaseToken() = runBlocking {
        val result = resolve(listOf(paid.copy(pending = true), paid), 100) { active }
        assertEquals(active, result)
    }

    @Test fun partialInventoryStillHonorsVerifiedPermanentAccessAndWarnsAboutTheUnknownPlan() = runBlocking {
        val result = resolve(listOf(paid, full), 100) {
            if (it.product == PERMANENT) Access.Lifetime(false) else Access.Unknown
        }
        assertEquals(Access.Lifetime(true), result)
        assertFalse(result.canStart(Plan.MONTHLY, rates(listOf(month)), false))
    }
}
