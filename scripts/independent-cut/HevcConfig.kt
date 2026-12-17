package com.hebi.quickcut.media

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Single-layer hev1. Main10 is copy-only and retains source parameter sets. */
internal object HevcConfig {
    /** The inputs contain the two-byte NAL headers, with no start code or size prefix. */
    fun record(vps: ByteArray, sps: ByteArray, pps: ByteArray): ByteArray {
        val video = Bits(vps, 32)
        val sequence = Bits(sps, 33)
        val picture = Bits(pps, 34)

        // H.265 7.3.2.2.1: read the SPS from the unescaped payload only.
        require(sequence.read(4) == video.read(4)) { "SPS references a different VPS" }
        val subLayers = sequence.read(3)
        val nested = sequence.read(1)
        require(subLayers <= 6 && (subLayers != 0 || nested == 1))
        // General profile/tier, compatibility flags, constraint flags and level.
        val profileTierLevel = ByteArray(12) { sequence.read(8).toByte() }
        // Require profile space 0 and profile_idc 1, preserving the tier bit.
        val profile = profileTierLevel[0].toInt() and 0xdf
        require(profile in 1..2) { "HEVC Main or Main10 required" }
        val flags = IntArray(subLayers) { sequence.read(2) }
        if (subLayers > 0) require(sequence.read(2 * (8 - subLayers)) == 0)
        for (flag in flags) {
            if ((flag and 2) != 0) repeat(11) { sequence.read(8) }
            if ((flag and 1) != 0) sequence.read(8)
        }
        val spsId = sequence.ue()
        require(spsId <= 15 && picture.ue() <= 63 && picture.ue() == spsId) {
            "Mismatched HEVC parameter sets"
        }
        require(sequence.ue() == 1) { "HEVC 4:2:0 required" }
        require(sequence.ue() > 0 && sequence.ue() > 0) // width, height
        if (sequence.read(1) != 0) repeat(4) { sequence.ue() } // conformance window
        val depth = sequence.ue()
        require(sequence.ue() == depth && (depth == 0 || (profile == 2 && depth == 2)))

        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(1)
            out.write(profileTierLevel)
            out.writeShort(0xf000) // no minimum spatial segmentation constraint
            out.writeByte(0xfc) // parallelism unknown
            out.writeByte(0xfd) // chromaFormat 1
            out.writeByte(0xf8 or depth) // bitDepthLumaMinus8
            out.writeByte(0xf8 or depth) // bitDepthChromaMinus8
            out.writeShort(0) // average frame rate unspecified
            out.writeByte(((subLayers + 1) shl 3) or (nested shl 2) or 3)
            out.writeByte(3)
            // hev1 permits further sets in-band. Preserve the original escaped NALs.
            for ((index, nal) in listOf(vps, sps, pps).withIndex()) {
                out.writeByte(32 + index) // array_completeness = 0
                out.writeShort(1)
                out.writeShort(nal.size)
                out.write(nal)
            }
        }
        return bytes.toByteArray()
    }

    // General decoder requirements must cover every in-band parameter set.
    fun includeBoundary(header: ByteArray, edge: ByteArray) {
        fun unsigned(i: Int) = header[i].toInt() and 255
        fun other(i: Int) = edge[i].toInt() and 255
        require(header.size >= 23 && edge.size >= 23 && header[17] == edge[17] && (unsigned(1) and 223) == (other(1) and 223))
        header[1] = (unsigned(1) or other(1)).toByte()
        for (i in 2..11) header[i] = (unsigned(i) and other(i)).toByte()
        header[12] = maxOf(unsigned(12), other(12)).toByte()
        val layers = maxOf(unsigned(21) and 56, other(21) and 56)
        header[21] = (layers or (unsigned(21) and other(21) and 4) or 3).toByte()
    }

    private class Bits(nal: ByteArray, type: Int) {
        private val payload: ByteArray
        private var offset = 0

        init {
            require(nal.size in 3..65535)
            // forbidden_zero_bit = 0, nuh_layer_id = 0, nuh_temporal_id_plus1 = 1.
            require(nal[0].toInt() == (type shl 1) && nal[1].toInt() == 1) {
                "Expected single-layer HEVC parameter set of type $type"
            }
            val raw = ByteArrayOutputStream()
            var zeros = 0
            for (i in 2 until nal.size) {
                val value = nal[i].toInt() and 255
                if (zeros == 2 && value == 3) {
                    require(i < nal.lastIndex && nal[i + 1].toInt() in 0..3)
                    zeros = 0
                    continue
                }
                require(zeros < 2 || value > 2) { "Unescaped HEVC byte sequence" }
                raw.write(value)
                zeros = if (value == 0) zeros + 1 else 0
            }
            payload = raw.toByteArray()
        }

        fun read(count: Int): Int {
            require(offset + count <= payload.size * 8) { "Truncated HEVC parameter set" }
            var bits = 0
            repeat(count) {
                val byte = payload[offset / 8].toInt()
                bits = (bits shl 1) or ((byte ushr (7 - offset % 8)) and 1)
                offset++
            }
            return bits
        }

        fun ue(): Int {
            var zeros = 0
            while (read(1) == 0) {
                zeros++
                require(zeros <= 30)
            }
            return (1 shl zeros) - 1 + read(zeros)
        }
    }
}
