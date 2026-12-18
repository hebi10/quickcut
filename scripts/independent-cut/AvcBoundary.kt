package com.hebi.quickcut.media

import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.nio.ByteBuffer

/** Experiment only. Closed GOPs, 8-bit SDR AVC or HEVC Main, 30 fps, one short edge at a time. */
internal object AvcBoundary {
    data class Frame(val ptsUs: Long, val data: ByteArray)

    private const val YUV = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
    private const val EOS = MediaCodec.BUFFER_FLAG_END_OF_STREAM

    // Baseline/CAVLC edges need some headroom over a High profile source.
    // Use a resolution floor for quiet sources and a fixed budget for small clips.
    internal fun edgeRate(width: Int, height: Int, hevc: Boolean, sourceBps: Int): Int {
        require(width in 2..1920 && height in 2..1080)
        val pixels = width.toLong() * height
        val floor = pixels * (if (hevc) 5 else 6)
        val ceiling = (pixels * 18).coerceIn(1_000_000L, 36_000_000L)
        val estimate = if (sourceBps > 0) sourceBps.toLong() * (if (hevc) 9 else 10) / 4
            else pixels * (if (hevc) 7 else 9)
        return maxOf(floor, estimate).coerceIn(512_000L, ceiling).toInt()
    }

    private fun sourceRate(input: MediaFormat, path: String): Int {
        val declared = input.getInteger(MediaFormat.KEY_BIT_RATE, 0)
        if (declared > 0) return declared
        val durationUs = input.getLong(MediaFormat.KEY_DURATION, 0L)
        if (durationUs <= 0L) return 0
        // A conservative upper estimate when only the whole file size is known.
        return (java.io.File(path).length() * 8_000_000.0 / durationUs).toInt()
    }

