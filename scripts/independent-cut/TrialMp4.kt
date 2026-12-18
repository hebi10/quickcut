package com.hebi.quickcut.media

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile

/** 30 fps MP4 with signed composition offsets. Video payload is streamed to private storage. */
internal object TrialMp4 {
    private data class Picture(val displayIndex: Int, val sync: Boolean, val size: Int)

    class Sink private constructor(private val file: RandomAccessFile) : java.io.Closeable {
        private val pictures = mutableListOf<Picture>()
        val size get() = pictures.size

        companion object {
            fun open(destination: File, hevc: Boolean): Sink {
                check(destination.createNewFile()) { "Refusing to overwrite a file" }
                val out = RandomAccessFile(destination, "rw")
                try {
                    out.write(fileType(hevc))
                    out.writeInt(0)
                    out.writeBytes("mdat")
                    return Sink(out)
                } catch (error: Throwable) {
                    out.close()
                    throw error
                }
            }
        }

        fun add(index: Int, sync: Boolean, packet: ByteArray) {
            require(pictures.size < 108_000 && packet.isNotEmpty() && file.filePointer + packet.size < 2_000_000_000L)
            file.write(packet)
            pictures.add(Picture(index, sync, packet.size))
        }

        fun finish(width: Int, height: Int, sps: List<ByteArray>, pps: List<ByteArray>,
                   sound: AacTimeline.Track?, hevcConfig: ByteArray?) {
            finalizeMovie(file, width, height, sps, pps, pictures, sound, hevcConfig)
        }

        override fun close() = file.close()
    }

    private fun fileType(hevc: Boolean) = bytes {
        box("ftyp") {
            writeBytes("isom"); writeInt(512)
            writeBytes(if (hevc) "isomiso6mp41" else "isomiso2avc1mp41")
        }
    }

