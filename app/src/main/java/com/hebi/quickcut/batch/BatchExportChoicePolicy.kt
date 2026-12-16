package com.hebi.quickcut.batch

import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.media.ExportMode
import com.hebi.quickcut.media.FastCutSuggestion

enum class BatchExportChoice { EXACT, RECOMMENDED, SKIP }

/** One analysis result, including files that cannot currently be exported. */
data class BatchReviewedFile(
    val uri: String,
    val displayName: String,
    val requested: EditTimeline?,
    val suggestion: FastCutSuggestion? = null,
    val fastAvailable: Boolean = false,
    val unavailableReason: String? = null,
    val explanation: String? = null,
    val reencodeRequired: Boolean = false,
    val exactUnavailableReason: String? = null,
) {
    val canSaveExact: Boolean get() = requested != null && exactUnavailableReason == null
    val canRecommend: Boolean get() = !reencodeRequired && requested != null &&
        requested.clips.isNotEmpty() && requested.clips.all { it.uri == uri } &&
        suggestion?.applyTo(requested) != null
}

/** A resolved choice keeps the exact reviewed timeline, including sub-millisecond ranges. */
data class BatchReviewedExport(
    val uri: String,
    val choice: BatchExportChoice,
    val requested: EditTimeline?,
    val timeline: EditTimeline?,
    val exportMode: ExportMode?,
    val skipReason: String? = null,
) {
    fun timelineFor(current: EditTimeline): EditTimeline? = timeline.takeIf { current == requested }
}

object BatchExportChoicePolicy {
    fun defaults(files: List<BatchReviewedFile>): Map<String, BatchExportChoice> =
        files.associate { file -> file.uri to when {
            file.canRecommend -> BatchExportChoice.RECOMMENDED
            file.canSaveExact -> BatchExportChoice.EXACT
            else -> BatchExportChoice.SKIP
        } }

    fun fastChoices(files: List<BatchReviewedFile>): Map<String, BatchExportChoice> =
        shortcutChoices(files, ExportMode.FAST_ONLY, adjustStarts = true)

    fun shortcutChoices(
        files: List<BatchReviewedFile>,
        exportMode: ExportMode,
        adjustStarts: Boolean = false,
    ): Map<String, BatchExportChoice> = files.associate { file ->
        file.uri to when {
            file.requested == null -> BatchExportChoice.SKIP
            file.canSaveExact && (exportMode == ExportMode.ALLOW_REENCODE ||
                (file.fastAvailable && !file.reencodeRequired)) -> BatchExportChoice.EXACT
            adjustStarts && file.canRecommend -> BatchExportChoice.RECOMMENDED
            else -> BatchExportChoice.SKIP
        }
    }

    /** A missing/foreign entry or unsupported choice rejects the entire review. */
    fun resolve(
        files: List<BatchReviewedFile>,
        choices: Map<String, BatchExportChoice>,
    ): List<BatchReviewedExport>? {
        val uris = files.map { it.uri }.toSet()
        if (uris.size != files.size || choices.keys != uris) return null
        return files.map { file ->
            val choice = choices.getValue(file.uri)
            val requested = file.requested
            if (requested != null && (requested.isEmpty || requested.clips.any { it.uri != file.uri })) return null
            when (choice) {
                BatchExportChoice.EXACT -> {
                    if (!file.canSaveExact || requested == null) return null
                    BatchReviewedExport(file.uri, choice, requested, requested, ExportMode.ALLOW_REENCODE)
                }
                BatchExportChoice.RECOMMENDED -> {
                    if (!file.canRecommend) return null
                    BatchReviewedExport(file.uri, choice, requested,
                        file.suggestion!!.adjusted, ExportMode.FAST_ONLY)
                }
                BatchExportChoice.SKIP -> BatchReviewedExport(file.uri, choice, requested, null, null,
                    file.unavailableReason ?: file.exactUnavailableReason ?: "사용자가 제외한 영상입니다.")
            }
        }
    }
}
