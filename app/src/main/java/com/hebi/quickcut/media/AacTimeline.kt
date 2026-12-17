package com.hebi.quickcut.media

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToLong

/** AAC-LC only. Read bounded windows around the selected ranges, never the full source. */
internal object AacTimeline {
    data class Sample(val ptsUs: Long, val data: ByteArray)
    data class Track(val format: MediaFormat, val samples: List<Sample>, val copied: Boolean) {
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    }

    private const val FRAME = 1024
    private const val MIME = MediaFormat.MIMETYPE_AUDIO_AAC
    private const val MAX_PACKETS = 65_536
    private const val MAX_BYTES = 24 * 1024 * 1024

    fun prepare(inputFile: CutInput, ranges: List<LongRange>): Track {
        require(ranges.isNotEmpty() && ranges.size <= 16)
        val input = MediaExtractor()
        try {
            inputFile.open(input)
            val track = (0 until input.trackCount).single {
                input.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MIME
            }
            input.selectTrack(track)
            val format = input.getTrackFormat(track)
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            require(rate == 44_100 || rate == 48_000)
            require(channels in 1..2)
            val config = checkNotNull(format.getByteBuffer("csd-0")).duplicate()
            require(config.remaining() in 2..64)
            val asc = ((config.get().toInt() and 255) shl 8) or (config.get().toInt() and 255)
            require((asc ushr 11) == 2 && (asc ushr 7 and 15) == (if (rate == 48_000) 3 else 4))
            require((asc ushr 3 and 15) == channels && (asc and 7) == 0)
            val duration = format.getLong(MediaFormat.KEY_DURATION)
            val cuts = ranges.map { range ->
                require(!range.isEmpty() && range.first >= 0 && range.last < duration)
                val left = sampleAt(range.first, rate)
                val right = sampleAt(range.last + 1, rate)
                require(right > left)
                left until right
            }
            val length = cuts.sumOf { it.last + 1 - it.first }
            require(length in 1L..MAX_PACKETS.toLong() * FRAME)
            // Some extractors expose priming as negative packet time. Others report
            // zero and a decoder delay. Never subtract both, or trim at every seek.
            val delay = if (input.sampleTime < 0) 0 else format.getInteger(MediaFormat.KEY_ENCODER_DELAY, 0)
            require(delay in 0..4 * FRAME)
            val clean = description(format, rate, channels)
            val single = cuts.singleOrNull()
            if (single != null && (single.first + delay) % FRAME == 0L && length % FRAME == 0L) {
                val packets = ArrayList<Sample>()
                var bytes = 0
                readWindow(input, rate, delay, single.first, single.last + 1, 0) { pos, data ->
                    check(pos == single.first + packets.size.toLong() * FRAME)
                    bytes += data.size
                    require(bytes <= MAX_BYTES)
                    packets.add(Sample(timestamp(packets.size, rate), data))
                }
                check(packets.size.toLong() * FRAME == length)
                return Track(clean, packets, true)
            }

            val priming = delaySamples(rate, channels)
            val discard = (priming + FRAME - 1) / FRAME
            val count = ((length + FRAME - 1) / FRAME).toInt()
            val pcm = sequence {
                val stride = 2 * channels
                val block = ByteArray(FRAME * stride)
                var used = (discard * FRAME - priming) * stride
                for (cut in cuts) {
                    var start = cut.first
                    while (start <= cut.last) {
                        val end = minOf(cut.last + 1, start + rate * 8L)
                        val packets = mutableListOf<ByteArray>()
                        val first = readWindow(input, rate, delay, start, end, 2) { _, data -> packets.add(data) }
                        val data = decode(clean, packets, rate, channels)
                        check(data.size == packets.size * FRAME * stride)
                        var from = (start - first).toInt() * stride
                        val to = (end - first).toInt() * stride
                        while (from < to) {
                            val n = minOf(to - from, block.size - used)
                            data.copyInto(block, used, from, from + n)
                            from += n
                            used += n
                            if (used == block.size) {
                                yield(block.copyOf())
                                used = 0
                            }
                        }
                        start = end
                    }
                }
                block.fill(0, used)
                if (used > 0) yield(block.copyOf())
                repeat(4 + discard) { yield(ByteArray(block.size)) }
            }
            val (output, packets) = encode(pcm, rate, channels)
            check(packets.size >= discard + count)
            return Track(output, List(count) { Sample(timestamp(it, rate), packets[discard + it]) }, false)
        } finally {
            input.release()
        }
    }

    private fun sampleAt(us: Long, rate: Int): Long {
        require(us in -1_000_000L..86_400_000_000L)
        return (us * rate / 1_000_000.0).roundToLong()
    }

    private fun timestamp(packet: Int, rate: Int) = packet * 1_000_000L * FRAME / rate

