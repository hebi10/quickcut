package com.hebi.quickcut.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickCutUpdatePolicyTest {
    @Test fun onlyAnAvailableUpdateIsOfferedInAnIdleScreen() {
        assertNull(updatePrompt(UpdatePhase.UNAVAILABLE, canInterrupt = true, deferredOffer = false, deferredInstall = false))
        assertNull(updatePrompt(UpdatePhase.DOWNLOADING, canInterrupt = true, deferredOffer = false, deferredInstall = false))
        assertNull(updatePrompt(UpdatePhase.FLEXIBLE, canInterrupt = false, deferredOffer = false, deferredInstall = false))
        assertEquals(UpdatePrompt.DOWNLOAD, updatePrompt(UpdatePhase.FLEXIBLE, true, false, false))
        assertEquals(UpdatePrompt.STORE, updatePrompt(UpdatePhase.STORE_ONLY, true, false, false))
    }

    @Test fun offerDeferralDoesNotHideACompletedDownload() {
        assertNull(updatePrompt(UpdatePhase.FLEXIBLE, true, true, false))
        assertEquals(UpdatePrompt.INSTALL, updatePrompt(UpdatePhase.DOWNLOADED, true, true, false))
        assertNull(updatePrompt(UpdatePhase.DOWNLOADED, true, true, true))
        assertNull(updatePrompt(UpdatePhase.DOWNLOADED, false, false, false))
    }
}