    /** Presentation-ordered Annex B access units starting with parameter sets and an IDR (or HEVC CRA). */
    fun encode(path: String, startUs: Long, endUs: Long, hevc: Boolean = false): List<Frame> {
        require(startUs >= 0 && endUs > startUs && endUs - startUs <= 5_000_000L)
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val source = MediaExtractor()
        try {
            source.setDataSource(path)
            val track = (0 until source.trackCount).first { source.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == mime }
            source.selectTrack(track)
            source.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val input = source.getTrackFormat(track)
            val width = input.getInteger(MediaFormat.KEY_WIDTH)
            val height = input.getInteger(MediaFormat.KEY_HEIGHT)
            require(width in 2..1920 && height in 2..1080 && width % 2 == 0 && height % 2 == 0)
            require(input.getInteger(MediaFormat.KEY_FRAME_RATE, 30) == 30)
            val transfer = input.getInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            if ((transfer != MediaFormat.COLOR_TRANSFER_SDR_VIDEO && transfer != 0) ||
                input.containsKey(MediaFormat.KEY_HDR_STATIC_INFO) || input.containsKey(MediaFormat.KEY_HDR10_PLUS_INFO)
            ) throw UnsupportedOperationException("HDR transfer or metadata cannot use an SDR boundary")
            if (hevc) {
                val profile = input.getInteger(MediaFormat.KEY_PROFILE, 0)
                if (profile != 0 && profile != MediaCodecInfo.CodecProfileLevel.HEVCProfileMain) {
                    throw UnsupportedOperationException("Expected HEVC Main 8-bit, found profile $profile")
                }
                // Some extractors omit KEY_PROFILE. Check the bitstream before requesting 8-bit output.
                requireHevcMain(checkNotNull(input.getByteBuffer("csd-0")).annexB())
            } else if (input.getInteger(MediaFormat.KEY_PROFILE, 0) == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10) {
                throw UnsupportedOperationException("AVC High 10 cannot use an 8-bit boundary")
            }
            input.setInteger(MediaFormat.KEY_COLOR_FORMAT, YUV)
            val output = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, YUV)
                setInteger(MediaFormat.KEY_BIT_RATE, edgeRate(width, height, hevc, sourceRate(input, path)))
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                // The AVC splice writer rewrites slice IDs and requires CAVLC.
                setInteger(MediaFormat.KEY_PROFILE, if (hevc) MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
                    else MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 6)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                for (key in listOf(MediaFormat.KEY_COLOR_RANGE, MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_TRANSFER)) {
                    if (input.containsKey(key)) setInteger(key, input.getInteger(key))
                }
            }
            val decoder = MediaCodec.createDecoderByType(mime)
            try {
                decoder.configure(input, null, null, 0)
                decoder.start()
                val encoder = MediaCodec.createEncoderByType(mime)
                try {
                    encoder.configure(output, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    encoder.start()
                    return pump(source, decoder, encoder, startUs, endUs, width, height, hevc)
                } finally {
                    encoder.release()
                }
            } finally {
                decoder.release()
            }
        } finally {
            source.release()
        }
    }

    // IndependentCut prevalidates the 30 fps grid. In decode order reference
    // pictures arrive before their dependants, including references past endUs.
    internal class InputWindow(private val startUs: Long, private val endUs: Long) {
        private val tolerance = 2L * 2 * 30 // IndependentCut allows ±2 µs at each endpoint.
        private val duration = (endUs - startUs) * 30
        private val count = ((duration + 500_000L) / 1_000_000L).toInt()
        private val seen = BooleanArray(count)
        private var remaining = count
        private var onGrid = count > 0 && kotlin.math.abs(duration - count * 1_000_000L) <= tolerance
        val complete get() = onGrid && remaining == 0

        fun queued(pts: Long) {
            if (!onGrid || pts < startUs || pts >= endUs) return
            val offset = (pts - startUs) * 30
            val frame = ((offset + 500_000L) / 1_000_000L).toInt()
            if (frame !in seen.indices || kotlin.math.abs(offset - frame * 1_000_000L) > tolerance) {
                onGrid = false
            } else if (!seen[frame]) {
                seen[frame] = true
                remaining--
            }
        }
    }

    private fun pump(
        source: MediaExtractor, decoder: MediaCodec, encoder: MediaCodec,
        startUs: Long, endUs: Long, width: Int, height: Int, hevc: Boolean,
    ): List<Frame> {
        val started = SystemClock.elapsedRealtime()
        val deadline = started + 20_000L
        var queued = 0
        var copyNs = 0L
        var waitNs = 0L
        fun guard() = check(SystemClock.elapsedRealtime() < deadline) { "Video boundary timeout at $startUs" }
        val frames = mutableListOf<Frame>()
        val accepted = mutableListOf<Long>()
        val encoded = MediaCodec.BufferInfo()
        var config: ByteArray? = null
        var finished = false
        fun drain(timeoutUs: Long): Boolean {
            guard()
            val index = encoder.dequeueOutputBuffer(encoded, timeoutUs)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = encoder.outputFormat
                val first = checkNotNull(format.getByteBuffer("csd-0")).annexB()
                config = if (hevc) first.also(::requireHevcMain)
                    else first + checkNotNull(format.getByteBuffer("csd-1")).annexB()
            }
            if (index < 0) return index != MediaCodec.INFO_TRY_AGAIN_LATER
            try {
                if (encoded.size > 0 && encoded.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val packet = checkNotNull(encoder.getOutputBuffer(index)).annexB()
                    val data = if (frames.isEmpty()) {
                        check(encoded.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) { "Edge lacks sync sample" }
                        if (hevc) {
                            val firstSlice = packet.hevcHeaders().firstOrNull { it.second < 32 }
                            check(firstSlice != null && firstSlice.second in 19..21) { "HEVC edge lacks IDR or CRA" }
                        }
                        checkNotNull(config) + packet
                    } else packet
                    check(encoded.presentationTimeUs == accepted[frames.size]) { "Encoder reordered or shifted frames" }
                    frames.add(Frame(encoded.presentationTimeUs, data))
                }
                finished = encoded.flags and EOS != 0
            } finally {
                encoder.releaseOutputBuffer(index, false)
            }
            return true
        }
        fun acquire(): Int {
            var waitUs = 0L
            while (true) {
                val before = if (waitUs == 0L) 0L else SystemClock.elapsedRealtimeNanos()
                val index = encoder.dequeueInputBuffer(waitUs)
                if (waitUs != 0L) waitNs += SystemClock.elapsedRealtimeNanos() - before
                if (index >= 0) return index
                waitUs = if (drain(0)) 0L else 1_000L
            }
        }

        val decoded = MediaCodec.BufferInfo()
        val window = InputWindow(startUs, endUs)
        val copier = PlaneCopier()
        var inputEnded = false
        while (true) {
            guard()
            while (!inputEnded) {
                val slot = decoder.dequeueInputBuffer(0)
                if (slot < 0) break
                val time = if (window.complete) -1L else source.sampleTime
                // In decode order a future reference can precede wanted B pictures.
                if (time < 0 || (time >= endUs && source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)) {
                    decoder.queueInputBuffer(slot, 0, 0, 0L, EOS)
                    inputEnded = true
                } else {
                    val size = source.readSampleData(checkNotNull(decoder.getInputBuffer(slot)), 0)
                    check(size > 0)
                    decoder.queueInputBuffer(slot, 0, size, time, 0)
                    queued++
                    window.queued(time)
                    if (!window.complete) source.advance()
                }
            }
            val pending = frames.size < accepted.size
            var index = if (pending) decoder.dequeueOutputBuffer(decoded, 0L) else MediaCodec.INFO_TRY_AGAIN_LATER
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (pending && drain(0L)) continue
                val before = SystemClock.elapsedRealtimeNanos()
                index = decoder.dequeueOutputBuffer(decoded, 1_000L)
                waitNs += SystemClock.elapsedRealtimeNanos() - before
            }
            if (index < 0) continue
            try {
                val pts = decoded.presentationTimeUs
                if (decoded.size > 0) {
                    if (pts >= endUs) break
                    if (pts >= startUs) {
                        check(accepted.isEmpty() || pts > accepted.last())
                        val slot = acquire()
                        val before = SystemClock.elapsedRealtimeNanos()
                        copy420(checkNotNull(decoder.getOutputImage(index)),
                            checkNotNull(encoder.getInputImage(slot)), width, height, copier)
                        copyNs += SystemClock.elapsedRealtimeNanos() - before
                        accepted.add(pts)
                        encoder.queueInputBuffer(slot, 0, width * height * 3 / 2, pts, 0)
                    }
                }
                if (decoded.flags and EOS != 0) break
            } finally {
                decoder.releaseOutputBuffer(index, false)
            }
        }
        check(accepted.isNotEmpty()) { "No pictures in video edge [$startUs, $endUs)" }
        encoder.queueInputBuffer(acquire(), 0, 0, endUs, EOS)
        val flush = SystemClock.elapsedRealtime()
        while (!finished) drain(5_000L)
        check(frames.size == accepted.size) { "Lost video edge picture" }
        val end = SystemClock.elapsedRealtime()
        android.util.Log.d("QuickCutBench", "edge=$startUs..$endUs hevc=$hevc size=${width}x$height " +
            "queued=$queued frames=${frames.size} copyUs=${copyNs / 1000} waitUs=${waitNs / 1000} " +
            "flushMs=${end - flush} pumpMs=${end - started}")
        return frames
    }

    private fun ByteBuffer.annexB(): ByteArray {
        val bytes = ByteArray(remaining())
        duplicate().get(bytes)
        check(bytes.size >= 5 && bytes[0].toInt() == 0 && bytes[1].toInt() == 0 &&
            (bytes[2].toInt() == 1 || (bytes[2].toInt() == 0 && bytes[3].toInt() == 1))) { "Expected Annex B" }
        return bytes
    }

    /** NAL header offset and nal_unit_type. Both three- and four-byte start codes end in 00 00 01. */
    private fun ByteArray.hevcHeaders(): Sequence<Pair<Int, Int>> = sequence {
        for (i in 3 until size - 1) {
            if (this@hevcHeaders[i - 3].toInt() == 0 && this@hevcHeaders[i - 2].toInt() == 0 &&
                this@hevcHeaders[i - 1].toInt() == 1
            ) yield(i to ((this@hevcHeaders[i].toInt() ushr 1) and 63))
        }
    }

    private fun requireHevcMain(data: ByteArray) {
        val parameters = data.hevcHeaders().filter { it.second in 32..34 }.toList()
        check(parameters.map { it.second } == listOf(32, 33, 34)) { "Expected one HEVC VPS/SPS/PPS" }
        // SPS: two header bytes, one byte of VPS/sublayer fields, then general_profile_idc.
        val profile = data[parameters[1].first + 3].toInt() and 31
        if (profile != 1) throw UnsupportedOperationException("Only 8-bit HEVC Main is supported (profile $profile)")
    }

    private fun copy420(source: Image, target: Image, width: Int, height: Int, copier: PlaneCopier) {
        require(source.format == ImageFormat.YUV_420_888 && target.format == ImageFormat.YUV_420_888)
        val crop = source.cropRect
        require(crop.width() == width && crop.height() == height && crop.left % 2 == 0 && crop.top % 2 == 0)
        val input = source.planes
        val output = target.planes
        for (plane in 0..2) {
            val div = if (plane == 0) 1 else 2
            val src = input[plane]
            val dst = output[plane]
            val offset = crop.top / div * src.rowStride + crop.left / div * src.pixelStride
            copier.copy(src.buffer, dst.buffer, width / div, height / div, offset,
                src.rowStride, dst.rowStride, src.pixelStride, dst.pixelStride)
        }
    }

    internal class PlaneCopier {
        private var input = ByteArray(0)
        private var output = ByteArray(0)

        fun copy(
            source: ByteBuffer, target: ByteBuffer, cols: Int, rows: Int, offset: Int,
            srcRow: Int, dstRow: Int, srcStep: Int, dstStep: Int,
        ) {
            val from = source.duplicate()
            val to = target.duplicate()
            val srcStart = from.position() + offset
            val dstStart = to.position()
            val read = (cols - 1) * srcStep + 1
            val write = (cols - 1) * dstStep + 1
            require(srcStart + (rows - 1L) * srcRow + read <= from.limit())
            require(dstStart + (rows - 1L) * dstRow + write <= to.limit())
            if (srcStep == 1 && dstStep == 1) {
                if (srcRow == cols && dstRow == cols) {
                    from.limit(srcStart + cols * rows).position(srcStart)
                    to.put(from)
                    return
                }
                for (row in 0 until rows) {
                    val a = srcStart + row * srcRow
                    from.limit(a + cols).position(a)
                    to.position(dstStart + row * dstRow)
                    to.put(from)
                }
                return
            }
            // Bulk transfers across the direct buffer boundary. U and V can
            // overlap in either order, so preserve intervening destination bytes.
            if (input.size < read) input = ByteArray(read)
            if (output.size < write) output = ByteArray(write)
            val src = input
            val dst = output
            for (row in 0 until rows) {
                val b = dstStart + row * dstRow
                from.position(srcStart + row * srcRow)
                from.get(src, 0, read)
                if (dstStep > 1) {
                    to.position(b)
                    to.get(dst, 0, write)
                }
                for (col in 0 until cols) dst[col * dstStep] = src[col * srcStep]
                to.position(b)
                to.put(dst, 0, write)
            }
        }
    }
}
