package com.hebi.quickcut.media

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** Standalone, non-shipping prototype for the bounded comparison fixtures. */
internal object IndependentCut {
    private data class UnitData(val index: Int, val sync: Boolean, val nals: List<ByteArray>)
    private fun ByteArray.type() = first().toInt() and 31
    private fun ByteArray.hevcType(): Int {
        require(size >= 2 && (this[0].toInt() and 129) == 0 && this[1].toInt() in 1..7)
        return first().toInt() ushr 1
    }

    private fun frameAt(us: Long): Int {
        require(us in 0..10_000_000L)
        val index = ((us * 30 + 500_000) / 1_000_000).toInt()
        require(abs(us * 30 - index * 1_000_000L) <= 60) { "Not frame-aligned: $us" }
        return index
    }

    private fun units(data: ByteArray): List<ByteArray> {
        val result = mutableListOf<ByteArray>()
        var start = -1
        var zeros = 0
        for (i in data.indices) {
            val value = data[i].toInt()
            if (value == 1 && zeros >= 2) {
                if (start >= 0) result.add(data.copyOfRange(start, i - zeros))
                start = i + 1
            }
            zeros = if (value == 0) zeros + 1 else 0
        }
        check(start in 0 until data.size) { "Missing Annex B prefix" }
        result.add(data.copyOfRange(start, data.size - zeros))
        return result
    }

    // Our boundary encoder uses SPS/PPS 0. Relocate to 1 so unmodified source
    // slices keep referring to 0. Only CAVLC permits this shift without CABAC realignment.
    private fun relocate(nal: ByteArray): ByteArray {
        val raw = ByteArray(nal.size)
        var n = 0
        var zeros = 0
        for (i in 1 until nal.size) {
            val b = nal[i].toInt() and 255
            if (zeros == 2 && b == 3) {
                zeros = 0
                continue
            }
            raw[n++] = nal[i]
            zeros = if (b == 0) zeros + 1 else 0
        }
        fun bit(i: Int) = (raw[i / 8].toInt() ushr (7 - i % 8)) and 1
        var pos = 0
        fun skipUe() {
            val start = pos
            while (bit(pos) == 0) { pos++; require(pos - start < 30) }
            pos += pos - start + 1
        }
        when (nal.type()) {
            7 -> pos = 24
            8 -> require(bit(2) == 0) { "CABAC not supported" }
            1, 5 -> { skipUe(); skipUe() }
            else -> error("Not a parameter or slice")
        }
        val count = if (nal.type() == 8) 2 else 1
        require((0 until count).all { bit(pos + it) == 1 }) { "Expected encoder parameter ID zero" }
        val out = ByteArray(n + 1)
        fun set(i: Int) { out[i / 8] = (out[i / 8].toInt() or (128 ushr (i % 8))).toByte() }
        for (i in 0 until pos) if (bit(i) == 1) set(i)
        repeat(count) { set(pos + 3 * it + 1) } // ue(1) = 010
        val shift = count * 2
        var i = pos + count
        while (i % 8 != 0) {
            if (bit(i) == 1) set(i + shift)
            i++
        }
        for (j in i / 8 until n) {
            val v = raw[j].toInt() and 255
            out[j] = (out[j].toInt() or (v ushr shift)).toByte()
            out[j + 1] = (v shl (8 - shift)).toByte()
        }
        val escaped = ByteArray(out.size * 3 / 2 + 3)
        escaped[0] = nal[0]
        var used = 1
        zeros = 0
        for (j in 0 until (if (out[n].toInt() == 0) n else n + 1)) {
            val b = out[j].toInt() and 255
            if (zeros == 2 && b <= 3) { escaped[used++] = 3; zeros = 0 }
            escaped[used++] = out[j]
            zeros = if (b == 0) zeros + 1 else 0
        }
        return escaped.copyOf(used)
    }

