package com.hebi.quickcut.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HdrSignalTest {
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // HEVC parameter sets and static SEI from the independent-cut PQ / HLG fixtures.
    private val vps = bytes("40010c01ffff02200000030090000003000003003f959009")
    private val pq = bytes("42010102200000030090000003000003003fa00502016936595924932bc05a848804820000030002000003003c10")
    private val hlg = pq.clone().apply { this[32] = 0x89.toByte() }
    private val pps = bytes("4401c172b46240")
    private val cll = bytes("4e01900403e8019080")
    private val mastering = bytes("4e01891833c286c41d4c0bb884d03e803d13404200989680000003003280")
    private val idr = bytes("2801af")
    private val edge = listOf(vps, pq, pps, idr)
    private val source = listOf(vps, pq, pps, cll, mastering, idr)

    @Test fun restoresOnlyStaticMessagesBeforeIdrAndEscapesZeroRuns() {
        val signal = HdrSignal.from(pq, source)
        assertEquals(16, signal.transfer)
        val result = signal.restore(edge)
        assertEquals(6, result.size)
        assertArrayEquals(cll, result[3])
        assertArrayEquals(mastering, result[4])
        assertArrayEquals(idr, result.last())
        signal.checkSource(result)
        assertEquals(6, signal.restore(result).size)
    }

    @Test fun hlgDoesNotInventStaticMessagesOrRelabelPq() {
        val hlgEdge = listOf(vps, hlg, pps, idr)
        val signal = HdrSignal.from(hlg, hlgEdge)
        assertEquals(18, signal.transfer)
        assertEquals(4, signal.restore(hlgEdge).size)
        assertThrows(IllegalArgumentException::class.java) { signal.restore(edge) }
        assertThrows(IllegalArgumentException::class.java) { signal.checkSource(listOf(cll)) }
    }

    @Test fun hlgAlternativeTransferMustAgreeWithVuiAndSurviveTheSplice() {
        val hlgEdge = listOf(vps, hlg, pps, idr)
        val alternative = bytes("4e0193011280")
        val signal = HdrSignal.from(hlg, listOf(alternative, idr))
        val restored = signal.restore(hlgEdge)
        assertArrayEquals(alternative, restored[3])
        signal.checkSource(restored)
        for (bad in listOf(bytes("4e0193011080"), bytes("4e019302121280"), bytes("500193011280"))) {
            assertThrows(IllegalArgumentException::class.java) { HdrSignal.from(hlg, listOf(bad, idr)) }
            assertThrows(IllegalArgumentException::class.java) { signal.restore(hlgEdge + bad) }
        }
    }

    @Test fun refusesTruncationProfileRangeColorAndNonIdrSplices() {
        val signal = HdrSignal.from(pq, source)
        fun changed(offset: Int, value: Int) = pq.clone().apply { this[offset] = value.toByte() }
        for (bad in listOf(
            pq.copyOf(30), changed(3, 1), changed(20, 6), changed(23, 0x26),
            changed(30, 0x5b), changed(31, 0x04), changed(31, 0x80), changed(33, 5)
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                signal.restore(listOf(vps, bad, pps, idr))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            signal.restore(listOf(vps, pq, pps, bytes("0201af")))
        }
    }

    @Test fun rejectsDynamicMetadataAtAnyFrameAndConflictingOrMalformedSei() {
        val signal = HdrSignal.from(pq, source)
        signal.checkSource(listOf(bytes("0201af")))
        assertThrows(IllegalArgumentException::class.java) { signal.checkSource(edge) }
        assertThrows(IllegalArgumentException::class.java) { HdrSignal.from(pq, edge) }
        assertThrows(IllegalArgumentException::class.java) { HdrSignal.from(pq, source - cll) }
        for (bad in listOf(bytes("4e010401b580"), bytes("50010401b580"), bytes("7c0180"),
            bytes("4e01900403e8019180"), bytes("4e0190040380"), bytes("4e01ff80"))) {
            assertThrows(IllegalArgumentException::class.java) { signal.checkSource(listOf(bad)) }
            assertThrows(IllegalArgumentException::class.java) {
                signal.restore(listOf(vps, pq, pps, bad, idr))
            }
        }
    }

    @Test fun parsesMultipleMessagesWithoutCopyingUnregisteredUserData() {
        val user = bytes("051000112233445566778899aabbccddeeff")
        val packed = bytes("4e01") + user + cll.copyOfRange(2, cll.size)
        val signal = HdrSignal.from(pq, listOf(vps, pq, pps, packed, mastering, idr))
        assertArrayEquals(cll, signal.restore(edge)[3])
        val conflicting = bytes("4e01900403e80190900403e8019180")
        assertThrows(IllegalArgumentException::class.java) {
            HdrSignal.from(pq, listOf(vps, pq, pps, conflicting, mastering, idr))
        }
    }
}
