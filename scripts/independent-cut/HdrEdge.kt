package com.hebi.quickcut.media

import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import java.nio.ByteBuffer

/** One closed 30 fps GOP. The splice writer checks SPS colour and static SEI before use. */
internal object HdrEdge {
    private const val P010 = CodecCapabilities.COLOR_FormatYUVP010
    private const val EOS = MediaCodec.BUFFER_FLAG_END_OF_STREAM
    private const val MIME = MediaFormat.MIMETYPE_VIDEO_HEVC

    private fun expect(ok: Boolean, reason: String) {
        if (!ok) throw UnsupportedOperationException(reason)
    }

    internal fun frameNumber(pts: Long): Long {
        expect(pts in 0..(Long.MAX_VALUE / 30 - 1_000_000), "Invalid HDR timestamp")
        val frame = (pts * 30 + 500_000) / 1_000_000
        expect(kotlin.math.abs(pts * 30 - frame * 1_000_000) <= 29, "Expected 30 fps HDR")
        return frame
    }

    private fun ByteBuffer.bytes() = ByteArray(remaining()).also { duplicate().get(it) }

    private class Color(input: MediaFormat) {
        val transfer = input.getInteger(MediaFormat.KEY_COLOR_TRANSFER, -1)
        val range = input.getInteger(MediaFormat.KEY_COLOR_RANGE, -1)
        private var metadata: ByteArray? = null
        val profile = if (transfer == MediaFormat.COLOR_TRANSFER_ST2084)
            CodecProfileLevel.HEVCProfileMain10HDR10 else CodecProfileLevel.HEVCProfileMain10

        init {
            expect(transfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
                transfer == MediaFormat.COLOR_TRANSFER_HLG, "Expected PQ or HLG")
            expect(range == MediaFormat.COLOR_RANGE_LIMITED || range == MediaFormat.COLOR_RANGE_FULL,
                "Missing HDR range")
            validate(input, allowDiscovery = true)
        }