    private fun bytes(block: DataOutputStream.() -> Unit): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { it.block() }
        return buffer.toByteArray()
    }

    private fun DataOutputStream.box(type: String, block: DataOutputStream.() -> Unit) {
        val body = bytes(block)
        writeInt(body.size + 8)
        writeBytes(type)
        write(body)
    }

    private fun DataOutputStream.matrix() {
        for (i in 0..8) writeInt(when (i) {
            0, 4 -> 65536
            8 -> 1 shl 30
            else -> 0
        })
    }

    private fun finalizeMovie(file: RandomAccessFile, width: Int, height: Int, sps: List<ByteArray>, pps: List<ByteArray>,
                  pictures: List<Picture>, sound: AacTimeline.Track?, hevcConfig: ByteArray?) {
        val head = fileType(hevcConfig != null)
        val videoOffset = head.size + 8
        val audioOffset = videoOffset + pictures.sumOf { it.size }
        val audio = sound?.samples.orEmpty()
        val end = audioOffset + audio.sumOf { it.data.size }
        val durationMs = (pictures.size * 1000 + 15) / 30
        require(pictures.isNotEmpty() && pictures.first().sync)
        require(pictures.map { it.displayIndex }.sorted() == pictures.indices.toList())
        if (sound != null) require(audio.isNotEmpty())
        val header = bytes {
            box("moov") {
                box("mvhd") {
                    write(ByteArray(12)); writeInt(1000); writeInt(durationMs)
                    writeInt(65536); writeShort(256); write(ByteArray(10))
                    matrix(); write(ByteArray(24)); writeInt(3)
                }
                for (id in 1..(if (sound == null) 1 else 2)) {
                    val video = id == 1
                    val count = if (video) pictures.size else audio.size
                    val step = if (video) 1000 else 1024
                    val scale = if (video) 30000 else checkNotNull(sound).sampleRate
                    box("trak") {
                        box("tkhd") {
                            writeInt(7); writeLong(0); writeInt(id); writeInt(0); writeInt(durationMs)
                            write(ByteArray(12)); writeShort(if (video) 0 else 256); writeShort(0)
                            matrix(); writeInt(if (video) width shl 16 else 0); writeInt(if (video) height shl 16 else 0)
                        }
                        if (!video) box("edts") {
                            box("elst") {
                                writeInt(0); writeInt(1); writeInt(durationMs); writeInt(0); writeInt(65536)
                            }
                        }
                        box("mdia") {
                            box("mdhd") {
                                write(ByteArray(12)); writeInt(scale); writeInt(count * step)
                                writeShort(0x55c4); writeShort(0)
                            }
                            box("hdlr") {
                                writeLong(0); writeBytes(if (video) "vide" else "soun")
                                write(ByteArray(13))
                            }
                            box("minf") {
                                if (video) box("vmhd") { writeInt(1); writeLong(0) }
                                else box("smhd") { writeLong(0) }
                                box("dinf") {
                                    box("dref") { writeInt(0); writeInt(1); box("url ") { writeInt(1) } }
                                }
                                box("stbl") {
                                    box("stsd") {
                                        writeInt(0); writeInt(1)
                                        if (video) box(if (hevcConfig == null) "avc1" else "hev1") {
                                            writeLong(1); write(ByteArray(16)); writeShort(width); writeShort(height)
                                            writeInt(72 shl 16); writeInt(72 shl 16); writeInt(0); writeShort(1)
                                            write(ByteArray(32)); writeShort(24); writeShort(-1)
                                            if (hevcConfig != null) box("hvcC") { write(hevcConfig) }
                                            else box("avcC") {
                                                writeByte(1); write(sps.first(), 1, 3); writeByte(255)
                                                writeByte(224 + sps.size)
                                                for (n in sps) { writeShort(n.size); write(n) }
                                                writeByte(pps.size)
                                                for (n in pps) { writeShort(n.size); write(n) }
                                                if (sps.first()[1].toInt() == 100) {
                                                    writeByte(253); writeByte(248); writeByte(248); writeByte(0)
                                                }
                                            }
                                        } else box("mp4a") {
                                            writeLong(1); writeLong(0); writeShort(checkNotNull(sound).channels); writeShort(16)
                                            writeInt(0); writeInt(scale shl 16)
                                            val config = checkNotNull(checkNotNull(sound).format.getByteBuffer("csd-0")).duplicate()
                                            val n = config.remaining()
                                            require(n in 2..64)
                                            box("esds") {
                                                writeInt(0); writeByte(3); writeByte(23 + n); writeShort(2); writeByte(0)
                                                writeByte(4); writeByte(15 + n); writeByte(64); writeByte(21)
                                                write(ByteArray(11)); writeByte(5); writeByte(n)
                                                write(ByteArray(n).also { config.get(it) })
                                                writeByte(6); writeByte(1); writeByte(2)
                                            }
                                        }
                                    }
                                    box("stts") { writeInt(0); writeInt(1); writeInt(count); writeInt(step) }
                                    if (video) {
                                        if (pictures.indices.any { pictures[it].displayIndex != it }) box("ctts") {
                                            writeInt(1 shl 24); writeInt(count)
                                            pictures.forEachIndexed { i, frame ->
                                                writeInt(1); writeInt((frame.displayIndex - i) * step)
                                            }
                                        }
                                        box("stss") {
                                            writeInt(0); writeInt(pictures.count { it.sync })
                                            pictures.forEachIndexed { i, frame -> if (frame.sync) writeInt(i + 1) }
                                        }
                                    }
                                    box("stsc") { writeInt(0); writeInt(1); writeInt(1); writeInt(count); writeInt(1) }
                                    box("stsz") {
                                        writeLong(0); writeInt(count)
                                        if (video) pictures.forEach { writeInt(it.size) }
                                        else audio.forEach { writeInt(it.data.size) }
                                    }
                                    box("stco") { writeInt(0); writeInt(1); writeInt(if (video) videoOffset else audioOffset) }
                                }
                            }
                        }
                    }
                }
            }
        }
        check(file.filePointer == audioOffset.toLong())
        audio.forEach { file.write(it.data) }
        require(file.filePointer == end.toLong())
        file.write(header)
        file.seek(head.size.toLong())
        file.writeInt(end - head.size)
    }
}
