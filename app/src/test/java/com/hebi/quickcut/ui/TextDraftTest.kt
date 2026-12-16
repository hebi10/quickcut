package com.hebi.quickcut.ui

import com.hebi.quickcut.editor.TextLayer
import com.hebi.quickcut.editor.TextLayerAlignment
import com.hebi.quickcut.editor.TextLayerColor
import com.hebi.quickcut.editor.VideoClip
import org.junit.Assert.*
import org.junit.Test

class TextDraftTest {
    private val clip = VideoClip(3L, "content://video/3", 6_000L).withRangeUs(123_456L, 5_876_543L)
    private val title = TextLayer(7L, "제목", 500L, 1_500L, .35f, .45f, 140,
        TextLayerColor.YELLOW, TextLayerAlignment.END, true)

    @Test fun rotationRetainsStylesBlankNewLayersAndRemovalOfTheLastLayer() {
        val layers = listOf(title, TextLayer(8L, "", 0L, 200L))
        assertEquals(layers, clip.restoreTextDraft(clip.saveTextDraft(layers)))
        val edited = clip.copy(textLayers = listOf(title))
        assertEquals(emptyList<TextLayer>(), edited.restoreTextDraft(edited.saveTextDraft(emptyList())))
    }

    @Test fun draftsCannotBeReusedForAnotherVideoOrPreciseRange() {
        val values = clip.saveTextDraft(listOf(title))
        assertNull(clip.copy(uri = "other").restoreTextDraft(values))
        assertNull(clip.copy(id = 4L).restoreTextDraft(values))
        assertNull(clip.withRangeUs(123_457L, clip.endUs).restoreTextDraft(values))
        assertNull(clip.restoreTextDraft(values.dropLast(1)))
        assertNull(clip.restoreTextDraft(values.dropLast(1) + "invalid"))
    }

    @Test fun invalidOrUnappliedTimingMustNotCommitOldTimes() {
        assertTrue(title.matchesTimingInput("0,50", "1.500"))
        assertFalse(title.matchesTimingInput("", "1.5"))
        assertFalse(title.matchesTimingInput("0.5", "1.25"))
        assertFalse(title.matchesTimingInput("0.7", "1.5"))
    }
}
