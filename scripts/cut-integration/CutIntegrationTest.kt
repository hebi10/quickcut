package com.hebi.quickcut.media

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.VideoClip
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Copied only into the PR runner's androidTest source set. */
class CutIntegrationTest {
    private val app = InstrumentationRegistry.getInstrumentation()
    private val context = app.targetContext
    private val evidence = File(checkNotNull(
        InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
    ))

    private fun source(name: String): File {
        val file = File(context.cacheDir, "input-$name.mp4")
        app.context.assets.open("quickcut_$name.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        return file
    }

    private suspend fun trim(uri: Uri, start: Long, end: Long, name: String, copyOnly: Boolean = false): NativeSmartCutResult {
        val timeline = EditTimeline(listOf(VideoClip(1L, uri.toString(), 8000L,
            startMs = start, endMs = end, hasAudio = true)))
        val output = File(context.cacheDir, "cut-$name.mp4")
        val report = NativeSmartCutTrimmer.tryExport(context, timeline, output, {}, copyVideoOnly = copyOnly)
        if (name == "avc" && report?.independent != true) {
            // Preserve a rejected synthetic export for host-side frame diagnosis.
            // The production entry point must still succeed independently.
            val rejected = File(context.cacheDir, "rejected.mp4")
            IndependentCut.export(CutInput(context, uri), listOf(start * 1000 until end * 1000),
                false, rejected, false)
            rejected.copyTo(File(evidence, rejected.name))
            fun picture(input: Uri, time: Long, label: String) {
                val reader = android.media.MediaMetadataRetriever()
                try {
                    reader.setDataSource(context, input)
                    val frame = checkNotNull(reader.getScaledFrameAtTime(time,
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST, 160, 120))
                    File(evidence, "$label.png").outputStream().use {
                        check(frame.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    frame.recycle()
                } finally {
                    reader.release()
                }
            }
            picture(uri, start * 1000, "before")
            picture(Uri.fromFile(rejected), 0, "after")
            picture(uri, end * 1000 - 33_333, "before-end")
            picture(Uri.fromFile(rejected), (end - start) * 1000 - 33_333, "after-end")
        }
        checkNotNull(report) { "Cut declined for $name" }
        if (!copyOnly) MediaReader.validateExport(output, end - start, true)
        output.copyTo(File(evidence, "$name.mp4"))
        return report
    }

    @Test fun contentUriPreservesSourceAndCopiesSafeTail(): Unit = runBlocking {
        val original = source("keyframes").readBytes()
        val resolver = context.contentResolver
        val input = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "integration-source.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            checkNotNull(resolver.openOutputStream(input)).use { it.write(original) }
            check(resolver.update(input, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1)
            val result = trim(input, 700L, 3700L, "avc")
            assertTrue(result.independent)
            assertEquals(51L, result.copiedPackets)
            assertEquals(39L, result.encodedPackets)
            assertArrayEquals(original, checkNotNull(resolver.openInputStream(input)).use { it.readBytes() })
        } finally {
            // This row belongs to this test on the ephemeral emulator.
            resolver.delete(input, null, null)
        }
    }

    private fun prefix(name: String): Unit = runBlocking {
        val uri = Uri.fromFile(source(name))
        val result = trim(uri, 2000L, 3700L, name, copyOnly = true)
        assertTrue(result.independent)
        assertEquals(51L, result.copiedPackets)
        assertEquals(0L, result.encodedPackets)
    }

    @Test fun pqPrefix() = prefix("pq")
    @Test fun hlgPrefix() = prefix("hlg")

    @Test fun rotatedVideoRetainsNativePath(): Unit = runBlocking {
        val result = trim(Uri.fromFile(source("rotated")), 3000L, 7500L, "rotated")
        assertFalse(result.independent)
        assertTrue(result.copiedPackets > 0L && result.encodedPackets > 0L)
    }
}
