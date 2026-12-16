package com.hebi.quickcut.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineFrameTimesTest {
    @Test fun sampleCentersAreRelativeToTheRetainedInterval() {
        assertEquals(listOf(3_000L, 5_000L), timelineFrameTimes(2_000L, 6_000L, 190.dp))
    }

    @Test fun maximumZoomBoundsDecodingAndKeepsSamplesInsideTheClip() {
        val samples = timelineFrameTimes(7_230L, 25_230L, 3_200.dp)
        assertEquals(6, samples.size)
        assertTrue(samples.all { it in 7_230L until 25_230L })
        assertTrue(samples.zipWithNext().all { (first, next) -> first < next })
    }

    @Test fun minimumDurationClipNeedsOnlyItsMidpointEvenWhenZoomedIn() {
        assertEquals(listOf(9_600L), timelineFrameTimes(9_550L, 9_650L, 3_200.dp))
    }
}
