package com.hebi.quickcut.media

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AvcPumpTest {
    @Test fun waitsForBFramesAfterFutureReferenceAndIgnoresDuplicates() {
        val window = AvcBoundary.InputWindow(33_333L, 133_333L)
        for (pts in listOf(0L, 133_333L, 33_333L, 100_000L, 100_000L)) {
            window.queued(pts)
            assertFalse(window.complete)
        }
        window.queued(66_667L)
        assertTrue(window.complete)
    }

    @Test fun neverStopsEarlyForOffGridCuts() {
        val window = AvcBoundary.InputWindow(0L, 49_000L)
        window.queued(0L)
        window.queued(33_333L)
        assertFalse(window.complete)
    }

    @Test fun copiesCroppedRowsWithoutTouchingPaddingOrOtherChromaChannel() {
        val copier = AvcBoundary.PlaneCopier()
        for (srcStep in 1..2) for (dstStep in 1..2) {
            val src = ByteBuffer.allocateDirect(24)
            val dst = ByteBuffer.allocateDirect(20)
            val expected = ByteArray(20) { 77 }
            dst.put(expected)
            for (row in 0..1) for (col in 0..3) {
                val sample = (row * 4 + col + 128).toByte()
                src.put(4 + row * 12 + col * srcStep, sample)
                expected[1 + row * 10 + col * dstStep] = sample
            }
            src.limit(17 + 3 * srcStep).position(2)
            dst.limit(12 + 3 * dstStep).position(1)
            copier.copy(src.asReadOnlyBuffer(), dst, 4, 2, 2, 12, 10, srcStep, dstStep)
            assertEquals(1, dst.position())
            assertEquals(12 + 3 * dstStep, dst.limit())
            dst.clear()
            assertArrayEquals(expected, ByteArray(20).also { dst.get(it) })
        }
    }

    @Test fun copiesTightlyPackedPlaneAtBufferOffset() {
        val src = ByteBuffer.wrap(byteArrayOf(99, 1, 2, 3, 4))
        val dst = ByteBuffer.allocate(4)
        AvcBoundary.PlaneCopier().copy(src, dst, 2, 2, 1, 2, 2, 1, 1)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), dst.array())
        assertEquals(0, src.position())
    }

    @Test fun copiesAliasedUvPlanesToReversedOrder() {
        val src = ByteBuffer.allocateDirect(8)
        src.put(byteArrayOf(1, 11, 2, 12, 3, 13, 4, 14))
        val dst = ByteBuffer.allocateDirect(8)
        val copier = AvcBoundary.PlaneCopier()
        for (plane in 0..1) {
            src.position(plane)
            dst.position(1 - plane)
            copier.copy(src.slice(), dst.slice(), 2, 2, 0, 4, 4, 2, 2)
        }
        dst.clear()
        assertArrayEquals(byteArrayOf(11, 1, 12, 2, 13, 3, 14, 4), ByteArray(8).also { dst.get(it) })
    }

    @Test fun rejectsTruncatedFinalRowBeforeCopying() {
        val src = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4))
        src.limit(3)
        val dst = ByteBuffer.allocate(4)
        assertThrows(IllegalArgumentException::class.java) {
            AvcBoundary.PlaneCopier().copy(src, dst, 2, 2, 0, 2, 2, 1, 1)
        }
        assertArrayEquals(ByteArray(4), dst.array())
    }
}
