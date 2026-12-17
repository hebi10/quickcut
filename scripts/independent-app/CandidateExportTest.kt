package com.hebi.quickcut.media

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.VideoClip
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateExportTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private fun fixture(name: String = "bframes"): File {
        val source = File(context.cacheDir, "candidate-$name.mp4")
        test.context.assets.open("quickcut_$name.mp4").use { asset ->
            source.outputStream().use { asset.copyTo(it) }
        }
        return source
    }

    @Test fun plainCutReencodesOnlyTheLeadingEdge(): Unit = runBlocking {
        val source = fixture("keyframes")
        val timeline = EditTimeline(listOf(VideoClip(1L, Uri.fromFile(source).toString(), 8000L,
            startMs = 700L, endMs = 3700L, hasAudio = true)))
        val dest = File(context.cacheDir, "single-result.mp4")
        val report = NativeSmartCutTrimmer.tryExport(context, timeline, dest, {})
        assertEquals(NativeSmartCutResult(51L, 39L), report)
        MediaReader.validateExport(dest, 3000L, true)
    }

    @Test fun hdrCopyOnlyAllowsSafeNonKeyframeEnd(): Unit = runBlocking {
        val source = fixture("hdr")
        val timeline = EditTimeline(listOf(VideoClip(1L, Uri.fromFile(source).toString(), 4000L,
            startMs = 2000L, endMs = 3700L, hasAudio = true)))
        val dest = File(context.cacheDir, "hdr-prefix.mp4")
        val report = NativeSmartCutTrimmer.tryExport(context, timeline, dest, {}, copyVideoOnly = true)
        assertEquals(NativeSmartCutResult(51L, 0L), report)
        assertTrue(dest.length() > 0)
    }

    @Test fun hlgRepeatedTransferAllowsTheSameCut(): Unit = runBlocking {
        val source = fixture("hlg")
        val timeline = EditTimeline(listOf(VideoClip(1L, Uri.fromFile(source).toString(), 4000L,
            startMs = 2000L, endMs = 3700L, hasAudio = true)))
        val dest = File(context.cacheDir, "hlg-prefix.mp4")
        assertEquals(NativeSmartCutResult(51L, 0L),
            NativeSmartCutTrimmer.tryExport(context, timeline, dest, {}, copyVideoOnly = true))
        assertTrue(dest.length() > 0)
    }

    @Test fun unrepresentableHdrCutCannotFallThroughToUnverifiedTranscode(): Unit = runBlocking {
        val source = fixture("hdr")
        val clip = VideoClip(1L, Uri.fromFile(source).toString(), 4000L,
            startMs = 701L, endMs = 3700L, hasAudio = true)
        val timeline = EditTimeline(listOf(clip))
        val dest = File(context.cacheDir, "unrepresentable.mp4")
        assertEquals(null, NativeSmartCutTrimmer.tryExport(context, timeline, dest, {}))
        assertTrue(!dest.exists())
        val error = runCatching { NativeSmartCutTrimmer.checkFallback(context, timeline) }.exceptionOrNull()
        assertTrue(error is IllegalStateException && error.message.orEmpty().contains("HDR"))
    }

    @Test fun exportWithActualGalleryWriterAndNoNativeEngine(): Unit = runBlocking {
        val source = fixture()
        val digest = MessageDigest.getInstance("SHA-256")
        val before = digest.digest(source.readBytes())
        val clip = VideoClip(1L, Uri.fromFile(source).toString(), 8000L,
            startMs = 700L, endMs = 3700L, hasAudio = true)
        val timeline = EditTimeline(listOf(clip, clip.copy(id = 2, startMs = 4700L, endMs = 7700L)))
        var method: ExportMethod? = null
        val output = VideoExporter(context).export(timeline, onProgress = {}, onFinalizing = {},
            exportMode = ExportMode.ALLOW_REENCODE, onReport = { method = it.method })
        try {
            assertEquals(ExportMethod.PARTIAL_REENCODE, method)
            MediaReader.validateExport(context, output, 6000L, expectAudio = true)
            assertArrayEquals(before, digest.digest(source.readBytes()))
        } finally {
            // Only the synthetic gallery entry created by this test on the disposable runner.
            context.contentResolver.delete(output, null, null)
        }
    }

    @Test fun recommendationNeverExtendsSelectionOrReencodesWithoutConsent(): Unit = runBlocking {
        val source = fixture()
        val timeline = EditTimeline(listOf(VideoClip(1L, Uri.fromFile(source).toString(), 8000L,
            startMs = 700L, endMs = 7700L, hasAudio = true)))
        assertEquals(listOf(2_000_000L to 6_000_000L),
            NativeSmartCutTrimmer.suggestCopyRangesUs(context, timeline))
        val dest = File(context.cacheDir, "no-encode.mp4")
        assertEquals(null, NativeSmartCutTrimmer.tryExport(context, timeline, dest, {}, copyVideoOnly = true))
        assertTrue(!dest.exists())
    }
}
