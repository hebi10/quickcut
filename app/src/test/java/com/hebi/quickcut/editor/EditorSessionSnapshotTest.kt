package com.hebi.quickcut.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSessionSnapshotTest {
    private val clip = VideoClip(1L, "clip", 5_000L)
    private val draft = EditorSessionSnapshot(EditTimeline(listOf(clip)), 1L, 300L, false)

    @Test fun unnamedDraftNeverUsesTheLastSelectedProjectAsItsBackup() {
        assertTrue(draft.needsReplacementConfirmation { error("No project owns this draft") })
    }

    @Test fun savedCopyProtectsEditsEvenIfThePlayheadOrSelectionChanged() {
        val active = draft.copy(projectId = "A", selectedId = null, playPositionMs = 400L)
        assertFalse(active.needsReplacementConfirmation { id ->
            assertEquals("A", id)
            draft
        })
    }

    @Test fun namedDraftWithNewEditsNeedsConfirmationEvenForTheSameProject() {
        val edited = draft.copy(projectId = "A", timeline = draft.timeline.toggleMute(1L))
        assertTrue(edited.needsReplacementConfirmation { draft })
    }

    @Test fun missingOrUnreadableBackupCannotBeAssumedToContainTheDraft() {
        val active = draft.copy(projectId = "A")
        assertTrue(active.needsReplacementConfirmation { null })
        assertTrue(active.needsReplacementConfirmation { throw java.io.IOException() })
    }
}
