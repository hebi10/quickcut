package com.hebi.quickcut.media

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.editor.OriginalAction
import com.hebi.quickcut.editor.SingleExportSnapshot
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OriginalMediaActionsInstrumentedTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aSourceOutsideMediaStoreIsNeverDeleted() {
        val file = File(context.cacheDir, "quickcut-local-original.mp4")
        file.writeBytes(byteArrayOf(1, 2, 3, 4))
        try {
            assertThrows(UnsupportedOperationException::class.java) {
                OriginalMediaActions.prepareRequest(
                    context = context,
                    originalSources = listOf(Uri.fromFile(file).toString()),
                    savedOutputs = listOf(SingleExportSnapshot("content://media/external/video/media/90000", 3_000, true)),
                    action = OriginalAction.DELETE,
                )
            }
            assertTrue("Unsupported original must remain intact", file.exists())
        } finally {
            file.delete()
        }
    }

    @Test
    fun keepingAnOriginalCannotGenerateAnySystemDeletionRequest() {
        assertThrows(IllegalArgumentException::class.java) {
            OriginalMediaActions.prepareRequest(
                context = context,
                originalSources = listOf("content://media/external/video/media/11"),
                savedOutputs = listOf(SingleExportSnapshot("content://media/external/video/media/12", 3_000, true)),
                action = OriginalAction.KEEP,
            )
        }
    }

    @Test
    fun preparingRequestsRequiresAndroidUserConfirmationAndDoesNotDelete() = runBlocking {
        val source = File(context.cacheDir, "quickcut-fixture-to-register.mp4")
        val sourceStream = InstrumentationRegistry.getInstrumentation().context.assets
            .open("quickcut_fixture.mp4")
        sourceStream.use { input ->
            source.outputStream().use { output -> input.copyTo(output) }
        }
        val sourceUri = GalleryWriter(context).save(source)
        var savedCopy: Uri? = null
        try {
            val originalBytes = checkNotNull(context.contentResolver.openInputStream(sourceUri)).use { it.readBytes() }
            val outputUri = GalleryWriter(context).save(source).also { savedCopy = it }
            val metadata = MediaReader.metadata(context, outputUri)
            val output = SingleExportSnapshot(outputUri.toString(), metadata.durationMs, metadata.hasAudio)
            for (action in listOf(OriginalAction.TRASH, OriginalAction.DELETE)) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    assertThrows(UnsupportedOperationException::class.java) {
                        OriginalMediaActions.prepareRequest(context,
                            listOf(sourceUri.toString(), sourceUri.toString()), listOf(output), action)
                    }
                } else {
                    val request = OriginalMediaActions.prepareRequest(context,
                        listOf(sourceUri.toString(), sourceUri.toString()), listOf(output), action)
                    assertNotNull("System confirmation is required", request.intentSender)
                }
                assertTrue(
                    "Preparing or declining $action must not delete the source",
                    MediaReader.metadata(context, sourceUri).durationMs > 0L,
                )
                val retainedBytes = checkNotNull(context.contentResolver.openInputStream(sourceUri)).use { it.readBytes() }
                assertArrayEquals("Preparing or declining $action must leave every source byte intact",
                    originalBytes, retainedBytes)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                assertTrue(context.contentResolver.delete(outputUri, null, null) == 1)
                savedCopy = null
                for (action in listOf(OriginalAction.TRASH, OriginalAction.DELETE)) {
                    assertThrows(IllegalStateException::class.java) {
                        OriginalMediaActions.prepareRequest(context, listOf(sourceUri.toString()), listOf(output), action)
                    }
                }
                assertArrayEquals(originalBytes, checkNotNull(context.contentResolver.openInputStream(sourceUri))
                    .use { it.readBytes() })
            }
        } finally {
            savedCopy?.let { context.contentResolver.delete(it, null, null) }
            context.contentResolver.delete(sourceUri, null, null)
            source.delete()
        }
    }
}
