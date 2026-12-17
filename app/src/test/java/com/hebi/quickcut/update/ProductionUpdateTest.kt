package com.hebi.quickcut.update

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductionUpdateTest {
    private val live = "com.hebi.quickcut production published-full 52 0.4.23"
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L

    private fun newerProductionVersion(line: String, installed: Long) =
        checkProductionUpdate(installed, true, true, now, 0) { line }?.version

    @Test fun onlyANewerVersionCodePrompts() {
        assertEquals("0.4.23", newerProductionVersion(live, 51))
        assertEquals("0.4.23", newerProductionVersion("$live\r\n", 51))
        assertNull(newerProductionVersion(live, 52))
        assertNull(newerProductionVersion(live, 53))
        assertNull(newerProductionVersion(live, 0))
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
        ).forEach { assertNull(it, newerProductionVersion(it, 51)) }
    }

    @Test fun rejectsInvalidDataAndNeverDisplaysRemoteInstructionsOrLinks() {
        listOf(
            "", "<html>not found</html>", "$live\n$live", " $live", "$live ",
            "$live https://example.org", "$live\n설치", "$live-beta",
            live.replace("52", "052"), live.replace("52", "99999999999999999999999"),
            live.replace("52", "-1"), live.replace("0.4.23", "0a4b23"),
            live.replace("0.4.23", "0.4.23\u202E"),
        ).forEach { assertNull(it, newerProductionVersion(it, 51)) }
    }

    @Test fun boundsTheResponseEvenWhenTheLengthIsUnknown() {
        assertEquals(live, readVersionRecord(live.byteInputStream()))
        assertNull(readVersionRecord((live + " ".repeat(256)).byteInputStream()))
        assertNull(readVersionRecord(byteArrayOf(0x80.toByte()).inputStream()))
    }

    @Test fun skipsNonPlayBuildsAndDisabledChecksBeforeOpeningTheNetwork() {
        var requests = 0
        val fetch = { requests++; live }
        assertNull(checkProductionUpdate(51, false, true, now, 0, fetch))
        assertNull(checkProductionUpdate(51, true, false, now, 0, fetch))
        assertNull(checkProductionUpdate(0, true, true, now, 0, fetch))
        assertEquals(0, requests)
    }

    @Test fun aFreshLaunchIsNotSilencedByAnEarlierSuccessfulLookup() {
        val prior = checkNotNull(checkProductionUpdate(51, true, true, now, 0) { live })
        val next = checkProductionUpdate(51, true, true, now + 1, prior.nextCheckAt) { live }
        assertEquals("0.4.23", next?.version)
    }

    @Test fun successfulCheckAndLaterDoNotNagOnEveryHomeVisit() {
        var requests = 0
        val first = checkProductionUpdate(51, true, true, now, 0) { requests++; live }
        assertEquals("0.4.23", first?.version)
        val next = checkNotNull(first).nextCheckAt
        assertEquals(now + 24 * hour, next)
        assertNull(checkProductionUpdate(51, true, true, next - 1, next) { requests++; live })
        val second = checkProductionUpdate(51, true, true, next, next) { requests++; live }
        assertEquals("0.4.23", second?.version)
        assertEquals(2, requests)
    }

    @Test fun networkErrorsAndInvalidRepliesStaySilentAndBackOff() {
        for (fetch in listOf<() -> String?>({ throw IOException("offline") }, { null }, { "wrong" })) {
            val result = checkNotNull(checkProductionUpdate(51, true, true, now, 0, fetch))
            assertNull(result.version)
            assertEquals(now + hour, result.nextCheckAt)
        }
    }

    @Test fun inactiveAndOlderReleasesAreSuccessfulQuietChecks() {
        for (line in listOf("com.hebi.quickcut production inactive\n", live)) {
            val result = checkNotNull(checkProductionUpdate(60, true, true, now, 0) { line })
            assertNull(result.version)
            assertEquals(now + 24 * hour, result.nextCheckAt)
        }
    }

    @Test fun deviceClockMovingBackCannotDisableChecksIndefinitely() {
        assertTrue(checkProductionUpdate(51, true, true, now, now + 48 * hour) { live } != null)
        assertNull(checkProductionUpdate(51, true, true, now, now + hour) { live })
    }
}