    suspend fun write(source: File, ranges: List<LongRange>, mute: Boolean, destination: File): String = coroutineScope {
        require(!destination.exists() && ranges.size in 1..16)
        val extractor = MediaExtractor()
        val frames = mutableListOf<UnitData>()
        val sps = mutableListOf<ByteArray>()
        val pps = mutableListOf<ByteArray>()
        val hevc: Boolean
        var hevcSets = emptyList<ByteArray>()
        var hevcConfig: ByteArray? = null
        val width: Int
        val height: Int
        try {
            extractor.setDataSource(source.path)
            val track = (0 until extractor.trackCount).single {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            val format = extractor.getTrackFormat(track)
            hevc = when (format.getString(MediaFormat.KEY_MIME)) {
                MediaFormat.MIMETYPE_VIDEO_AVC -> false
                MediaFormat.MIMETYPE_VIDEO_HEVC -> true
                else -> throw UnsupportedOperationException("AVC or HEVC only")
            }
            val transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)
            if (format.containsKey(MediaFormat.KEY_HDR_STATIC_INFO) ||
                transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG) {
                throw UnsupportedOperationException("HDR must retain transfer and static metadata")
            }
            width = format.getInteger(MediaFormat.KEY_WIDTH)
            height = format.getInteger(MediaFormat.KEY_HEIGHT)
            require(format.getInteger(MediaFormat.KEY_ROTATION, 0) == 0)
            fun config(key: String): List<ByteArray> {
                val buf = checkNotNull(format.getByteBuffer(key)).duplicate()
                return units(ByteArray(buf.remaining()).also { buf.get(it) })
            }
            if (hevc) {
                val csd = config("csd-0")
                hevcSets = (32..34).map { type -> csd.single { it.hevcType() == type } }
                hevcConfig = HevcConfig.record(hevcSets[0], hevcSets[1], hevcSets[2])
            } else {
                sps.add(config("csd-0").single()); pps.add(config("csd-1").single())
                require(sps[0].type() == 7 && sps[0][4].toInt() and 128 != 0)
                require(pps[0].type() == 8 && pps[0][1].toInt() and 192 == 192)
            }
            extractor.selectTrack(track)
            val buffer = ByteBuffer.allocate(2 shl 20)
            while (extractor.sampleTime >= 0) {
                check(frames.size < 300)
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                require(size > 0)
                val nals = units(buffer.array().copyOf(size))
                val sync = if (hevc) nals.any { it.hevcType() in 19..20 } else nals.any { it.type() == 5 }
                require(sync == (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0))
                frames.add(UnitData(frameAt(extractor.sampleTime), sync, nals))
                extractor.advance()
            }
        } finally {
            extractor.release()
        }
        require(frames.map { it.index }.sorted() == (0 until 300).toList())
        val starts = frames.indices.filter { frames[it].sync } + frames.size
        require(starts.first() == 0)
        for ((a, b) in starts.zipWithNext()) {
            require(frames[a].index == a && (a until b).all { frames[it].index in a until b })
        }
        val plan = GopPlan(starts)
        val output = mutableListOf<TrialMp4.Picture>()
        var copied = 0
        fun emit(index: Int, nals: List<ByteArray>, edge: Boolean) {
            val packet = ByteArrayOutputStream()
            val writer = DataOutputStream(packet)
            if (hevc) {
                // hev1 allows parameter changes at random access points. Restore
                // the source parameter sets each time we return to intact GOPs.
                val sync = nals.any { it.hevcType() in 19..21 }
                val sets = when {
                    !sync -> emptyList()
                    !edge -> hevcSets
                    else -> (32..34).map { type -> nals.first { it.hevcType() == type } }
                }
                if (sync && edge) {
                    HevcConfig.includeBoundary(checkNotNull(hevcConfig), HevcConfig.record(sets[0], sets[1], sets[2]))
                }
                val slices = nals.filter { it.hevcType() < 32 }
                require(slices.isNotEmpty())
                for (part in sets + slices) {
                    writer.writeInt(part.size); writer.write(part)
                }
                output.add(TrialMp4.Picture(index, sync, packet.toByteArray()))
                return
            }
            for (nal in nals) {
                val type = nal.type()
                if (edge && (type == 7 || type == 8)) {
                    val table = if (type == 7) sps else pps
                    val entry = relocate(nal)
                    if (table.size == 1) table.add(entry) else check(table[1].contentEquals(entry))
                    continue
                }
                if (type != 1 && type != 5) continue
                val bytes = if (edge) relocate(nal) else nal
                writer.writeInt(bytes.size); writer.write(bytes)
            }
            require(packet.size() > 0)
            output.add(TrialMp4.Picture(index, nals.any { it.type() == 5 }, packet.toByteArray()))
        }
        // A separate extractor and codec can prepare audio while video edges encode.
        // Structured concurrency joins both branches before releasing the source.
        val audio = if (mute) null else async(Dispatchers.IO) { AacTimeline.prepare(source.path, ranges) }
        for (range in ranges) {
            val start = frameAt(range.first)
            val end = frameAt(range.last + 1)
            val offset = output.size - start
            require(start < end)
            for ((left, right, copy) in plan.segments(start, end)) {
                if (copy) {
                    for (i in left until right) emit(offset + frames[i].index, frames[i].nals, false)
                    copied += right - left
                } else {
                    val edge = AvcBoundary.encode(source.path, left * 1_000_000L / 30, right * 1_000_000L / 30, hevc)
                    require(edge.size == right - left) { "Missing frames at $left: ${edge.size}" }
                    for ((i, frame) in edge.withIndex()) {
                        require(frameAt(frame.ptsUs) == left + i)
                        emit(offset + left + i, units(frame.data), true)
                    }
                    if (!hevc) require(sps.size == 2 && pps.size == 2)
                }
            }
        }
        val sound = audio?.await()
        TrialMp4.writeFile(destination, width, height, sps, pps, output, sound, hevcConfig)
        "own-copy-$copied-encode-${output.size - copied}"
    }
}
