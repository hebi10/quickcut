package com.hebi.quickcut.media

import android.content.Context
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.hebi.quickcut.editor.EditTimeline
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Source-compatible adapter used by the separate lab APK. No native entry points. */
internal data class NativeSmartCutResult(val copiedPackets: Long, val encodedPackets: Long)

internal object NativeSmartCutTrimmer {
    private suspend fun <T> withSource(context: Context, timeline: EditTimeline,
        block: suspend (File, List<LongRange>) -> T): T? {
        val cuts = NativeSmartCutPlan.rangesUs(timeline)?.asList()?.chunked(2)?.map { it[0] until it[1] }
            ?: return null
        val uri = Uri.parse(timeline.clips.first().uri)
        if (uri.scheme == "file") return block(File(checkNotNull(uri.path)), cuts)
        if (uri.scheme != "content") return null
        return context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
            val fd = asset.parcelFileDescriptor
            if (asset.startOffset != 0L || fd.statSize <= 0L ||
                (asset.declaredLength >= 0L && asset.declaredLength != fd.statSize)) return@use null
            block(File("/proc/self/fd/${fd.fd}"), cuts)
        }
    }

    suspend fun tryExport(
        context: Context, timeline: EditTimeline, destination: File, onProgress: (Int?) -> Unit,
        onUnavailable: (FastExportReason) -> Unit = {}, copyVideoOnly: Boolean = false,
        openPendingDestinationFd: (suspend () -> Int)? = null,
    ): NativeSmartCutResult? = withContext(Dispatchers.IO) {
        // Keep the existing staged validation and publication path even on API 29.
        if (openPendingDestinationFd != null) return@withContext null
        NativeSmartCutPlan.unavailableReason(timeline)?.let {
            onUnavailable(it)
            return@withContext null
        }
        onProgress(null)
        val first = timeline.clips.first()
        try {
            withSource(context, timeline) { source, ranges ->
                val result = IndependentCut.export(source, ranges, first.muted || !first.hasAudio,
                    destination, copyVideoOnly)
                currentCoroutineContext().ensureActive()
                NativeSmartCutResult(result.copied.toLong(), result.encoded.toLong())
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: UnsupportedOperationException) {
            if (!copyVideoOnly && failure is IndependentCut.HdrBoundaryException) {
                throw IllegalStateException("HDR을 유지할 수 있는 키프레임 구간을 선택해 주세요.", failure)
            }
            onUnavailable(FastExportReason.CODEC_CONFIGURATION)
            null
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            onUnavailable(FastExportReason.CODEC_CONFIGURATION)
            null
        }
    }

    // Covers unsupported edit points as well as failures during staged validation.
    suspend fun checkFallback(context: Context, timeline: EditTimeline) = withContext(Dispatchers.IO) {
        for (uri in timeline.clips.map { it.uri }.distinct()) {
            ensureActive()
            val reader = MediaExtractor()
            try {
                reader.setDataSource(context, Uri.parse(uri), null)
                for (i in 0 until reader.trackCount) {
                    val track = reader.getTrackFormat(i)
                    val mime = track.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!mime.startsWith("video/")) continue
                    val transfer = track.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)
                    val profile = track.getInteger(MediaFormat.KEY_PROFILE, 0)
                    val highDepth = mime == MediaFormat.MIMETYPE_VIDEO_HEVC && profile in setOf(
                        CodecProfileLevel.HEVCProfileMain10, CodecProfileLevel.HEVCProfileMain10HDR10,
                        CodecProfileLevel.HEVCProfileMain10HDR10Plus)
                    check(!highDepth && mime != MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION &&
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

    suspend fun suggestCopyRangesUs(
        context: Context, timeline: EditTimeline, onProgress: (Int?) -> Unit = {},
    ): List<Pair<Long, Long>>? = withContext(Dispatchers.IO) {
        onProgress(null)
        try {
            withSource(context, timeline) { file, ranges -> IndependentCut.recommend(file, ranges) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }
}
