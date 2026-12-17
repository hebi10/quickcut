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

/** Bounded experiment for the ten-second, 44.1 kHz mono AAC-LC comparison fixtures. */
internal object AacTimeline {
    data class Sample(val ptsUs: Long, val data: ByteArray)
    data class Track(val format: MediaFormat, val samples: List<Sample>)

    private const val RATE = 44_100
    private const val FRAME = 1024
    private const val LENGTH = RATE * 10
    private const val MIME = MediaFormat.MIMETYPE_AUDIO_AAC

    private fun sampleAt(us: Long) = ((us * RATE + 500_000L) / 1_000_000L).toInt()
    private fun timestamp(packet: Int) = packet * FRAME * 1_000_000L / RATE

    fun prepare(path: String, ranges: List<LongRange>): Track {
        require(ranges.isNotEmpty() && ranges.size <= 16)
        val input = MediaExtractor()
        val pcm = try {
            input.setDataSource(path)
            val track = (0 until input.trackCount).single {
                input.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MIME
            }
            input.selectTrack(track)
            val format = input.getTrackFormat(track)
            check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == RATE)
            check(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
            val packets = mutableListOf<ByteArray>()
            val buffer = ByteBuffer.allocateDirect(8192)
            while (input.sampleTrackIndex == track) {
                check(packets.size < 440)
                buffer.clear()
                val size = input.readSampleData(buffer, 0)
                check(size in 1..buffer.capacity())
                buffer.position(0)
                packets.add(ByteArray(size).also { buffer.get(it) })
                if (!input.advance()) break
            }
            decode(format, packets)
        } finally {
            input.release()
        }

        // The fixture has exactly LENGTH source samples. Some extractors expose the
        // extra leading AAC access unit, others already apply the source edit list.
        val extra = pcm.size / 2 - LENGTH
        check(extra in 0 until 2 * FRAME) { "Unexpected fixture PCM length: ${pcm.size / 2}" }
        val leading = extra / FRAME * FRAME
        val selected = ByteArrayOutputStream()
        for (range in ranges) {
            require(!range.isEmpty() && range.first >= 0 && range.last < 10_000_000L)
            val start = sampleAt(range.first)
            val end = sampleAt(range.last + 1)
            check(start < end && selected.size() / 2 + end - start <= LENGTH)
            selected.write(pcm, (leading + start) * 2, (end - start) * 2)
        }
        val count = (selected.size() / 2 + FRAME - 1) / FRAME
        val discard = (delaySamples + FRAME - 1) / FRAME
        // Align priming to complete packets. Only silence may follow the requested tail.
        val padded = ByteArray((count + discard + 4) * FRAME * 2)
        selected.toByteArray().copyInto(padded, (discard * FRAME - delaySamples) * 2)
        val (format, packets) = encode(padded)
        check(packets.size >= discard + count)
        return Track(format, List(count) { Sample(timestamp(it), packets[discard + it]) })
    }

    // Calibrate once on the same device and codec settings, without assuming that
    // the provider reports its encoder delay or uses a fixed number of access units.
    private val delaySamples by lazy {
        val probe = ByteBuffer.allocate(12 * FRAME * 2).order(ByteOrder.LITTLE_ENDIAN)
        val position = 3 * FRAME
        probe.putShort(position * 2, 28_000.toShort())
        val (format, packets) = encode(probe.array())
        val samples = ByteBuffer.wrap(decode(format, packets)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val peak = (0 until samples.limit()).maxBy { abs(samples.get(it).toInt()) }
        check(abs(samples.get(peak).toInt()) > 1000 && peak - position in 0..4 * FRAME)
        peak - position
    }

    private fun encode(pcm: ByteArray): Pair<MediaFormat, List<ByteArray>> {
        val format = MediaFormat.createAudioFormat(MIME, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        }
        val packets = List(pcm.size / (2 * FRAME)) { i ->
            pcm.copyOfRange(i * FRAME * 2, (i + 1) * FRAME * 2)
        }
        val (output, data) = process(format, true, packets)
        // Pass a fresh codec description: the emitted timeline has already been trimmed.
        val clean = MediaFormat.createAudioFormat(MIME, RATE, 1).apply {
            setByteBuffer("csd-0", checkNotNull(output.getByteBuffer("csd-0")).duplicate())
        }
        return clean to data
    }

    private fun decode(format: MediaFormat, packets: List<ByteArray>): ByteArray {
        val (output, blocks) = process(format, false, packets)
        check(output.getInteger(MediaFormat.KEY_SAMPLE_RATE) == RATE)
        check(output.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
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
        input: List<ByteArray>,
    ): Pair<MediaFormat, List<ByteArray>> {
        val codec = if (encoding) MediaCodec.createEncoderByType(MIME) else MediaCodec.createDecoderByType(MIME)
        try {
            codec.configure(format, null, null, if (encoding) MediaCodec.CONFIGURE_FLAG_ENCODE else 0)
            codec.start()
            val deadline = SystemClock.elapsedRealtime() + 15_000L
            val info = MediaCodec.BufferInfo()
            val output = mutableListOf<ByteArray>()
            var next = 0
            while (true) {
                check(SystemClock.elapsedRealtime() < deadline) { "AAC codec timeout, encoding=$encoding" }
                val index = if (next <= input.size) codec.dequeueInputBuffer(0) else -1
                if (index >= 0) {
                    val data = input.getOrNull(next)
                    if (data != null) checkNotNull(codec.getInputBuffer(index)).put(data)
                    val flags = if (data == null) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    codec.queueInputBuffer(index, 0, data?.size ?: 0, timestamp(next), flags)
                    next++
                }
                val out = codec.dequeueOutputBuffer(info, if (index >= 0) 0L else 2_000L)
                if (out < 0) continue
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buffer = checkNotNull(codec.getOutputBuffer(out))
                        buffer.position(info.offset)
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
