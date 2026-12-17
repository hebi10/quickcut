package com.hebi.quickcut.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AvcColorTest {
    private fun bytes(hex: String) = hex.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    // 640x360 High source with SAR/timing and an API 35 Baseline edge at parameter ID 0.
    private val untaggedSource = bytes("67 64 00 1e ac b2 01 40 5f f2 e0 22 00 00 03 00 02 00 00 03 00 78 1e 2c 5c 90")
    private val limitedEdge = bytes("67 42 c0 29 8d 68 0a 02 ff 96 42 04 04 04 0f 08 84 6a")
    private val untaggedEdge = bytes("67 42 c0 29 8d 68 0a 02 ff 96 01 e1 10 8d 40")

    @Test fun spliceUsesOneLevelWithoutChangingCopiedSourceHeaders() {
        // Source and relocated edge from the rejected API 35 cut at 700 ms.
        val source = bytes("67 42 c0 0d da 05 07 ec 04 40 00 00 03 00 40 00 00 0f 03 c5 0a a8")
        val edge = bytes("67 42 c0 29 43 5a 05 07 e8 07 84 42 35")
        val adjusted = AvcColor.spliceHeaders(listOf(source, edge))
        assertEquals(13, source[3].toInt())
        assertArrayEquals(source.clone().also { it[3] = 41 }, adjusted[0])
        assertArrayEquals(edge, adjusted[1])
        assertArrayEquals(source, AvcColor.spliceHeaders(listOf(source)).single())
        assertThrows(IllegalArgumentException::class.java) {
            AvcColor.spliceHeaders(listOf(untaggedSource, edge))
        }
    }

    @Test fun removesAddedLimitedSignalAndPreservesFollowingRestrictionBits() {
        assertArrayEquals(untaggedEdge, AvcColor.matchSource(untaggedSource, limitedEdge))
        assertArrayEquals(untaggedEdge, AvcColor.matchSource(untaggedSource, untaggedEdge))
    }

    @Test fun explicitColorIsRetainedAndFullRangeCannotBeRelabelled() {
        assertArrayEquals(limitedEdge, AvcColor.matchSource(limitedEdge, limitedEdge))
        val fullEdge = limitedEdge.clone().also { it[10] = 0x46 }
        assertArrayEquals(fullEdge, AvcColor.matchSource(fullEdge, fullEdge))
        assertThrows(IllegalArgumentException::class.java) { AvcColor.matchSource(untaggedSource, fullEdge) }
        assertThrows(IllegalArgumentException::class.java) { AvcColor.matchSource(limitedEdge, fullEdge) }
    }

    @Test fun truncatedOrInvalidParameterSetsCannotBeSpliced() {
        assertThrows(IllegalArgumentException::class.java) {
            AvcColor.matchSource(untaggedSource, limitedEdge.copyOf(13))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AvcColor.matchSource(byteArrayOf(0x68, 1, 2, 3, 4), limitedEdge)
        }
    }

    @Test fun rateRespectsCodecSourceAndResolutionWithoutIntegerOverflow() {
        val avc = AvcBoundary.edgeRate(640, 360, false, 900_000)
        val hevc = AvcBoundary.edgeRate(640, 360, true, 900_000)
        assertTrue(hevc in 1_000_000 until avc)
        assertTrue(avc in 1_500_000..3_000_000)
        assertTrue(AvcBoundary.edgeRate(1920, 1080, false, 6_000_000) in 10_000_000..20_000_000)
        assertEquals(36_000_000, AvcBoundary.edgeRate(1920, 1080, false, Int.MAX_VALUE))
        assertTrue(AvcBoundary.edgeRate(640, 360, false, 0) in 1_000_000..3_000_000)
    }
}
