package com.hebi.quickcut.media

import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.nio.ByteBuffer

/** Experiment only. Closed GOPs, 8-bit SDR AVC, 30 fps, and a single short edge at a time. */
internal object AvcBoundary {
    data class Frame(val ptsUs: Long, val data: ByteArray)

    private const val YUV = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
    private const val EOS = MediaCodec.BUFFER_FLAG_END_OF_STREAM
    private const val AVC = MediaFormat.MIMETYPE_VIDEO_AVC

    /** Returns presentation-ordered Annex B access units, starting with parameter sets and an IDR. */
    fun encode(path: String, startUs: Long, endUs: Long): List<Frame> {
        require(startUs >= 0 && endUs > startUs && endUs - startUs <= 5_000_000L)
        val source = MediaExtractor()
        try {
            source.setDataSource(path)
            val track = (0 until source.trackCount).first { source.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == AVC }
            source.selectTrack(track)
            source.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val input = source.getTrackFormat(track)
            val width = input.getInteger(MediaFormat.KEY_WIDTH)
            val height = input.getInteger(MediaFormat.KEY_HEIGHT)
            require(width in 2..1920 && height in 2..1080 && width % 2 == 0 && height % 2 == 0)
            require(input.getInteger(MediaFormat.KEY_FRAME_RATE, 30) == 30)
            val transfer = input.getInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            require(transfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO || transfer == 0)
            input.setInteger(MediaFormat.KEY_COLOR_FORMAT, YUV)
            val output = MediaFormat.createVideoFormat(AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, YUV)
                setInteger(MediaFormat.KEY_BIT_RATE, (width * height * 24).coerceIn(8_000_000, 36_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                // The splice writer rewrites slice IDs and requires CAVLC, never CABAC.
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 6)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                for (key in listOf(MediaFormat.KEY_COLOR_RANGE, MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_TRANSFER)) {
                    if (input.containsKey(key)) setInteger(key, input.getInteger(key))
                }
            }
            val decoder = MediaCodec.createDecoderByType(AVC)
            try {
                decoder.configure(input, null, null, 0)
                decoder.start()
                val encoder = MediaCodec.createEncoderByType(AVC)
                try {
                    encoder.configure(output, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    encoder.start()
                    return pump(source, decoder, encoder, startUs, endUs, width, height)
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

    private fun pump(
        source: MediaExtractor, decoder: MediaCodec, encoder: MediaCodec,
        startUs: Long, endUs: Long, width: Int, height: Int,
    ): List<Frame> {
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        fun guard() = check(SystemClock.elapsedRealtime() < deadline) { "AVC boundary timeout at $startUs" }
        val frames = mutableListOf<Frame>()
        val accepted = mutableListOf<Long>()
        val encoded = MediaCodec.BufferInfo()
        var config: ByteArray? = null
        var finished = false
        fun drain(timeoutUs: Long) {
            guard()
            val index = encoder.dequeueOutputBuffer(encoded, timeoutUs)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = encoder.outputFormat
                config = checkNotNull(format.getByteBuffer("csd-0")).annexB() +
                    checkNotNull(format.getByteBuffer("csd-1")).annexB()
            }
            if (index < 0) return
            try {
                if (encoded.size > 0 && encoded.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val packet = checkNotNull(encoder.getOutputBuffer(index)).annexB()
                    val data = if (frames.isEmpty()) {
                        check(encoded.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) { "Edge lacks sync sample" }
                        checkNotNull(config) + packet
                    } else packet
                    check(encoded.presentationTimeUs == accepted[frames.size]) { "Encoder reordered or shifted frames" }
                    frames.add(Frame(encoded.presentationTimeUs, data))
                }
                finished = encoded.flags and EOS != 0
            } finally {
                encoder.releaseOutputBuffer(index, false)
            }
        }
        fun acquire(): Int {
            while (true) {
                drain(0)
                val index = encoder.dequeueInputBuffer(1_000L)
                if (index >= 0) return index
            }
        }

        val decoded = MediaCodec.BufferInfo()
        var inputEnded = false
        while (true) {
            guard()
            if (!inputEnded) {
                val slot = decoder.dequeueInputBuffer(0)
                if (slot >= 0) {
                    val time = source.sampleTime
                    // In decode order a future reference can precede wanted B pictures.
                    if (time < 0 || (time >= endUs && source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)) {
                        decoder.queueInputBuffer(slot, 0, 0, 0L, EOS)
                        inputEnded = true
                    } else {
                        val size = source.readSampleData(checkNotNull(decoder.getInputBuffer(slot)), 0)
                        check(size > 0)
                        decoder.queueInputBuffer(slot, 0, size, time, 0)
                        source.advance()
                    }
                }
            }
            val index = decoder.dequeueOutputBuffer(decoded, 1_000L)
            if (index < 0) continue
            try {
                val pts = decoded.presentationTimeUs
                if (decoded.size > 0) {
                    if (pts >= endUs) break
                    if (pts >= startUs) {
                        check(accepted.isEmpty() || pts > accepted.last())
                        val slot = acquire()
                        copy420(checkNotNull(decoder.getOutputImage(index)), checkNotNull(encoder.getInputImage(slot)), width, height)
                        accepted.add(pts)
                        encoder.queueInputBuffer(slot, 0, width * height * 3 / 2, pts, 0)
                    }
                }
                if (decoded.flags and EOS != 0) break
            } finally {
                decoder.releaseOutputBuffer(index, false)
            }
        }
        check(accepted.isNotEmpty()) { "No pictures in AVC edge [$startUs, $endUs)" }
        encoder.queueInputBuffer(acquire(), 0, 0, endUs, EOS)
        while (!finished) drain(5_000L)
        check(frames.size == accepted.size) { "Lost AVC edge picture" }
        return frames
    }

    private fun ByteBuffer.annexB(): ByteArray {
        val bytes = ByteArray(remaining())
        duplicate().get(bytes)
        check(bytes.size >= 5 && bytes[0].toInt() == 0 && bytes[1].toInt() == 0 &&
            (bytes[2].toInt() == 1 || (bytes[2].toInt() == 0 && bytes[3].toInt() == 1))) { "Expected Annex B" }
        return bytes
    }

    private fun copy420(source: Image, target: Image, width: Int, height: Int) {
        require(source.format == ImageFormat.YUV_420_888 && target.format == ImageFormat.YUV_420_888)
        val crop = source.cropRect
        require(crop.width() == width && crop.height() == height && crop.left % 2 == 0 && crop.top % 2 == 0)
        val input = source.planes
        val output = target.planes
        for (plane in 0..2) {
            val div = if (plane == 0) 1 else 2
            val cols = width / div
            val src = input[plane]
            val dst = output[plane]
            val from = src.buffer.duplicate()
            val to = dst.buffer.duplicate()
            val srcStart = from.position() + crop.top / div * src.rowStride + crop.left / div * src.pixelStride
            val dstStart = to.position()
            for (row in 0 until height / div) {
                val a = srcStart + row * src.rowStride
                val b = dstStart + row * dst.rowStride
                if (src.pixelStride == 1 && dst.pixelStride == 1) {
                    from.limit(a + cols).position(a)
                    to.position(b)
                    to.put(from)
                } else {
                    for (col in 0 until cols) to.put(b + col * dst.pixelStride, from.get(a + col * src.pixelStride))
                }
            }
        }
    }
}