        fun validate(format: MediaFormat, allowDiscovery: Boolean = false) {
            val reported = format.getInteger(MediaFormat.KEY_PROFILE, 0)
            expect(reported == 0 || reported == profile || reported == CodecProfileLevel.HEVCProfileMain10,
                "Unexpected HDR profile")
            expect(format.getInteger(MediaFormat.KEY_COLOR_STANDARD, -1) == MediaFormat.COLOR_STANDARD_BT2020 &&
                format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, -1) == transfer &&
                format.getInteger(MediaFormat.KEY_COLOR_RANGE, -1) == range &&
                !format.containsKey(MediaFormat.KEY_HDR10_PLUS_INFO) &&
                !format.containsKey("hdr-st2094-50-info"), "HDR colour changed or dynamic HDR")
            // Static SEI may only be exposed in the bitstream. Reject conflicting descriptors.
            format.getByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO)?.let {
                val bytes = it.bytes()
                expect(bytes.size == 25 && bytes[0].toInt() == 0, "Unknown HDR static descriptor")
                if (allowDiscovery && metadata == null) metadata = bytes
                expect(bytes.contentEquals(metadata), "Changed HDR static metadata")
            }
        }

        fun prepareEncoder(output: MediaFormat) {
            // The decoder may discover the static descriptor from in-band SEI only.
            expect(transfer == MediaFormat.COLOR_TRANSFER_HLG || metadata != null,
                "Missing PQ static metadata")
            metadata?.let { output.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, ByteBuffer.wrap(it.copyOf())) }
        }
    }

    fun encode(path: String, startUs: Long, endUs: Long): List<AvcBoundary.Frame> {
        expect(Build.VERSION.SDK_INT >= 33, "HDR boundary requires Android 13")
        val start = frameNumber(startUs)
        val end = frameNumber(endUs)
        expect(end - start in 1L..150L, "HDR edge exceeds one short GOP")
        val source = MediaExtractor()
        try {
            source.setDataSource(path)
            val track = (0 until source.trackCount).first {
                source.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MIME
            }
            source.selectTrack(track)
            source.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            expect(source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0 &&
                frameNumber(source.sampleTime) in (end - 150)..start, "Missing nearby HDR sync frame")
            val input = source.getTrackFormat(track)
            val width = input.getInteger(MediaFormat.KEY_WIDTH)
            val height = input.getInteger(MediaFormat.KEY_HEIGHT)
            expect(width in 2..1920 && height in 2..1080 && (width or height) and 1 == 0 &&
                input.getInteger(MediaFormat.KEY_FRAME_RATE, 30) == 30, "Unsupported HDR dimensions or rate")
            val color = Color(input)
            validateConfig(checkNotNull(input.getByteBuffer("csd-0")).bytes())
            input.setInteger(MediaFormat.KEY_COLOR_FORMAT, P010)
            val output = MediaFormat.createVideoFormat(MIME, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, P010)
                setInteger(MediaFormat.KEY_PROFILE, color.profile)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, color.transfer)
                setInteger(MediaFormat.KEY_COLOR_RANGE, color.range)
                setInteger(MediaFormat.KEY_BIT_RATE, AvcBoundary.edgeRate(width, height, true,
                    input.getInteger(MediaFormat.KEY_BIT_RATE, 0)))
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 6)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            fun codec(encode: Boolean, format: MediaFormat): MediaCodec {
                val candidate = codecs.codecInfos.firstOrNull { info ->
                    info.isEncoder == encode && MIME in info.supportedTypes &&
                        info.getCapabilitiesForType(MIME).let { caps ->
                            P010 in caps.colorFormats && caps.isFormatSupported(format)
                        }
                } ?: throw UnsupportedOperationException("No compatible P010 codec (encoder=$encode)")
                return MediaCodec.createByCodecName(candidate.name)
            }
            val decoder = codec(false, input)
            try {
                val encoder = codec(true, output)
                try {
                    decoder.configure(input, null, null, 0)
                    decoder.start()
                    return pump(source, decoder, encoder, color, output, width, height, start, end)
                } finally {
                    encoder.release()
                }
            } finally {
                decoder.release()
            }
        } catch (error: UnsupportedOperationException) {
            throw error
        } catch (error: Exception) {
            throw UnsupportedOperationException("HDR boundary codec unavailable", error)
        } finally {
            source.release()
        }
    }

    private fun pump(
        source: MediaExtractor, decoder: MediaCodec, encoder: MediaCodec, color: Color,
        output: MediaFormat, width: Int, height: Int, start: Long, end: Long,
    ): List<AvcBoundary.Frame> {
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        fun guard() = expect(SystemClock.elapsedRealtime() < deadline, "HDR edge timeout")
        val frames = mutableListOf<AvcBoundary.Frame>()
        val submitted = mutableListOf<Long>()
        val encoded = MediaCodec.BufferInfo()
        var config: ByteArray? = null
        var finished = false
        fun drain(timeoutUs: Long) {
            guard()
            val slot = encoder.dequeueOutputBuffer(encoded, timeoutUs)
            if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                expect(config == null, "HDR encoder format changed mid-edge")
                val format = encoder.outputFormat
                color.validate(format)
                expect(format.getInteger(MediaFormat.KEY_WIDTH) == width &&
                    format.getInteger(MediaFormat.KEY_HEIGHT) == height, "HDR encoder resized output")
                config = checkNotNull(format.getByteBuffer("csd-0")).bytes()
            }
            if (slot < 0) return
            try {
                if (encoded.size > 0 && encoded.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val key = encoded.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    expect(key == frames.isEmpty() && encoded.flags and MediaCodec.BUFFER_FLAG_PARTIAL_FRAME == 0,
                        "Expected a single closed HDR GOP")
                    expect(submitted.getOrNull(frames.size) == encoded.presentationTimeUs,
                        "HDR encoder shifted or reordered frames")
                    val packet = checkNotNull(encoder.getOutputBuffer(slot)).bytes()
                    val data = if (key) {
                        val sets = checkNotNull(config)
                        validateAccessUnit(sets, packet)
                        sets + packet
                    } else {
                        val headers = headers(packet)
                        expect(headers.any { it.second in 0..9 } &&
                            headers.none { it.second in 10..34 }, "Unexpected HDR picture or parameter sets")
                        packet
                    }
                    frames.add(AvcBoundary.Frame(encoded.presentationTimeUs, data))
                }
                finished = encoded.flags and EOS != 0
            } finally {
                encoder.releaseOutputBuffer(slot, false)
            }
        }
        fun acquire(): Int {
            while (true) {
                drain(0)
                expect(!finished, "Premature encoder EOS")
                val slot = encoder.dequeueInputBuffer(1_000L)
                if (slot >= 0) return slot
            }
        }

        val decoded = MediaCodec.BufferInfo()
        var inputEnded = false
        var packets = 0
        while (true) {
            guard()
            if (!inputEnded) {
                val slot = decoder.dequeueInputBuffer(0)
                if (slot >= 0) {
                    val time = source.sampleTime
                    // Feed all references in decode order, including those after the requested display end.
                    if (time < 0 || packets > 0 && source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                        decoder.queueInputBuffer(slot, 0, 0, 0L, EOS)
                        inputEnded = true
                    } else {
                        expect(++packets <= 150 && source.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0,
                            "Unsupported HDR GOP or encrypted track")
                        val size = source.readSampleData(checkNotNull(decoder.getInputBuffer(slot)), 0)
                        expect(size > 0, "Missing HDR packet")
                        decoder.queueInputBuffer(slot, 0, size, time, 0)
                        source.advance()
                    }
                }
            }
            val slot = decoder.dequeueOutputBuffer(decoded, 1_000L)
            if (slot < 0) continue
            try {
                if (decoded.size > 0) {
                    val pts = decoded.presentationTimeUs
                    val number = frameNumber(pts)
                    if (number >= end) break
                    val format = decoder.getOutputFormat(slot)
                    color.validate(format, allowDiscovery = submitted.isEmpty())
                    if (number >= start) {
                        expect(number == start + submitted.size, "Missing or duplicate HDR picture")
                        expect(format.getInteger(MediaFormat.KEY_COLOR_FORMAT, -1) == P010,
                            "Decoder declined P010")
                        if (submitted.isEmpty()) {
                            color.prepareEncoder(output)
                            encoder.configure(output, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                            encoder.start()
                            expect(encoder.inputFormat.getInteger(MediaFormat.KEY_COLOR_FORMAT, -1) == P010,
                                "Encoder declined P010")
                        }
                        val dest = acquire()
                        copyP010(checkNotNull(decoder.getOutputImage(slot)),
                            checkNotNull(encoder.getInputImage(dest)), width, height)
                        submitted.add(pts)
                        encoder.queueInputBuffer(dest, 0, width * height * 3, pts, 0)
                    }
                }
                if (decoded.flags and EOS != 0) break
            } finally {
                decoder.releaseOutputBuffer(slot, false)
            }
        }
        expect(submitted.size.toLong() == end - start, "Incomplete HDR decode")
        encoder.queueInputBuffer(acquire(), 0, 0, end * 1_000_000 / 30, EOS)
        while (!finished) drain(5_000L)
        expect(frames.size == submitted.size, "Incomplete HDR encode")
        return frames
    }

    private fun headers(data: ByteArray): List<Pair<Int, Int>> {
        val result = mutableListOf<Pair<Int, Int>>()
        for (i in 3 until data.size - 1) {
            if (data[i - 3].toInt() == 0 && data[i - 2].toInt() == 0 && data[i - 1].toInt() == 1) {
                if (result.isEmpty()) expect(i == 3 || i == 4 && data[0].toInt() == 0, "Expected Annex B")
                result.add(i to ((data[i].toInt() ushr 1) and 63))
            }
        }
        expect(result.isNotEmpty(), "Missing HEVC NAL")
        return result
    }

    private fun validateConfig(data: ByteArray) {
        val headers = headers(data)
        val sets = headers.filter { it.second in 32..34 }
        expect(sets.map { it.second } == listOf(32, 33, 34) && headers.none { it.second < 32 },
            "Expected one VPS/SPS/PPS")
        val profile = sets[1].first + 3
        expect(profile < sets[2].first - 3 && data[profile].toInt() and 31 == 2, "Expected Main10")
    }

    internal fun validateAccessUnit(config: ByteArray, packet: ByteArray) {
        validateConfig(config)
        val headers = headers(packet)
        val slices = headers.filter { it.second < 32 }
        expect(slices.isNotEmpty() && slices.all { it.second in 19..20 } &&
            headers.none { it.second in 32..34 }, "Expected HEVC IDR without conflicting sets")
    }

    private fun copyP010(source: Image, target: Image, width: Int, height: Int) {
        val crop = source.cropRect
        expect(source.format == ImageFormat.YCBCR_P010 && target.format == ImageFormat.YCBCR_P010 &&
            source.planes.size == 3 && target.planes.size == 3, "Expected P010 images")
        expect(crop.width() == width && crop.height() == height && crop.left % 2 == 0 && crop.top % 2 == 0 &&
            target.cropRect.left == 0 && target.cropRect.top == 0 && target.cropRect.width() == width &&
            target.cropRect.height() == height, "Unsupported HDR crop")
        // P010 is interleaved, but MediaCodec limits the Cb view at the last Cb word.
        // Copy the final Cr of each row through the Cr view, including the final row.
        for (i in 0..2) {
            val src = source.planes[i]
            val dst = target.planes[i]
            val sub = if (i == 0) 1 else 2
            expect(src.pixelStride == sub * 2 && dst.pixelStride == sub * 2 &&
                src.rowStride >= crop.right * 2 && dst.rowStride >= width * 2, "Unexpected P010 stride")
            val column = if (i == 2) width * 2 - 4 else 0
            val length = when (i) {
                0 -> width * 2
                1 -> width * 2 - 2
                else -> 2
            }
            copyRows(src.buffer, dst.buffer, crop.top / sub * src.rowStride + crop.left * 2 + column,
                src.rowStride, dst.rowStride, length, height / sub, column)
        }
    }

    internal fun copyRows(
        input: ByteBuffer, output: ByteBuffer, offset: Int, srcStride: Int, dstStride: Int,
        rowBytes: Int, rows: Int, destOffset: Int = 0,
    ) {
        expect(rowBytes > 0 && rows > 0 && offset >= 0 && srcStride >= rowBytes && dstStride >= rowBytes &&
            offset + (rows - 1L) * srcStride + rowBytes <= input.remaining() &&
            destOffset >= 0 && destOffset <= dstStride - rowBytes &&
            destOffset + (rows - 1L) * dstStride + rowBytes <= output.remaining(), "Truncated P010 plane")
        val src = input.duplicate()
        val dst = output.duplicate()
        for (row in 0 until rows) {
            val from = input.position() + offset + row * srcStride
            src.limit(from + rowBytes).position(from)
            dst.position(output.position() + destOffset + row * dstStride)
            dst.put(src)
        }
    }
}
