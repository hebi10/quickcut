package com.hebi.quickcut.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.Looper
import com.hebi.quickcut.editor.EditTimeline
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Whole files only. A single MP4 track needs identical decoder configuration at every join. */
internal object FastMp4Join {
    private data class Tracks(
        val video: List<Int>,
        val codec: String,
        val videoHeaders: List<ByteBuffer?>,
        val audio: List<Int>?,
        val audioHeader: ByteBuffer?,
    )

    private fun header(format: MediaFormat, key: String): ByteBuffer? =
        format.getByteBuffer(key)?.duplicate()?.let { input ->
            require(input.remaining() in 1..1_048_576)
            ByteBuffer.wrap(ByteArray(input.remaining()).also { input.get(it) })
        }

    private fun tracks(reader: MediaExtractor, plan: FastMp4Trimmer.Plan): Tracks {
        val video = reader.getTrackFormat(plan.videoTrack)
        val audio = plan.audioTrack?.let { reader.getTrackFormat(it) }
        val mime = requireNotNull(video.getString(MediaFormat.KEY_MIME))
        require(mime == MediaFormat.MIMETYPE_VIDEO_AVC || mime == MediaFormat.MIMETYPE_VIDEO_HEVC)
        require(!PlatformCut.hasHdrSignal(video))
        val headers = listOf(header(video, "csd-0"), header(video, "csd-1"), header(video, "csd-2"))
        require(headers.first() != null && (mime != MediaFormat.MIMETYPE_VIDEO_AVC || headers[1] != null))
        val spec = listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT, MediaFormat.KEY_ROTATION,
            MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_RANGE, MediaFormat.KEY_COLOR_TRANSFER,
            MediaFormat.KEY_FRAME_RATE, MediaFormat.KEY_PROFILE, MediaFormat.KEY_LEVEL)
        val rateAndChannels = audio?.let {
            require(it.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC)
            require(it.getInteger(MediaFormat.KEY_ENCODER_DELAY, 0) == 0 &&
                it.getInteger(MediaFormat.KEY_ENCODER_PADDING, 0) == 0)
            val rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val config = checkNotNull(header(it, "csd-0"))
            require(config.remaining() in 2..64 && channels in 1..2 && rate in listOf(44_100, 48_000))
            val asc = config.short.toInt() and 0xffff
            require(asc ushr 11 == 2 && (asc ushr 7 and 15) == (if (rate == 48_000) 3 else 4))
            require((asc ushr 3 and 15) == channels && (asc and 7) == 0)
            listOf(rate, channels)
        }
        return Tracks(spec.map { video.getInteger(it, -1) }, mime, headers, rateAndChannels,
            audio?.let { checkNotNull(header(it, "csd-0")) })
    }

    /** Reject delayed starts, incomplete tails and accumulated rounding during planning too. */
    private fun checkBounds(reader: MediaExtractor, plan: FastMp4Trimmer.Plan, offset: Long, spec: Tracks) {
        val duration = reader.getTrackFormat(plan.videoTrack).getLong(MediaFormat.KEY_DURATION)
        require(kotlin.math.abs(duration - plan.endUs) <= 1_000L)
        val track = plan.audioTrack ?: return
        val clock = JoinAudioClock(checkNotNull(spec.audio).first())
        val end = offset + plan.endUs
        val packets = clock.nearestPacket(end)
        require(clock.matches(packets, end))
        reader.selectTrack(track)
        reader.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        require(reader.sampleTrackIndex == track && reader.sampleTime == 0L)
        reader.seekTo((plan.endUs - 80_000L).coerceAtLeast(0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        var last = -1L
        var n = 0
        while (reader.sampleTrackIndex == track) {
            require(++n <= 8)
            last = reader.sampleTime
            if (!reader.advance()) break
        }
        require(last >= 0 && clock.matches(packets - 1, offset + last))
        reader.unselectTrack(track)
    }

    private suspend fun inspect(context: Context, timeline: EditTimeline, output: File?,
        onProgress: (Int?) -> Unit): Long? = withContext(Dispatchers.IO) {
        val clips = timeline.clips
        if (clips.size !in 2..256 || clips.all { it.uri == clips.first().uri } ||
            clips.any { it.startUs != 0L || it.endUs != it.sourceDurationMs * 1_000L ||
                it.crop != null || it.textLayers.isNotEmpty() ||
                (!it.muted && it.hasAudio && !it.audio.isDefault) }) return@withContext null
        var reference: Tracks? = null
        var muxer: MediaMuxer? = null
        var videoOut = -1
        var audioOut: Int? = null
        var offset = 0L
        var samples = 0L
        val main = Handler(Looper.getMainLooper())
        try {
            for (clip in clips) {
                currentCoroutineContext().ensureActive()
                val plan = FastMp4Trimmer.prepare(context, clip) ?: return@withContext null
                val reader = MediaExtractor()
                try {
                    reader.setDataSource(context, plan.source, null)
                    val spec = tracks(reader, plan)
                    if (reference == null) reference = spec else if (reference != spec) return@withContext null
                    checkBounds(reader, plan, offset, spec)
                    reader.selectTrack(plan.videoTrack)
                    reader.seekTo(0L, MediaExtractor.SEEK_TO_NEXT_SYNC)
                    require(reader.sampleTime == 0L &&
                        FastMp4Trimmer.isClosedSyncSample(reader, reader.getTrackFormat(plan.videoTrack)))
                    if (output == null) {
                        offset += clip.durationUs
                        continue
                    }
                    val writer = muxer ?: MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also {
                        muxer = it
                        videoOut = it.addTrack(reader.getTrackFormat(plan.videoTrack))
                        audioOut = plan.audioTrack?.let { track -> it.addTrack(reader.getTrackFormat(track)) }
                        it.setOrientationHint(plan.rotationDegrees)
                        it.start()
                    }
                    plan.audioTrack?.let { reader.selectTrack(it) }
                    reader.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    samples += FastMp4Trimmer.copySamples(reader, plan, writer, videoOut, audioOut,
                        offset, timeline.totalDurationUs, joining = true) { percent -> main.post { onProgress(percent) } }
                    offset += clip.durationUs
                } finally {
                    reader.release()
                }
            }
            currentCoroutineContext().ensureActive()
            muxer?.stop()
            samples
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            runCatching { muxer?.release() }
        }
    }

    suspend fun canJoin(context: Context, timeline: EditTimeline): Boolean =
        inspect(context, timeline, null, {}) != null

    suspend fun tryExport(context: Context, timeline: EditTimeline, output: File,
        onProgress: (Int?) -> Unit): NativeSmartCutResult? {
        check(!output.exists())
        val count = inspect(context, timeline, output, onProgress) ?: return null
        return NativeSmartCutResult(count, 0L, audioCopied = true)
    }
}
