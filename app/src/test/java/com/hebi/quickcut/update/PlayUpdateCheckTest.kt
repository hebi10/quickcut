package com.hebi.quickcut.update

import com.google.android.play.core.install.model.UpdateAvailability
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayUpdateCheckTest {
    private fun result(
        availability: Int = UpdateAvailability.UPDATE_AVAILABLE,
        offered: Int = 52,
        flexible: Boolean = false,
        immediate: Boolean = false,
        online: Boolean = true,
        fromPlay: Boolean = true,
    ) = playUpdateResult(online, fromPlay, 51L, availability, offered, flexible, immediate)

    @Test fun eitherAllowedFlowCanOpenTheStore() {
        assertEquals(PlayUpdateResult.AVAILABLE, result(flexible = true))
        assertEquals(PlayUpdateResult.AVAILABLE, result(immediate = true))
    }

    @Test fun publishedVersionAloneIsInsufficient() {
        assertEquals(PlayUpdateResult.UNAVAILABLE, result())
        assertEquals(PlayUpdateResult.UNAVAILABLE, result(online = false, flexible = true))
        assertEquals(PlayUpdateResult.UNAVAILABLE, result(fromPlay = false, immediate = true))
    }

    @Test fun onlyAHigherVersionCodeIsEligible() {
        for (code in listOf(0, 50, 51)) {
            assertEquals(PlayUpdateResult.UNAVAILABLE, result(offered = code, flexible = true))
        }
    }

    @Test fun noUpdateIsDistinctFromAnUnknownOrOngoingUpdate() {
        assertEquals(PlayUpdateResult.CURRENT, result(UpdateAvailability.UPDATE_NOT_AVAILABLE))
        assertEquals(PlayUpdateResult.UNAVAILABLE, result(UpdateAvailability.UNKNOWN))
        assertEquals(PlayUpdateResult.UNAVAILABLE,
            result(UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS, immediate = true))
        assertEquals(PlayUpdateResult.UNAVAILABLE,
            result(UpdateAvailability.UPDATE_NOT_AVAILABLE, online = false))
    }
}
