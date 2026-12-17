package com.hebi.quickcut.media

/** H.264 7.3.2.1.1 and Annex E. Only used on SPS NALs, never on the slice payload. */
internal object AvcColor {
    // Android libavc can reset on a level change within avcC and then
    // skip to the first IDR for the surviving parameter set. Declare the
    // higher requirement for both sets, never lower the encoder's level.
    fun spliceHeaders(headers: List<ByteArray>): List<ByteArray> {
        if (headers.size == 1) return headers
        require(headers.size == 2)
        val source = headers.first()
        require(headers.all { it[1] == source[1] && it[2] == source[2] })
        val configs = headers.map { header ->
            require(header[3].toInt() in 10..52)
            val parser = Sps(header)
            parser.signal()
            parser.configuration
        }
        require(configs[0] == configs[1]) { "Incompatible AVC decoder buffers" }
        val level = headers.maxOf { it[3] }
        return headers.map { it.clone().apply { this[3] = level } }
    }

    // A missing video_signal_type_present_flag implies limited range. The API 35
    // encoder can replace that omission with an explicit television range tag.
    // Pixels are passed as YUV without conversion. Never mask a range conversion.
    fun matchSource(source: ByteArray, edge: ByteArray): ByteArray {
        val original = Sps(source).signal()
        val destination = Sps(edge)
        val encoded = destination.signal()
        require(original.full == encoded.full) { "AVC boundary changed the sample range" }
        if (original.present) {
            require(encoded.present && original.description == encoded.description) {
                "AVC boundary lost explicit color information"
            }
            return edge
        }
        if (!encoded.present) return edge
        return destination.withoutSignal(encoded)
    }

    private data class Signal(
        val start: Int = -1, val end: Int = -1, val full: Boolean = false, val description: Int = 0x020202,
    ) {
        val present get() = start >= 0
    }

    private class Sps(private val nal: ByteArray) {
        private val bits: String
        private var position = 0
        lateinit var configuration: List<Int>
            private set

        init {
            require(nal.size in 5..4096 && (nal[0].toInt() and 0x9f) == 7)
            val binary = StringBuilder(nal.size * 8)
            var zeros = 0
            for (i in 1 until nal.size) {
                val value = nal[i].toInt() and 255
                if (zeros == 2 && value == 3) {
                    require(i < nal.lastIndex && nal[i + 1].toInt() in 0..3)
                    zeros = 0
                    continue
                }
                require(zeros < 2 || value > 2)
                for (bit in 7 downTo 0) binary.append((value ushr bit) and 1)
                zeros = if (value == 0) zeros + 1 else 0
            }
            // Exclude rbsp_stop_one_bit and its padding from syntax reads.
            val stop = binary.lastIndexOf("1")
            require(stop > 0 && binary.length - stop <= 8)
            bits = binary.substring(0, stop)
        }

        private fun read(count: Int): Int {
            require(position + count <= bits.length) { "Truncated SPS" }
            var result = 0
            repeat(count) { result = (result shl 1) or (bits[position++] - '0') }
            return result
        }

        private fun flag() = read(1) == 1

        private fun ue(): Int {
            var leading = 0
            while (!flag()) require(++leading <= 30)
            return (1 shl leading) - 1 + read(leading)
        }

        private fun skipScalingList(size: Int) {
            var scale = 8
            repeat(size) {
                val code = ue()
                val delta = if (code % 2 == 0) -(code / 2) else code / 2 + 1
                require(delta in -128..127)
                scale = (scale + delta) and 255
                if (scale == 0) return
            }
        }

        fun signal(): Signal {
            val profile = read(8)
            read(16) // constraints and level
            require(ue() <= 31)
            when (profile) {
                66, 77, 88 -> Unit
                100 -> {
                    require(ue() == 1 && ue() == 0 && ue() == 0) { "Expected 8-bit AVC 4:2:0" }
                    flag() // qpprime_y_zero_transform_bypass_flag
                    if (flag()) repeat(8) { if (flag()) skipScalingList(if (it < 6) 16 else 64) }
                }
                else -> throw UnsupportedOperationException("AVC profile $profile")
            }
            require(ue() <= 12) // log2_max_frame_num_minus4
            when (ue()) {
                0 -> require(ue() <= 12)
                1 -> {
                    flag()
                    ue(); ue() // signed offsets, same coded length
                    val cycle = ue()
                    require(cycle <= 255)
                    repeat(cycle) { ue() }
                }
                2 -> Unit
                else -> throw IllegalArgumentException("Invalid picture order type")
            }
            val references = ue()
            flag() // gaps
            val width = ue()
            val height = ue()
            require(flag()) { "Interlaced AVC boundary" }
            flag() // direct_8x8_inference_flag
            val crop = if (flag()) List(4) { ue() } else List(4) { 0 }
            configuration = listOf(references, width, height) + crop
            if (!flag()) return Signal() // no VUI
            if (flag() && read(8) == 255) { read(16); read(16) }
            if (flag()) flag() // overscan
            val start = position
            if (!flag()) return Signal()
            read(3) // video_format
            val full = flag()
            val description = if (flag()) read(24) else 0x020202
            require(bits.length - position >= 6) // remaining VUI flags, including HRD
            return Signal(start, position, full, description)
        }

        fun withoutSignal(signal: Signal): ByteArray {
            val rewritten = bits.substring(0, signal.start) + "0" + bits.substring(signal.end) + "1"
            val padded = rewritten.padEnd((rewritten.length + 7) / 8 * 8, '0')
            val out = java.io.ByteArrayOutputStream(nal.size)
            out.write(nal.first().toInt())
            var zeros = 0
            for (i in padded.indices step 8) {
                val value = padded.substring(i, i + 8).toInt(2)
                if (zeros == 2 && value <= 3) { out.write(3); zeros = 0 }
                out.write(value)
                zeros = if (value == 0) zeros + 1 else 0
            }
            return out.toByteArray()
        }
    }
}
