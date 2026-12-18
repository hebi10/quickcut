package com.hebi.quickcut.media

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class PreservationTest {
    private val app = InstrumentationRegistry.getInstrumentation()
    private fun source(case: String): File {
        val file = File(app.targetContext.cacheDir, "input-$case.mp4")
        app.context.assets.open("$case.mp4").use { asset ->
            file.outputStream().use { asset.copyTo(it) }
        }
        return file
    }

    private fun output(name: String) = File(checkNotNull(
        InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
    ), "$name.m4v")

    private fun aligned(case: String) = runBlocking {
        val dest = output(case)
        val result = IndependentCut.write(source(case), listOf(2_000_000L until 8_000_000L), false, dest)
        assertEquals("own-copy-180-encode-0", result)
        assertTrue(dest.length() > 0)
    }

    @Test fun preserveHdr10() = aligned("hdr")
    @Test fun preserveHlg() = aligned("hlg")

    @Test fun noHdrDowngradeOnPartialGop() = runBlocking {
        val dest = output("forbidden")
        try {
            IndependentCut.write(source("hdr"), listOf(700_000L until 8_700_000L), false, dest, copyVideoOnly = true)
            error("Unexpected HDR downgrade")
        } catch (expected: UnsupportedOperationException) {
            assertTrue(!dest.exists())
        }
    }

    @Test fun tailOfFiveMinuteSource() = runBlocking {
        val dest = output("tail")
        val result = IndependentCut.write(source("long"), listOf(290_700_000L until 298_700_000L), false, dest)
        assertTrue(result in listOf("own-copy-180-encode-60", "own-copy-201-encode-39"))
        assertTrue(DecoderProbe.read(dest, 240).endsWith("ok=true"))
    }

    @Test fun copyFiveMinutesWithoutReencoding() = runBlocking {
        val dest = output("long")
        val result = IndependentCut.write(source("long"), listOf(0L until 300_000_000L), true, dest)
        assertEquals("own-copy-9000-encode-0", result)
        assertTrue(dest.length() > 0)
    }
}
