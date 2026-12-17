package com.hebi.ads.preview

import org.junit.Assert.assertEquals
import org.junit.Test

class BannerPolicyTest {
    private val home = BannerContext(
        enabledByTester = true, adultConfirmed = true, idleHome = true, verifiedAdFree = false,
    )

    private fun action(
        context: BannerContext = home,
        consent: Consent = Consent.ALLOWED,
        debugHost: Boolean = true,
        foreground: Boolean = true,
        canRequest: Boolean = true,
        initialized: Boolean = true,
        width: Int = 360,
    ) = context.next(debugHost, foreground, consent, canRequest, initialized, width)

    @Test fun restrictiveDefaultsAndEachHostVetoPreventEvenConsentPrompts() {
        val forbidden = listOf(
            BannerContext(),
            home.copy(enabledByTester = false),
            home.copy(adultConfirmed = false),
            home.copy(idleHome = false),
            home.copy(verifiedAdFree = true),
        )
        for (context in forbidden) {
            assertEquals(Step.HIDE, action(context))
            assertEquals(Step.HIDE, action(context, Consent.NEW))
        }
        assertEquals(Step.HIDE, action(debugHost = false))
        assertEquals(Step.HIDE, action(foreground = false))
        assertEquals(Step.HIDE, action(consent = Consent.NEW, debugHost = false))
    }

    @Test fun cachedPermissionNeverBypassesFreshConsentOrOpenPrivacyForm() {
        assertEquals(Step.UPDATE, action(consent = Consent.NEW))
        assertEquals(Step.FORM, action(consent = Consent.FORM_PENDING))
        assertEquals(Step.HIDE, action(consent = Consent.BUSY))
        assertEquals(Step.HIDE, action(consent = Consent.BLOCKED))
        assertEquals(Step.HIDE, action(canRequest = false, initialized = false))
        assertEquals(Step.HIDE, action(canRequest = false))
    }

    @Test fun onlyInitializedEligibleHostsWithEnoughSpaceMayLoad() {
        assertEquals(Step.INITIALIZE, action(initialized = false))
        assertEquals(Step.HIDE, action(width = 319))
        assertEquals(Step.LOAD, action(width = 320))
    }
}
