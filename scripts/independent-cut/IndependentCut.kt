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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Closed IDR groups, 30 fps, private destinations only. Reject uncertain timestamps. */
internal object IndependentCut {
    private const val MAX_FRAMES = 108_000
    private const val MAX_PACKET = 2 shl 20
    private fun ByteArray.type() = first().toInt() and 31
    private fun ByteArray.hevcType(): Int {
        require(size >= 2 && (this[0].toInt() and 129) == 0 && this[1].toInt() in 1..7)
        return first().toInt() ushr 1
    }

    private fun frameAt(us: Long): Int {
        require(us in 0..3_600_000_000L)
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

    private class Index(
        val track: Int, val hevc: Boolean, val width: Int, val height: Int, val highDepth: Boolean,
        val sets: List<ByteArray>, val header: ByteArray?, starts: List<Int>,
        safeEnds: java.util.BitSet, val signal: HdrSignal?,
    ) {
        val plan = GopPlan(starts, safeEnds)
    }

    private fun readSample(extractor: MediaExtractor, buffer: ByteBuffer): List<ByteArray> {
        check(extractor.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or
            MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) == 0)
        require(extractor.sampleSize in 1..buffer.capacity().toLong())
        buffer.clear()
        val size = extractor.readSampleData(buffer, 0)
        require(size in 1..buffer.capacity())
        return units(buffer.array().copyOf(size))
    }

