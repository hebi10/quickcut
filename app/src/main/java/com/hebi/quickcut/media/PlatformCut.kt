package com.hebi.quickcut.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.hebi.quickcut.editor.VideoClip
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Give the extractor the provider's descriptor directly. A content grant may
 * allow reading that handle without granting permission to reopen a file path.
 * Open independent handles for concurrent video and audio seeks. */
internal class CutInput(private val context: Context, private val uri: Uri) {
    var size: Long = -1
        private set

    @Synchronized
    fun open(reader: MediaExtractor) {
        checkNotNull(context.contentResolver.openAssetFileDescriptor(uri, "r")).use { asset ->
            val length = asset.length
            require(length > 0 && (size == -1L || size == length))
            reader.setDataSource(asset.fileDescriptor, asset.startOffset, length)
            size = length
        }
    }
}

/** Single, frame-aligned cuts only. The caller retains the native path on refusal. */
internal object PlatformCut {
    suspend fun tryExport(
        context: Context, clip: VideoClip, destination: File, copyOnly: Boolean, onProgress: (Int?) -> Unit,
    ): NativeSmartCutResult? {
        if (clip.sourceDurationMs > 300_000L || clip.durationUs > 30_000_000L ||
            clip.crop != null || clip.textLayers.isNotEmpty() ||
            (!clip.muted && clip.hasAudio && !clip.audio.isDefault)) return null
        // Avoid indexing media when the requested frame times cannot be represented.
        if (!onGrid(clip.startUs) || !onGrid(clip.endUs)) return null
        val uri = Uri.parse(clip.uri)
        val staging = File(destination.parentFile, "quickcut_edge_${UUID.randomUUID()}.mp4")
        val ranges = listOf(clip.startUs until clip.endUs)
        if (uri.scheme != "content" && uri.scheme != "file") return null
        check(!destination.exists() && !staging.exists())
        onProgress(null)
        return try {
            currentCoroutineContext().ensureActive()
            val counts = IndependentCut.export(CutInput(context, uri), ranges,
                clip.muted || !clip.hasAudio, staging, copyOnly)
            currentCoroutineContext().ensureActive()
            check(!copyOnly || counts.encoded == 0)
            if (destination.exists() || !staging.renameTo(destination)) return null
            NativeSmartCutResult(counts.copied.toLong(), counts.encoded.toLong(), independent = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            // Only this invocation's unpublished staging file, never the source or a gallery URI.
            if (staging.exists()) staging.delete()
        }
    }

    private fun onGrid(us: Long): Boolean {
        if (us !in 0L..300_000_000L) return false
        val remainder = us * 30 % 1_000_000L
        return remainder <= 60 || remainder >= 999_940
    }

    /** Called only after both exact paths declined or output validation failed. */
    suspend fun checkFallback(context: Context, clip: VideoClip) = withContext(Dispatchers.IO) {
        val reader = MediaExtractor()
        try {
            reader.setDataSource(context, Uri.parse(clip.uri), null)
            for (i in 0 until reader.trackCount) {
                val track = reader.getTrackFormat(i)
                val mime = track.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/")) continue
                val transfer = track.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)
                check(mime != MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION &&
                    transfer != MediaFormat.COLOR_TRANSFER_ST2084 && transfer != MediaFormat.COLOR_TRANSFER_HLG &&
                    !track.containsKey(MediaFormat.KEY_HDR_STATIC_INFO) &&
                    !track.containsKey(MediaFormat.KEY_HDR10_PLUS_INFO)) {
                    "HDR을 유지할 수 없어 저장을 중단했습니다. 키프레임에 맞춰 다시 선택해 주세요."
                }
            }
        } finally {
            reader.release()
        }
    }
}
