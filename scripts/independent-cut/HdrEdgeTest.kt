package com.hebi.quickcut.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer

class HdrEdgeTest {
    @Test fun croppedPaddedP010PreservesLowTwoBitsAndChromaOrder() {
        // Interleaved UV words, including values which would alias after 8-bit conversion.
        val bytes = ByteArray(32)
        val row1 = byteArrayOf(0x40, 30, -128, 30, -64, 30, 0, 31)
        val row2 = byteArrayOf(0, 1, 0, -1, -128, 4, 0, 5)
        row1.copyInto(bytes, 8)
        row2.copyInto(bytes, 24)
        val input = ByteBuffer.wrap(bytes).apply { position(4) }
        val output = ByteBuffer.allocate(22).apply { position(2) }
        HdrEdge.copyRows(input, output, 4, 16, 12, 8, 2)
        assertArrayEquals(ByteArray(2) + row1 + ByteArray(4) + row2, output.array())
        assertEquals(4, input.position())
        assertEquals(2, output.position())
    }

    @Test fun limitedCbViewDoesNotDropTheFinalCrWord() {
        val src = ByteArray(16) { (it + 1).toByte() }
        val dst = ByteArray(16)
        fun view(bytes: ByteArray, start: Int) = ByteBuffer.wrap(bytes, start, 14).slice()
        HdrEdge.copyRows(view(src, 0), view(dst, 0), 0, 8, 8, 6, 2)
        HdrEdge.copyRows(view(src, 2), view(dst, 2), 4, 8, 8, 2, 2, 4)
        assertArrayEquals(src, dst)
    }

    @Test fun rejectsOverlappingRowsOrMissingLastWord() {
        val plane = ByteBuffer.allocate(16)
        for ((stride, length) in listOf(6 to 16, 8 to 15)) {
            assertThrows(UnsupportedOperationException::class.java) {
                HdrEdge.copyRows(plane, ByteBuffer.allocate(length), 0, 8, stride, 8, 2)
            }
        }
    }

    @Test fun acceptsOnlyCompleteMain10ConfigAndIndependentIdr() {
        val vps = byteArrayOf(0, 0, 1, 64, 1, 2)
        val sps = byteArrayOf(0, 0, 0, 1, 66, 1, 1, 2)
        val pps = byteArrayOf(0, 0, 1, 68, 1, 3)
        val idr = byteArrayOf(0, 0, 1, 38, 1, 5)
        val config = vps + sps + pps
        HdrEdge.validateAccessUnit(config, idr)
        for (bad in listOf(sps + pps, vps + sps.dropLast(1).toByteArray() + 1.toByte() + pps, config + pps)) {
            assertThrows(UnsupportedOperationException::class.java) { HdrEdge.validateAccessUnit(bad, idr) }
        }
        assertThrows(UnsupportedOperationException::class.java) {
            HdrEdge.validateAccessUnit(config, byteArrayOf(0, 0, 1, 42, 1, 5))
        }
    }

    @Test fun allowsBothRoundedAndTruncatedTimestampsButRejectsOffGrid() {
        assertEquals(2L, HdrEdge.frameNumber(66_666))
        assertEquals(2L, HdrEdge.frameNumber(66_667))
        assertThrows(UnsupportedOperationException::class.java) { HdrEdge.frameNumber(66_500) }
    }
}
