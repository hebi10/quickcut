package com.hebi.quickcut.media

import java.io.ByteArrayOutputStream

/** Single-layer Main10. Never relabel an encoder's output as HDR. */
internal class HdrSignal private constructor(
    private val source: Video,
    private val staticSei: Map<Int, List<Byte>>,
) {
    private data class Video(val width: Int, val height: Int, val transfer: Int)

    val transfer: Int get() = source.transfer

    fun checkSource(nals: List<ByteArray>) {
        for (nal in nals) if (type(nal) == 33) {
            require(video(nal) == source) { "HDR stream changed within the source" }
        }
        val present = checkMetadata(nals)
        if (nals.any { type(it) in 19..20 }) {
            require(present == staticSei.keys) { "Missing repeated HDR metadata at source IDR" }
        }
    }

    private fun checkMetadata(nals: List<ByteArray>): Set<Int> {
        val present = metadata(nals)
        for ((kind, payload) in present) {
            require(staticSei[kind] == payload) { "Unexpected or changed HDR SEI $kind" }
        }
        return present.keys
    }

    /** Validate the edge before replacing static metadata on its random access frame. */
    fun restore(edge: List<ByteArray>): List<ByteArray> {
        val first = edge.indexOfFirst { type(it) < 32 }
        require(first >= 0 && edge.all { type(it) >= 32 || type(it) in 19..20 }) { "HDR edge must start with IDR" }
        for (kind in 32..34) {
            val index = edge.indexOfFirst { type(it) == kind }
            require(index in 0 until first && edge.indexOfLast { type(it) == kind } == index)
            if (kind == 33) require(video(edge[index]) == source) {
                "HDR edge dimensions or transfer changed"
            }
        }
        checkMetadata(edge)
        // Emit only source static display and transfer payloads, never source timing,
        // hashes or encoder-specific data. A single SEI can contain several messages.
        val result = mutableListOf<ByteArray>()
        for ((index, nal) in edge.withIndex()) {
            if (index == first) for ((kind, data) in staticSei) result.add(prefix(kind, data))
            if (type(nal) !in 39..40) result.add(nal)
        }
        return result
    }

    companion object {
        fun from(sps: ByteArray, keyframe: List<ByteArray>): HdrSignal {
            val video = video(sps)
            val metadata = metadata(keyframe)
            metadata[147]?.let {
                require(it.single().toInt() == video.transfer) { "Alternative transfer conflicts with SPS" }
            }
            if (video.transfer == 16) {
                require(137 in metadata && 144 in metadata) { "Missing HDR10 mastering or light level SEI" }
            }
            return HdrSignal(video, metadata).also { it.checkSource(keyframe) }
        }

        private fun type(nal: ByteArray): Int {
            require(nal.size >= 3 && (nal[0].toInt() and 129) == 0 && nal[1].toInt() in 1..7)
            val type = nal[0].toInt() ushr 1
            require(type in 0..9 || type in 16..21 || type in 32..40) {
                "Unsupported HEVC NAL $type (including Dolby Vision)"
            }
            return type
        }

        private fun prefix(kind: Int, data: List<Byte>): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(0x4e)
            out.write(1)
            out.write(kind)
            out.write(data.size)
            var zeros = 0
            for (byte in data) {
                val value = byte.toInt() and 255
                if (zeros == 2 && value <= 3) {
                    out.write(3)
                    zeros = 0
                }
                out.write(value)
                zeros = if (value == 0) zeros + 1 else 0
            }
            out.write(0x80)
            return out.toByteArray()
        }

        private fun metadata(nals: List<ByteArray>): Map<Int, List<Byte>> {
            val result = linkedMapOf<Int, List<Byte>>()
            for (nal in nals) {
                val nalType = type(nal)
                if (nalType !in 39..40) continue
                val payload = HevcConfig.Bits(nal, nalType).payload
                val end = payload.lastIndex
                require(end >= 2 && payload[end].toInt() == -128) { "Invalid HEVC SEI end" }
                var pos = 0
                fun field(): Int {
                    var length = 0
                    while (true) {
                        require(pos < end) { "Truncated HEVC SEI header" }
                        val value = payload[pos++].toInt() and 255
                        length += value
                        if (value != 255) return length
                    }
                }
                while (pos < end) {
                    val kind = field()
                    val size = field()
                    require(size <= end - pos) { "Truncated HEVC SEI payload" }
                    when (kind) {
                        137, 144, 147 -> {
                            // Mastering display, content light, alternative transfer.
                            val expected = when (kind) { 137 -> 24; 144 -> 4; else -> 1 }
                            require(nalType == 39 && size == expected)
                            val bytes = payload.copyOfRange(pos, pos + size).toList()
                            val old = result.put(kind, bytes)
                            require(old == null || old == bytes) { "Conflicting HDR SEI $kind" }
                        }
                        0, 1, 3, 5, 6, 129, 132 -> Unit // timing, filler, user data, recovery, sets, hash
                        // Includes registered ITU-T T.35 user data (HDR10+).
                        else -> throw IllegalArgumentException("Unsupported or dynamic HEVC SEI $kind")
                    }
                    pos += size
                }
            }
            return result
        }

        // H.265 7.3.2.2.1 and E.2.1. Follow variable-length syntax up to the
        // video signal description rather than guessing a byte offset.
        private fun video(sps: ByteArray): Video = with(HevcConfig.Bits(sps, 33)) {
            read(4)
            val layers = read(3)
            require(layers <= 6)
            read(1)
            require((read(8) and 0xdf) == 2) { "HEVC Main10 required" }
            repeat(11) { read(8) }
            val flags = IntArray(layers) { read(2) }
            if (layers > 0) require(read(2 * (8 - layers)) == 0)
            for (flag in flags) {
                if (flag and 2 != 0) repeat(11) { read(8) }
                if (flag and 1 != 0) read(8)
            }
            require(ue() <= 15 && ue() == 1) { "HEVC 4:2:0 required" }
            var width = ue()
            var height = ue()
            require(width in 1..65535 && height in 1..65535)
            if (read(1) == 1) {
                repeat(2) { width -= 2 * ue().also { require(it <= 32767) } }
                repeat(2) { height -= 2 * ue().also { require(it <= 32767) } }
                require(width > 0 && height > 0)
            }
            require(ue() == 2 && ue() == 2) { "10-bit luma and chroma required" }
            val pocBits = ue().also { require(it <= 12) } + 4
            val firstLayer = if (read(1) == 1) 0 else layers
            repeat(layers - firstLayer + 1) { repeat(3) { ue() } }
            repeat(6) { ue() } // coding and transform block sizes, transform hierarchy
            if (read(1) == 1 && read(1) == 1) skipScalingLists()
            read(2) // AMP and SAO
            if (read(1) == 1) {
                read(8)
                ue()
                ue()
                read(1)
            }
            skipReferences(pocBits)
            read(2) // temporal MVP, strong intra smoothing
            require(read(1) == 1) { "Missing HDR VUI" }
            if (read(1) == 1 && read(8) == 255) repeat(2) { read(16) }
            if (read(1) == 1) read(1) // overscan
            require(read(1) == 1) { "Missing HEVC video signal type" }
            read(3)
            require(read(1) == 0 && read(1) == 1 && read(8) == 9) { "Limited BT.2020 required" }
            val transfer = read(8)
            require((transfer == 16 || transfer == 18) && read(8) == 9) {
                "PQ or HLG and BT.2020 non-constant luminance required"
            }
            Video(width, height, transfer)
        }

        private fun HevcConfig.Bits.skipScalingLists() {
            for (size in 0..3) repeat(if (size == 3) 2 else 6) {
                if (read(1) == 0) {
                    ue()
                } else {
                    // Signed Exp-Golomb has the same code length as unsigned.
                    if (size > 1) ue()
                    repeat(if (size == 0) 16 else 64) { ue() }
                }
            }
        }

        private fun HevcConfig.Bits.skipReferences(pocBits: Int) {
            var previous = 0
            repeat(ue().also { require(it <= 64) }) { index ->
                if (index > 0 && read(1) == 1) {
                    read(1)
                    ue()
                    var count = 0
                    repeat(previous + 1) {
                        // use_delta_flag is absent when used_by_curr_pic_flag is set.
                        if (read(1) == 1 || read(1) == 1) count++
                    }
                    previous = count
                } else {
                    val negative = ue()
                    val positive = ue()
                    require(negative <= 16 && positive <= 16)
                    previous = negative + positive
                    repeat(previous) {
                        ue()
                        read(1)
                    }
                }
            }
            if (read(1) == 1) repeat(ue().also { require(it <= 32) }) { read(pocBits + 1) }
        }
    }
}
