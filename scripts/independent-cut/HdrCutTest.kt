package com.hebi.quickcut.media

import android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Test

class HdrCutTest {
    private val app = InstrumentationRegistry.getInstrumentation()
    private val out = File(checkNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")))
    private val cuts = listOf(700_000L until 8_700_000L)

    private fun source(name: String): File {
        val file = File(app.targetContext.cacheDir, "trial-$name.mp4")
        app.context.assets.open("$name.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    @Test fun exactEndWithoutEncoder() = runBlocking {
        for (name in listOf("hdr", "hlg")) {
            val result = IndependentCut.write(source(name), listOf(2_000_000L until 8_033_333L),
                false, File(out, "$name-prefix.m4v"), copyVideoOnly = true)
            check(result == "own-copy-181-encode-0")
        }
    }

    // Isolate the splice, timestamps and static SEI checks from MediaCodec availability.
    private fun reference(name: String, start: Long): List<AvcBoundary.Frame> {
        val head = start == 700_000L
        check(head || start == 8_000_000L)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source(name + if (head) "-head" else "-tail").path)
            extractor.selectTrack(0)
            val csd = checkNotNull(extractor.getTrackFormat(0).getByteBuffer("csd-0"))
            val config = ByteArray(csd.remaining()).also { csd.get(it) }
            val frames = mutableListOf<AvcBoundary.Frame>()
            val buf = ByteBuffer.allocate(2 shl 20)
            while (extractor.sampleTrackIndex == 0) {
                buf.clear()
                val bytes = buf.array().copyOf(extractor.readSampleData(buf, 0))
                frames.add(AvcBoundary.Frame(start + extractor.sampleTime,
                    if (frames.isEmpty()) config + bytes else bytes))
                extractor.advance()
            }
            return frames
        } finally {
            extractor.release()
        }
    }

    @Test fun spliceWithReferenceEdges() = runBlocking {
        for (name in listOf("hdr", "hlg")) {
            val result = IndependentCut.export(source(name), cuts, false, File(out, "$name-fixture.m4v"), false) {
                _, start, _ -> reference(name, start)
            }
            check(result.encoded in listOf(39, 60) && result.encoded + result.copied == 240)
        }
    }

    @Test fun deviceEdgesOrExplicitCapabilityFailure() = runBlocking {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
            MediaFormat.MIMETYPE_VIDEO_HEVC in it.supportedTypes &&
                COLOR_FormatYUVP010 in it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC).colorFormats
        }
        val list = codecs.joinToString { it.name }
        for (name in listOf("hdr", "hlg")) {
            val file = File(out, "$name-device.m4v")
            val status = File(out, "$name-device.txt")
            status.writeText("P010=[$list] ")
            try {
                val method = IndependentCut.write(source(name), cuts, false, file)
                status.appendText("saved $method")
                check(method in listOf("own-copy-180-encode-60", "own-copy-201-encode-39"))
            } catch (failure: IndependentCut.HdrBoundaryException) {
                status.appendText("unavailable " + failure.stackTraceToString())
                check(!file.exists() && failure.cause is UnsupportedOperationException &&
                    failure.cause?.message?.startsWith("No compatible P010 codec") == true) { failure.stackTraceToString() }
            }
        }
    }
}
