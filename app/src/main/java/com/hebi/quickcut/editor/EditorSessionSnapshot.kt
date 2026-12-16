package com.hebi.quickcut.editor

data class EditorSessionSnapshot(
    val timeline: EditTimeline,
    val selectedId: Long?,
    val playPositionMs: Long,
    val quickMode: Boolean,
    val projectId: String? = null,
) {
    internal fun needsReplacementConfirmation(loadProject: (String) -> EditorSessionSnapshot?): Boolean {
        val owner = projectId ?: return true
        // Selection and playback position can change without changing the edited video.
        return try {
            loadProject(owner)?.timeline != timeline
        } catch (_: Exception) {
            true
        }
    }
}