    private suspend fun index(source: File): Index {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.path)
            require(extractor.trackCount in 1..2)
            val track = (0 until extractor.trackCount).single {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            if (extractor.trackCount == 2) {
                require(extractor.getTrackFormat(1 - track).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true)
            }
            val format = extractor.getTrackFormat(track)
            val hevc = when (format.getString(MediaFormat.KEY_MIME)) {
                MediaFormat.MIMETYPE_VIDEO_AVC -> false
                MediaFormat.MIMETYPE_VIDEO_HEVC -> true
                else -> throw UnsupportedOperationException("AVC or HEVC only")
            }
            val transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)
            val hdr = format.containsKey(MediaFormat.KEY_HDR_STATIC_INFO) ||
                transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG
            require(format.getInteger(MediaFormat.KEY_ROTATION, 0) == 0)
            require(!format.containsKey(MediaFormat.KEY_HDR10_PLUS_INFO))
            val width = format.getInteger(MediaFormat.KEY_WIDTH)
            val height = format.getInteger(MediaFormat.KEY_HEIGHT)
            require(width in 1..4096 && height in 1..4096)
            fun config(key: String): List<ByteArray> {
                val buf = checkNotNull(format.getByteBuffer(key)).duplicate()
                return units(ByteArray(buf.remaining()).also { buf.get(it) })
            }
            val sets: List<ByteArray>
            var header: ByteArray? = null
            if (hevc) {
                val csd = config("csd-0")
                sets = (32..34).map { type -> csd.single { it.hevcType() == type } }
                header = HevcConfig.record(sets[0], sets[1], sets[2])
                if (hdr) require(header[17].toInt() and 7 == 2)
            } else {
                require(!hdr)
                sets = listOf(config("csd-0").single(), config("csd-1").single())
                require(sets[0].type() == 7 && sets[0][4].toInt() and 128 != 0)
                require(sets[1].type() == 8 && sets[1][1].toInt() and 192 == 192)
                require((sets[0][1].toInt() and 255) in setOf(66, 77, 100))
            }
            val highDepth = hdr || (header != null && (header[1].toInt() and 31) != 1)
            extractor.selectTrack(track)
            val buffer = ByteBuffer.allocate(MAX_PACKET)
            val starts = mutableListOf<Int>()
            val seen = java.util.BitSet()
            val safeEnds = java.util.BitSet()
            var signal: HdrSignal? = null
            var count = 0
            var max = -1
            while (extractor.sampleTrackIndex == track) {
                require(count < MAX_FRAMES)
                if (count % 64 == 0) currentCoroutineContext().ensureActive()
                val index = frameAt(extractor.sampleTime)
                require(!seen[index])
                seen.set(index)
                val sync = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                val packet = if (sync || hdr) readSample(extractor, buffer) else null
                if (hdr) hdrGuard {
                    val nals = checkNotNull(packet)
                    if (count == 0) {
                        val source = HdrSignal.from(sets[1], nals)
                        require(transfer == 0 || transfer == if (source.transfer == 16)
                            MediaFormat.COLOR_TRANSFER_ST2084 else MediaFormat.COLOR_TRANSFER_HLG)
                        signal = source
                    } else checkNotNull(signal).checkSource(nals)
                }
                if (sync) {
                    require(index == count && max == count - 1)
                    val nals = checkNotNull(packet)
                    require(if (hevc) nals.any { it.hevcType() in 19..20 } else nals.any { it.type() == 5 })
                    starts.add(count)
                }
                require(starts.isNotEmpty() && index >= starts.last())
                max = maxOf(index, max)
                count++
                // Unique nonnegative display indices and max==count-1 prove that the
                // decode prefix includes exactly the selected pictures (also with B frames).
                if (max == count - 1) safeEnds.set(count)
                extractor.advance()
            }
            require(count > 0 && max == count - 1)
            require(abs(format.getLong(MediaFormat.KEY_DURATION) * 30 - count * 1_000_000L) < 30_000L)
            return Index(track, hevc, width, height, highDepth, sets, header, starts + count, safeEnds, signal)
        } finally {
            extractor.release()
        }
    }

    suspend fun recommend(source: File, ranges: List<LongRange>): List<Pair<Long, Long>>? {
        val info = index(source)
        val frames = ranges.map { frameAt(it.first) until frameAt(it.last + 1) }
        return info.plan.recommend(frames)?.map {
            ((it.first * 1_000_000L + 15) / 30) to (((it.last + 1) * 1_000_000L + 15) / 30)
        }
    }

    suspend fun write(
        source: File, ranges: List<LongRange>, mute: Boolean, destination: File, copyVideoOnly: Boolean = false,
    ): String {
        val result = export(source, ranges, mute, destination, copyVideoOnly)
        return "own-copy-${result.copied}-encode-${result.encoded}"
    }

    class HdrBoundaryException(cause: Exception? = null) :
        UnsupportedOperationException("Cannot guarantee Main10 preservation", cause)

    private inline fun <T> hdrGuard(block: () -> T): T = try {
        block()
    } catch (cancel: kotlinx.coroutines.CancellationException) {
        throw cancel
    } catch (failure: Exception) {
        throw HdrBoundaryException(failure)
    }

    data class Result(val copied: Int, val encoded: Int, val audioCopied: Boolean)

    suspend fun export(
        source: File, ranges: List<LongRange>, mute: Boolean, destination: File, copyVideoOnly: Boolean,
        hdrEncode: (String, Long, Long) -> List<AvcBoundary.Frame> = HdrEdge::encode,
    ): Result = coroutineScope {
        require(!destination.exists() && ranges.size in 1..256)
        val info = index(source)
        var selectionSize = 0L
        val segments = ranges.map {
            require(!it.isEmpty())
            val start = frameAt(it.first)
            val end = frameAt(it.last + 1)
            selectionSize += end - start
            require(selectionSize <= MAX_FRAMES)
            info.plan.segments(start, end)
        }
        val edges = segments.flatten().filterNot { it.copy }.distinct()
        if (edges.isNotEmpty() && (copyVideoOnly || info.highDepth && info.signal == null)) {
            if (info.highDepth) throw HdrBoundaryException()
            throw UnsupportedOperationException("Cut requires boundary encoding")
        }
        // Validate all Main10 edges before creating a destination. Keep a bounded
        // cache, so an unsupported second edge cannot leave a partial HDR result.
        val prepared = mutableMapOf<GopPlan.Segment, List<List<ByteArray>>>()
        info.signal?.let { signal ->
            var bytes = 0L
            for (part in edges) {
                ensureActive()
                prepared[part] = hdrGuard {
                    val frames = hdrEncode(source.path, part.left * 1_000_000L / 30, part.right * 1_000_000L / 30)
                    require(frames.size == part.right - part.left)
                    frames.mapIndexed { i, frame ->
                        bytes += frame.data.size
                        require(bytes <= 24L * 1024 * 1024 && frameAt(frame.ptsUs) == part.left + i)
                        val nals = units(frame.data)
                        if (i == 0) signal.restore(nals) else {
                            require(nals.none { it.hevcType() in 16..34 })
                            signal.checkSource(nals)
                            nals
                        }
                    }
                }
            }
        }
        val audio = if (mute) null else async(Dispatchers.IO) { AacTimeline.prepare(source.path, ranges) }
        val reader = MediaExtractor()
        try {
            reader.setDataSource(source.path)
            reader.selectTrack(info.track)
            TrialMp4.Sink.open(destination, info.hevc).use { output ->
                val sets = Parameters(info)
                val buffer = ByteBuffer.allocate(MAX_PACKET)
                var copied = 0
                var cursor = 0
                for (parts in segments) {
                    val offset = output.size - parts.first().left
                    for (part in parts) {
                        val (left, right, copy) = part
                        ensureActive()
                        if (copy) {
                            if (cursor != left) {
                                reader.seekTo(left * 1_000_000L / 30, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                                cursor = left
                            }
                            require(frameAt(reader.sampleTime) == left)
                            val seen = java.util.BitSet()
                            while (cursor < right) {
                                if (cursor % 32 == 0) ensureActive()
                                val frame = frameAt(reader.sampleTime)
                                require(frame in left until right && !seen[frame - left])
                                seen.set(frame - left)
                                val nals = readSample(reader, buffer)
                                sets.emit(output, offset + frame, nals, false)
                                reader.advance()
                                cursor++
                            }
                            copied += right - left
                        } else if (info.highDepth) {
                            for ((i, nals) in prepared.getValue(part).withIndex()) {
                                hdrGuard { sets.emit(output, offset + left + i, nals, true) }
                            }
                        } else {
                            val edge = AvcBoundary.encode(source.path, left * 1_000_000L / 30,
                                right * 1_000_000L / 30, info.hevc)
                            require(edge.size == right - left) { "Missing frames at $left: ${edge.size}" }
                            for ((i, frame) in edge.withIndex()) {
                                require(frameAt(frame.ptsUs) == left + i)
                                sets.emit(output, offset + left + i, units(frame.data), true)
                            }
                            if (!info.hevc) require(sets.sps.size == 2 && sets.pps.size == 2)
                        }
                    }
                }
                val sound = audio?.await()
                ensureActive()
                output.finish(info.width, info.height, sets.sps, sets.pps, sound, info.header)
                Result(copied, output.size - copied, sound?.copied == true)
            }
        } finally {
            reader.release()
        }
    }

    private class Parameters(private val info: Index) {
        val sps = mutableListOf(info.sets[0])
        val pps = mutableListOf(info.sets[1])
        private val hevcSets = info.sets
        private val hevcConfig = info.header
        private val hevc = info.hevc
        fun emit(output: TrialMp4.Sink, index: Int, nals: List<ByteArray>, edge: Boolean) {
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
                if (!edge) {
                    for (n in nals) if (n.hevcType() in 32..34) {
                        require(n.contentEquals(hevcSets[n.hevcType() - 32]))
                    }
                }
                // Copy prefix/suffix SEI, including mastering display and content light levels.
                val slices = nals.filter { it.hevcType() < 32 || it.hevcType() in 39..40 }
                require(slices.any { it.hevcType() < 32 })
                for (part in sets + slices) {
                    writer.writeInt(part.size); writer.write(part)
                }
                output.add(index, sync, packet.toByteArray())
                return
            }
            for (nal in nals) {
                val type = nal.type()
                if (edge && (type == 7 || type == 8)) {
                    val table = if (type == 7) sps else pps
                    val entry = relocate(if (type == 7) AvcColor.matchSource(sps[0], nal) else nal)
                    if (table.size == 1) table.add(entry) else check(table[1].contentEquals(entry))
                    continue
                }
                if (!edge && (type == 7 || type == 8)) {
                    require(nal.contentEquals(info.sets[type - 7]))
                }
                if (type != 1 && type != 5) continue
                val bytes = if (edge) relocate(nal) else nal
                writer.writeInt(bytes.size); writer.write(bytes)
            }
            require(packet.size() > 0)
            output.add(index, nals.any { it.type() == 5 }, packet.toByteArray())
        }
    }
}
