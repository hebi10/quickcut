package com.hebi.quickcut.media

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AacTimelineTest {
    private fun fixture(name: String): String {
        val host = InstrumentationRegistry.getInstrumentation()
        val file = File(host.targetContext.cacheDir, "audio-$name.mp4")
        host.context.assets.open("$name.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        return file.path
    }

    @Test fun copiesWholeAacPacketsWithoutReencoding() {
        val path = fixture("single")
        // 44,100 Hz, source packets 100 through 199 with no partial packet.
        val audio = AacTimeline.prepare(path, listOf(2_321_995L until 4_643_991L))
        assertTrue(audio.copied)
        assertEquals(100, audio.samples.size)
        assertEquals(44_100, audio.sampleRate)
        assertEquals(1, audio.channels)
        assertEquals(0L, audio.samples.first().ptsUs)
        val source = MediaExtractor()
        try {
            source.setDataSource(path)
            val index = (0 until source.trackCount).single {
                source.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
            }
            source.selectTrack(index)
            val packet = ByteBuffer.allocate(8192)
            val encoded = mutableListOf<ByteArray>()
            while (source.sampleTrackIndex == index) {
                packet.clear()
                val size = source.readSampleData(packet, 0)
                encoded.add(packet.array().copyOf(size))
                source.advance()
            }
            // The ten-second fixture has 431 AAC-LC units plus an optional leading priming unit.
            val priming = encoded.size - 431
            assertTrue(priming in 0..1)
            for (i in 0 until 100) {
                assertTrue("Unexpected packet at $i", audio.samples[i].data.contentEquals(encoded[priming + 100 + i]))
            }
        } finally {
            source.release()
        }
    }

    @Test fun copiesEightSecondsNearEndOfLongStereoSource() {
        val audio = AacTimeline.prepare(fixture("long"), listOf(288_000_000L until 296_000_000L))
        assertTrue(audio.copied)
        assertEquals(48_000, audio.sampleRate)
        assertEquals(2, audio.channels)
        assertEquals(375, audio.samples.size)
        assertEquals(7_978_666L, audio.samples.last().ptsUs)
    }

    @Test fun nonAlignedStereoAcrossDecodeWindowsHasNoExtraPaddingBetweenWindows() {
        val audio = AacTimeline.prepare(fixture("long"), listOf(290_700_000L until 299_700_000L))
        assertFalse(audio.copied)
        assertEquals(48_000, audio.sampleRate)
        assertEquals(2, audio.channels)
        // 432,000 samples fill 421 full AAC packets and one partial packet.
        assertEquals(422, audio.samples.size)
    }

    @Test fun partialPacketsAndReorderedRangesUseOneEncoderTimeline() {
        val path = fixture("single")
        val single = AacTimeline.prepare(path, listOf(700_000L until 8_700_000L))
        assertFalse(single.copied)
        assertEquals(345, single.samples.size)
        val repeated = AacTimeline.prepare(path, listOf(
            7_000_000L until 8_000_000L, 500_000L until 1_500_000L, 7_000_000L until 8_000_000L,
        ))
        assertFalse(repeated.copied)
        assertEquals(130, repeated.samples.size)
        assertTrue(repeated.samples.zipWithNext().all { (a, b) -> a.ptsUs < b.ptsUs })
    }

    @Test fun rejectsInvalidRangesBeforeCodecAccess() {
        val path = fixture("single")
        for (range in listOf(-1L until 10L, 0L until 0L, 1L..Long.MAX_VALUE, 0L until 20_000_000L)) {
            assertThrows(IllegalArgumentException::class.java) { AacTimeline.prepare(path, listOf(range)) }
        }
    }
}
