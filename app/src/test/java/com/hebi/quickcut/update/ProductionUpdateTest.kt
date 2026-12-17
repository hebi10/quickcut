package com.hebi.quickcut.update

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProductionUpdateTest {
    private val live = "com.hebi.quickcut production published-full 52 0.4.23"
    private fun check(line: String, installed: Long = 51) =
        checkProductionUpdate(installed, fromPlay = true) { line }

    @Test fun onlyANewerVersionCodePrompts() {
        assertEquals(ProductionUpdate.Available("0.4.23"), check(live))
        assertEquals(ProductionUpdate.Available("0.4.23"), check("$live\r\n"))
        assertEquals(ProductionUpdate.Current, check(live, 52))
        assertEquals(ProductionUpdate.Current, check(live, 53))
        assertEquals(ProductionUpdate.Unavailable, check(live, 0))
    }

    @Test fun ignoresOtherAppsTracksAndUnconfirmedRollouts() {
        listOf(
            "com.hebi.quickcut production inactive",
            live.replace("quickcut", "other"),
            live.replace("production", "internal"),
            live.replace("production", "closed"),
            live.replace("published-full", "staged"),
            live.replace("published-full", "draft"),
            live.replace("published-full", "halted"),
        ).forEach { assertEquals(it, ProductionUpdate.Unavailable, check(it)) }
    }

    @Test fun rejectsInvalidDataAndNeverDisplaysRemoteInstructionsOrLinks() {
        listOf(
            "", "<html>not found</html>", "$live\n$live", " $live", "$live ",
            "$live https://example.org", "$live\n설치", "$live-beta",
            live.replace("52", "052"), live.replace("52", "99999999999999999999999"),
            live.replace("52", "-1"), live.replace("0.4.23", "0a4b23"),
            live.replace("0.4.23", "0.4.23\u202E"),
        ).forEach { assertEquals(it, ProductionUpdate.Unavailable, check(it)) }
    }

    @Test fun boundsTheResponseEvenWhenTheLengthIsUnknown() {
        assertEquals(live, readVersionRecord(live.byteInputStream()))
        assertNull(readVersionRecord((live + " ".repeat(256)).byteInputStream()))
        assertNull(readVersionRecord(byteArrayOf(0x80.toByte()).inputStream()))
    }

    @Test fun skipsNonPlayBuildsAndInvalidInstallsBeforeOpeningTheNetwork() {
        val fetch = { error("unexpected network request") }
        assertEquals(ProductionUpdate.Unavailable, checkProductionUpdate(51, false, fetch))
        assertEquals(ProductionUpdate.Unavailable, checkProductionUpdate(0, true, fetch))
    }

    @Test fun aFreshLaunchIsNotSilencedByAnEarlierSuccessfulLookup() {
        var requests = 0
        repeat(2) {
            val result = checkProductionUpdate(51, true) { requests++; live }
            assertEquals(ProductionUpdate.Available("0.4.23"), result)
        }
        assertEquals(2, requests)
    }

    @Test fun networkErrorsNeverClaimTheInstalledVersionIsCurrent() {
        for (fetch in listOf<() -> String?>({ throw IOException("offline") }, { null }, { throw SecurityException() })) {
            assertEquals(ProductionUpdate.Unavailable, checkProductionUpdate(51, true, fetch))
        }
    }

    @Test fun retriesOnANewLaunchAfterOfflineOrInactiveResult() {
        assertEquals(ProductionUpdate.Unavailable, checkProductionUpdate(51, true) { null })
        assertEquals(ProductionUpdate.Unavailable, check("com.hebi.quickcut production inactive\n"))
        assertEquals(ProductionUpdate.Available("0.4.23"), check(live))
    }

    @Test fun neverParsesCodesAboveThePlayLimit() {
        assertEquals(ProductionUpdate.Unavailable, check(live.replace("52", "2100000001")))
        assertEquals(ProductionUpdate.Available("0.4.23"), check(live.replace("52", "2100000000")))
    }
}
