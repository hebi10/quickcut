package com.hebi.quickcut.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EditTimelineTest {
    private val source = VideoClip(id = 1, uri = "content://clip", sourceDurationMs = 30_000)

    @Test fun trimUpdatesDurationWithoutChangingSource() {
        val result = EditTimeline(listOf(source)).updateRange(1, 1_000, 12_000)
        assertEquals(11_000L, result.totalDurationMs)
        assertEquals(30_000L, result.clips.first().sourceDurationMs)
    }

    @Test fun returningToDisplayedRangeKeepsExactTrimBoundaries() {
        val exact = source.withRangeUs(123_456L, 8_765_432L)
        val original = EditTimeline(listOf(exact))
        assertEquals(original, original.updateRange(exact.id, exact.startMs, exact.endMs))
    }

    @Test fun aSingleDragReframesFromItsStartAndPreservesOtherClips() {
        val clip = source.copy(
            audio = AudioAdjustment(fadeInMs = 3_000L),
            textLayers = listOf(TextLayer(10L, "제목", 5_000L, 6_000L)),
        )
        val other = source.copy(id = 2L)
        val original = EditTimeline(listOf(clip, other))
        val narrow = original.updateRange(1L, 0L, 2_000L)
        assertTrue(narrow.clips.first().textLayers.isEmpty())
        assertEquals(2_000L, narrow.clips.first().audio.fadeInMs)
        val final = narrow.toggleMute(2L).updateRange(1L, 1_000L, 8_000L, gestureStart = original)
        assertEquals(clip.audio, final.clips.first().audio)
        assertEquals(listOf(TextLayer(10L, "제목", 4_000L, 5_000L)), final.clips.first().textLayers)
        assertTrue(final.clips.last().muted)
        // A new edit after releasing the handle must not resurrect removed layers.
        assertTrue(narrow.updateRange(1L, 1_000L, 8_000L).clips.first().textLayers.isEmpty())
    }

    @Test fun splitProducesTwoContinuousClips() {
        val result = EditTimeline(listOf(source)).split(1, 10_000, newId = 2)
        assertEquals(2, result.clips.size)
        assertEquals(10_000L, result.clips[0].endMs)
        assertEquals(result.clips[0].endMs, result.clips[1].startMs)
        assertEquals(30_000L, result.totalDurationMs)
    }

    @Test fun splitRejectsEdge() {
        assertThrows(IllegalArgumentException::class.java) {
            EditTimeline(listOf(source)).split(1, 0, newId = 2)
        }
    }

    @Test fun moveChangesClipOrder() {
        val second = source.copy(id = 2)
        val result = EditTimeline(listOf(source, second)).move(1, 1)
        assertEquals(listOf(2L, 1L), result.clips.map { it.id })
    }

    @Test fun deleteCanProduceEmptyTimeline() {
        val result = EditTimeline(listOf(source)).delete(1)
        assertTrue(result.isEmpty)
        assertEquals(0, result.totalDurationMs)
    }

    @Test fun muteChangesOnlySelectedClip() {
        val second = source.copy(id = 2)
        val result = EditTimeline(listOf(source, second)).toggleMute(2)
        assertFalse(result.clips[0].muted)
        assertTrue(result.clips[1].muted)
    }

    @Test fun globalPositionMapsAcrossClips() {
        val second = source.copy(id = 2, startMs = 5_000, endMs = 15_000)
        val plan = EditTimeline(listOf(source, second))
        assertEquals(TimelinePosition(1, 3_000), plan.positionFor(33_000))
        assertEquals(TimelinePosition(1, 10_000), plan.positionFor(999_000))
    }

    @Test fun preciseClipOffsetsRoundOnlyAfterAccumulatingMicroseconds() {
        val clips = List(60) { source.copy(id = it.toLong()).withRangeUs(0L, 2_033_333L) }
        val timeline = EditTimeline(clips + source.copy(id = 60L, endMs = 1_000L))
        assertEquals(2_034L, timeline.startOf(1))
        assertEquals(4_067L, timeline.startOf(2))
        assertEquals(122_000L, timeline.startOf(60))
        assertEquals(123_000L, timeline.startOf(61))
        assertEquals(123_000L, timeline.totalDurationMs)
        assertEquals(TimelinePosition(1, 2_032L), timeline.positionFor(4_066L))
        assertEquals(TimelinePosition(2, 0L), timeline.positionFor(4_067L))
        assertEquals(TimelinePosition(60, 0L), timeline.positionFor(122_000L))
        assertEquals(TimelinePosition(60, 1_000L), timeline.positionFor(123_000L))

        val split = timeline.split(60L, 122_500L - timeline.startOf(60), newId = 61L)
        assertEquals(500_000L, split.clips.last().startUs)
        assertEquals(122_500L, split.startOf(61))
    }

    @Test fun trimRejectsInvalidRangeAndKeepsOriginal() {
        val original = EditTimeline(listOf(source))
        assertThrows(IllegalArgumentException::class.java) {
            original.updateRange(1, 30_000, 30_000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            original.updateRange(1, 3_000, 3_099)
        }
        assertEquals(30_000L, original.totalDurationMs)
    }

    @Test fun splitPreservesAudioAndMuteSettings() {
        val initial = source.copy(muted = true, hasAudio = false)
        val result = EditTimeline(listOf(initial)).split(1, 10_000, newId = 4)
        assertTrue(result.clips.all { it.muted && !it.hasAudio })
        assertEquals(30_000L, result.totalDurationMs)
        assertEquals(10_000L, result.clips[1].startMs)
    }

    @Test fun movingAtBoundaryDoesNotChangeOrdering() {
        val another = source.copy(id = 3)
        val original = EditTimeline(listOf(source, another))
        assertEquals(original, original.move(1, -1))
        assertEquals(original, original.move(3, 1))
    }

    @Test fun appendPreservesSequenceAndDuration() {
        val first = EditTimeline(listOf(source))
        val second = source.copy(id = 9, startMs = 5_000L, endMs = 9_000L)
        val result = first.append(listOf(second))
        assertEquals(listOf(1L, 9L), result.clips.map { it.id })
        assertEquals(34_000L, result.totalDurationMs)
        assertEquals(30_000L, first.totalDurationMs)
    }

    @Test fun splitRejectsExistingClipId() {
        assertThrows(IllegalArgumentException::class.java) {
            EditTimeline(listOf(source)).split(1, 10_000, newId = 1)
        }
    }

    @Test fun clipStartsTrackTrimReorderAndDeletionWithoutStaleOffsets() {
        val first = source.copy(endMs = 3_000L)
        val second = source.copy(id = 2L, startMs = 5_000L, endMs = 7_000L)
        val third = source.copy(id = 3L, endMs = 1_000L)
        val original = EditTimeline(listOf(first, second, third))
        assertEquals(listOf(0L, 3_000L, 5_000L, 6_000L), (0..3).map(original::startOf))

        val trimmed = original.updateRange(1L, 1_000L, 3_000L)
        assertEquals(listOf(0L, 2_000L, 4_000L, 5_000L), (0..3).map(trimmed::startOf))
        val moved = trimmed.move(3L, -2)
        assertEquals(listOf(0L, 1_000L, 3_000L, 5_000L), (0..3).map(moved::startOf))
        assertEquals(listOf(0L, 1_000L, 3_000L), (0..2).map(moved.delete(1L)::startOf))
        assertEquals(5_000L, original.startOf(2))
    }

    @Test fun repeatedClipStartLookupsDoNotRescanTheTimeline() {
        var clipReads = 0
        val clips = object : AbstractList<VideoClip>() {
            override val size = 1_000
            override fun get(index: Int): VideoClip {
                clipReads++
                return source.copy(id = index.toLong(), endMs = 1_000L)
            }
        }
        val timeline = EditTimeline(clips)
        assertEquals(999_000L, timeline.startOf(999))
        val initialReads = clipReads
        repeat(10) {
            assertEquals(500_000L, timeline.startOf(500))
            assertEquals(999_000L, timeline.startOf(999))
        }
        assertEquals("Playback must reuse computed clip offsets", initialReads, clipReads)
    }

    @Test fun timecodeIsStable() {
        assertEquals("01:23.4", formatTime(83_400))
        assertEquals("01:01:01.0", formatTime(3_661_000))
    }
}
