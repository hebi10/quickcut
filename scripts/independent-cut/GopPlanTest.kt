package com.hebi.quickcut.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class GopPlanTest {
    private val plan = GopPlan(listOf(0, 60, 120, 180, 240, 300))

    @Test fun aClosedDecodePrefixCanEndBetweenKeyframesButCannotStartThere() {
        val ends = java.util.BitSet().apply { set(261) }
        val checked = GopPlan(plan.boundaries, ends)
        assertEquals(GopPlan.Segment(240, 261, true), checked.segments(21, 261).last())
        assertEquals(GopPlan.Segment(240, 260, false), checked.segments(21, 260).last())
        assertEquals(GopPlan.Segment(241, 261, false), checked.segments(241, 261).single())
    }

    @Test fun onlyCompleteGroupsAreCopied() {
        assertEquals(
            listOf(
                GopPlan.Segment(21, 60, false),
                GopPlan.Segment(60, 120, true),
                GopPlan.Segment(120, 180, true),
                GopPlan.Segment(180, 240, true),
                GopPlan.Segment(240, 261, false),
            ),
            plan.segments(21, 261),
        )
        assertEquals(60 until 240, plan.recommend(21, 261))
        assertEquals(0 until 300, plan.recommend(0, 300))
        assertEquals(240 until 300, plan.recommend(181, 300))
        assertNull(plan.recommend(21, 111))
    }

    @Test fun multipleClipsKeepOrderOverlapAndRepetitionsOrDeclineTogether() {
        val clips = listOf(141 until 261, 1 until 181, 141 until 261, 60 until 180)
        assertEquals(
            listOf(180 until 240, 60 until 180, 180 until 240, 60 until 180),
            plan.recommend(clips),
        )
        assertNull(plan.recommend(listOf(21 until 111, 141 until 261)))
        assertNull(plan.recommend(listOf(0 until 60, 60 until 61)))
    }

    @Test fun rejectsInvalidIndexesAndEmptyOrOutOfBoundsSelections() {
        for (bad in listOf(emptyList(), listOf(0), listOf(1, 2), listOf(0, 0),
            listOf(0, -1), listOf(0, 60, 59), listOf(0, 60, 60))) {
            assertThrows(IllegalArgumentException::class.java) { GopPlan(bad) }
        }
        for ((start, end) in listOf(-1 to 40, 30 to 30, 110 to 1, 0 to 301)) {
            assertThrows(IllegalArgumentException::class.java) { plan.segments(start, end) }
            assertThrows(IllegalArgumentException::class.java) { plan.recommend(start, end) }
        }
        assertThrows(IllegalArgumentException::class.java) { plan.recommend(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { plan.recommend(listOf(0..Int.MAX_VALUE)) }
        assertThrows(IllegalArgumentException::class.java) { plan.recommend(listOf(1..2, 9..7)) }
    }

    @Test fun everyPartitionAndEveryNonemptySelectionUpToEightFrames() {
        for (size in 1..8) {
            for (mask in 0 until (1 shl (size - 1))) {
                val keys = listOf(0) + (1 until size).filter { mask and (1 shl (it - 1)) != 0 } + size
                val candidate = GopPlan(keys)
                for (start in 0 until size) for (end in start + 1..size) {
                    // Independent oracle: group each selected frame by the previous sync point.
                    val expected = (start until end).groupBy { frame -> keys.last { it <= frame } }
                        .map { (_, frames) ->
                            val left = frames.first()
                            val right = frames.last() + 1
                            GopPlan.Segment(left, right, left in keys && right in keys)
                        }
                    assertEquals(expected, candidate.segments(start, end))
                    val inside = keys.filter { it in start..end }
                    val longest = if (inside.size < 2) null else inside.first() until inside.last()
                    assertEquals(longest, candidate.recommend(start, end))
                }
            }
        }
    }
}