    private fun readWindow(
        input: MediaExtractor, rate: Int, delay: Int, left: Long, right: Long, preroll: Int,
        accept: (Long, ByteArray) -> Unit,
    ): Long {
        val seek = (left + delay - (preroll + 1) * FRAME).coerceAtLeast(0)
        input.seekTo(seek * 1_000_000L / rate, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val buffer = ByteBuffer.allocateDirect(8192)
        var first: Long? = null
        var next = sampleAt(input.sampleTime, rate) - delay
        check(next <= left && next >= left - 8 * FRAME)
        while (next < right) {
            check(input.sampleTrackIndex >= 0)
            val pos = sampleAt(input.sampleTime, rate) - delay
            check(pos == next) { "Non-contiguous AAC access unit at $pos (expected $next)" }
            if (next + FRAME > left - preroll * FRAME) {
                if (first == null) first = next
                check(input.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) == 0)
                buffer.clear()
                val size = input.readSampleData(buffer, 0)
                check(size in 1..buffer.capacity())
                buffer.position(0)
                accept(next, ByteArray(size).also { buffer.get(it) })
            }
            next += FRAME
            if (next < right) check(input.advance())
        }
        return checkNotNull(first)
    }

    private fun description(format: MediaFormat, rate: Int, channels: Int) =
        MediaFormat.createAudioFormat(MIME, rate, channels).apply {
            setByteBuffer("csd-0", checkNotNull(format.getByteBuffer("csd-0")).duplicate())
        }

    // Calibrate once on the same device and codec settings, without assuming that
    // the provider reports its encoder delay or uses a fixed number of access units.
    private val delays = mutableMapOf<Pair<Int, Int>, Int>()

    @Synchronized
    private fun delaySamples(rate: Int, channels: Int): Int = delays.getOrPut(rate to channels) {
        val probe = ByteBuffer.allocate(12 * FRAME * 2 * channels).order(ByteOrder.LITTLE_ENDIAN)
        val position = 3 * FRAME
        for (channel in 0 until channels) probe.putShort((position * channels + channel) * 2, 28_000.toShort())
        val (format, packets) = encode(sequence {
            repeat(12) { i ->
                val bytes = FRAME * 2 * channels
                yield(probe.array().copyOfRange(i * bytes, (i + 1) * bytes))
            }
        }, rate, channels)
        val samples = ByteBuffer.wrap(decode(format, packets, rate, channels)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val peak = (0 until samples.limit()).maxBy { abs(samples.get(it).toInt()) }
        check(abs(samples.get(peak).toInt()) > 1000 && peak / channels - position in 0..4 * FRAME)
        peak / channels - position
    }

    private fun encode(pcm: Sequence<ByteArray>, rate: Int, channels: Int): Pair<MediaFormat, List<ByteArray>> {
        val format = MediaFormat.createAudioFormat(MIME, rate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, if (channels == 1) 96_000 else 160_000)
        }
        val (output, data) = process(format, true, pcm.iterator(), rate)
        return description(output, rate, channels) to data
    }

    private fun decode(format: MediaFormat, packets: List<ByteArray>, rate: Int, channels: Int): ByteArray {
        val (output, blocks) = process(format, false, packets.iterator(), rate)
        check(output.getInteger(MediaFormat.KEY_SAMPLE_RATE) == rate)
        check(output.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == channels)
        check(!output.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
            output.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
        val result = ByteArrayOutputStream()
        blocks.forEach { result.write(it) }
        check(result.size() % 2 == 0)
        return result.toByteArray()
    }

    private fun process(
        format: MediaFormat,
        encoding: Boolean,
        input: Iterator<ByteArray>,
        rate: Int,
    ): Pair<MediaFormat, List<ByteArray>> {
        val codec = if (encoding) MediaCodec.createEncoderByType(MIME) else MediaCodec.createDecoderByType(MIME)
        try {
            codec.configure(format, null, null, if (encoding) MediaCodec.CONFIGURE_FLAG_ENCODE else 0)
            codec.start()
            var deadline = SystemClock.elapsedRealtime() + 15_000L
            val info = MediaCodec.BufferInfo()
            val output = mutableListOf<ByteArray>()
            var next = 0
            var ended = false
            var size = 0
            while (true) {
                check(SystemClock.elapsedRealtime() < deadline) { "AAC codec timeout, encoding=$encoding" }
                val index = if (!ended) codec.dequeueInputBuffer(0) else -1
                if (index >= 0) {
                    val data = if (input.hasNext()) input.next() else null
                    ended = data == null
                    if (data != null) checkNotNull(codec.getInputBuffer(index)).put(data)
                    val flags = if (data == null) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    codec.queueInputBuffer(index, 0, data?.size ?: 0, timestamp(next, rate), flags)
                    next++
                }
                val out = codec.dequeueOutputBuffer(info, if (index >= 0) 0L else 2_000L)
                if (out < 0) continue
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buffer = checkNotNull(codec.getOutputBuffer(out))
                        buffer.position(info.offset)
                        check(info.size <= MAX_BYTES - size)
                        size += info.size
                        deadline = SystemClock.elapsedRealtime() + 15_000L
                        output.add(ByteArray(info.size).also { buffer.get(it) })
                    }
                } finally {
                    codec.releaseOutputBuffer(out, false)
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            return codec.outputFormat to output
        } finally {
            codec.release()
        }
    }
}
