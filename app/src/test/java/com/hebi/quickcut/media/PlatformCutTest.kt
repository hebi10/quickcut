package com.hebi.quickcut.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformCutTest {
    @Test fun rejectMissingShiftedAndColorSwappedPictures() {
        val source = intArrayOf(0xff0011, 0x00ff11)
        assertFalse(PlatformCut.comparablePictures(intArrayOf(), intArrayOf()))
        assertFalse(PlatformCut.comparablePictures(source, intArrayOf(0xff0011)))
        assertFalse(PlatformCut.comparablePictures(source, source.reversedArray()))
        assertFalse(PlatformCut.comparablePictures(source, intArrayOf(0x1100ff, 0x11ff00)))
        assertTrue(PlatformCut.comparablePictures(source, intArrayOf(0xfa0613, 0x09f91a)))
    }

    @Test fun meanChannelErrorMustBeBelowTen() {
        assertTrue(PlatformCut.comparablePictures(intArrayOf(0), intArrayOf(0x090909)))
        assertFalse(PlatformCut.comparablePictures(intArrayOf(0), intArrayOf(0x0a0a0a)))
    }
}
