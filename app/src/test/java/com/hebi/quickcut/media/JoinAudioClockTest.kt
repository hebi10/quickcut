package com.hebi.quickcut.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JoinAudioClockTest {
    @Test fun frameAlignedAudioKeepsEachJoinOnTheSameClock() {
        val clock = JoinAudioClock(48_000)
        assertTrue(clock.matches(0, 0))
        assertTrue(clock.matches(374, 7_978_666))
        assertTrue(clock.matches(375, 8_000_000))
        assertTrue(clock.matches(750, 16_000_000))
        assertTrue(JoinAudioClock(44_100).matches(441, 10_240_000))
    }

    @Test fun offsetDroppedPacketAndCumulativeRoundingAreRejected() {
        val clock = JoinAudioClock(48_000)
        assertFalse(clock.matches(0, 21_000))
        assertFalse(clock.matches(374, 7_957_333))
        assertFalse(clock.matches(375, 8_021_000))
        assertFalse(clock.matches(750, 16_002_000))
    }
}
