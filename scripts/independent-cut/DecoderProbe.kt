package com.hebi.quickcut.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.File
import kotlin.math.abs

/** A first/last thumbnail can miss a decoder reset that drops pictures in the middle. */
internal object DecoderProbe {
    fun read(file: File, count: Int): String {
        val input = MediaExtractor()
        try {
            input.setDataSource(file.path)
            val track = (0 until input.trackCount).single {
                input.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            val format = input.getTrackFormat(track)
            input.selectTrack(track)
            val decoder = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
                val info = MediaCodec.BufferInfo()
                val end = SystemClock.elapsedRealtime() + 45_000
                var frames = 0
                var maxError = 0L
                var sentEnd = false
                while (true) {
                    check(SystemClock.elapsedRealtime() < end) { "Decode timeout after $frames frames" }
                    if (!sentEnd) {
                        val slot = decoder.dequeueInputBuffer(1000)
                        if (slot >= 0) {
                            val pts = input.sampleTime
                            if (pts < 0) {
                                decoder.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sentEnd = true
                            } else {
                                val n = input.readSampleData(checkNotNull(decoder.getInputBuffer(slot)), 0)
                                check(n > 0)
                                decoder.queueInputBuffer(slot, 0, n, pts, 0)
                                input.advance()
                            }
                        }
                    }
                    val slot = decoder.dequeueOutputBuffer(info, 2000)
                    if (slot < 0) continue
                    if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        maxError = maxOf(maxError, abs(info.presentationTimeUs - frames * 1_000_000L / 30))
                        frames++
                    }
                    decoder.releaseOutputBuffer(slot, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
                val ok = frames == count && maxError <= 1_000
                return "${decoder.name} $frames/$count maxPtsErrorUs=$maxError ok=$ok"
            } finally {
                decoder.release()
            }
        } finally {
            input.release()
        }
    }
}
