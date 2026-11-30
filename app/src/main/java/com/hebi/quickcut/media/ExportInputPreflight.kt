package com.hebi.quickcut.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.VideoClip
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class ExportInputIssue(val explanation: String) {
    MISSING("원본 영상을 읽을 수 없습니다. 저장소·연결 상태를 확인하고 같은 원본을 다시 선택해 주세요."),
    PERMISSION("원본 영상의 읽기 권한을 사용할 수 없습니다. 같은 원본을 다시 선택해 주세요."),
    NO_VIDEO("원본에 영상 트랙이 없습니다. 다른 영상을 선택해 주세요."),
    ENCRYPTED("선택한 구간에 보호된 영상 데이터가 있습니다. 보호되지 않은 영상을 선택해 주세요."),
    UNREADABLE_SAMPLE("선택한 구간의 영상 데이터를 읽지 못했습니다. 원본을 확인하거나 구간을 변경해 주세요."),
}

internal data class ExportInputFailure(val issue: ExportInputIssue, val clipIndex: Int) {
    fun message(clipCount: Int): String =
        if (clipCount > 1) "타임라인 ${clipIndex + 1}번 클립 · ${issue.explanation}" else issue.explanation
}

internal class ExportInputException(val failure: ExportInputFailure, clipCount: Int) :
    IOException(failure.message(clipCount))

/** Confirms observable blockers only; successful inspection does not guarantee export. */
internal object ExportInputPreflight {
    private const val MAX_SAMPLE_BYTES = 256 * 1024
    private const val MAX_SAMPLE_STEPS_PER_RANGE = 16
    private const val MAX_SAMPLE_RANGES = 4
    private const val SAMPLE_REVIEW_MS = 120L

    suspend fun inspect(context: Context, timeline: EditTimeline, checkSamples: Boolean = true): ExportInputFailure? =
        withContext(Dispatchers.IO) {
            for ((source, clips) in timeline.clips.withIndex().groupBy { it.value.uri }) {
                currentCoroutineContext().ensureActive()
                inspectSource(context, Uri.parse(source), clips, checkSamples)?.let { return@withContext it }
            }
            null
        }

    private suspend fun inspectSource(
        context: Context,
        uri: Uri,
        clips: List<IndexedValue<VideoClip>>,
        checkSamples: Boolean,
    ): ExportInputFailure? {
        fun failure(issue: ExportInputIssue) = ExportInputFailure(issue, clips.first().index)
        if (uri.scheme == "file" && uri.path?.let { File(it).isFile } != true) return failure(ExportInputIssue.MISSING)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val mimes = (0 until extractor.trackCount).map {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
            }
            val track = mimes.indexOfFirst { it?.startsWith("video/") == true }
            if (track < 0) {
                return if (mimes.any { it?.startsWith("audio/") == true } && confirmsAudioOnly(context, uri)) {
                    failure(ExportInputIssue.NO_VIDEO)
                } else null
            }
            if (!checkSamples) return null
            extractor.selectTrack(track)
            return inspectSamples(extractor, clips)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            return failure(ExportInputIssue.PERMISSION)
        } catch (_: FileNotFoundException) {
            return failure(ExportInputIssue.MISSING)
        } catch (_: Exception) {
            // MediaExtractor can reject a readable container that another save path handles.
            return providerAccessIssue(context, uri)?.let(::failure)
        } finally {
            extractor.release()
        }
    }

    private suspend fun inspectSamples(
        extractor: MediaExtractor,
        clips: List<IndexedValue<VideoClip>>,
    ): ExportInputFailure? {
        val started = SystemClock.elapsedRealtime()
        val buffer by lazy { ByteBuffer.allocate(MAX_SAMPLE_BYTES) }
        val ranges = if (clips.size <= MAX_SAMPLE_RANGES) clips else clips.take(2) + clips.takeLast(2)
        for ((index, clip) in ranges) {
            if (SystemClock.elapsedRealtime() - started >= SAMPLE_REVIEW_MS) break
            currentCoroutineContext().ensureActive()
            extractor.seekTo(clip.startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            for (step in 0 until MAX_SAMPLE_STEPS_PER_RANGE) {
                if (SystemClock.elapsedRealtime() - started >= SAMPLE_REVIEW_MS) break
                currentCoroutineContext().ensureActive()
                val timestamp = extractor.sampleTime
                if (timestamp < 0L || timestamp >= clip.endUs) break
                if (timestamp >= clip.startUs) {
                    if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0) {
                        return ExportInputFailure(ExportInputIssue.ENCRYPTED, index)
                    }
                    val size = extractor.sampleSize
                    if (size in 1L..MAX_SAMPLE_BYTES.toLong()) {
                        buffer.clear()
                        if (extractor.readSampleData(buffer, 0).toLong() != size) {
                            return ExportInputFailure(ExportInputIssue.UNREADABLE_SAMPLE, index)
                        }
                        break
                    }
                }
                if (!extractor.advance()) break
            }
        }
        return null
    }

    private fun confirmsAudioOnly(context: Context, uri: Uri): Boolean {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            return retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes" &&
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes"
        } finally {
            retriever.release()
        }
    }

    private fun providerAccessIssue(context: Context, uri: Uri): ExportInputIssue? {
        if (uri.scheme != "content") return null
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            ExportInputIssue.PERMISSION
        } catch (_: FileNotFoundException) {
            ExportInputIssue.MISSING
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }
}
