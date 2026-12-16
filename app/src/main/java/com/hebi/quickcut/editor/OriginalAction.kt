package com.hebi.quickcut.editor

/**
 * Explicit per-export choice. KEEP is the safe default and is never inferred from a template.
 */
enum class OriginalAction {
    KEEP,
    TRASH,
    DELETE,
}

enum class OriginalActionStatus {
    NONE,
    READY,
    CONFIRMING,
    SYSTEM_PROMPT,
    COMPLETED,
    SKIPPED,
    UNSUPPORTED,
}

/** Sources actually referenced by the successfully exported timeline; each original occurs once. */
fun uniqueExportSources(timeline: EditTimeline): List<String> =
    timeline.clips.map { it.uri }.distinct()

/** Recheck the complete set on every attempt, even after a declined system prompt. */
internal fun verifiedOutputUris(
    copies: List<SingleExportSnapshot>,
    inspect: (SingleExportSnapshot) -> SingleExportOutputState,
): Set<String> {
    val message = "모든 저장본을 확인할 수 없어 원본을 유지했습니다."
    val uris = copies.mapNotNull { it.outputUri }.toSet()
    check(uris.isNotEmpty() && uris.size == copies.size) { message }
    check(copies.all { inspect(it) == SingleExportOutputState.VERIFIED }) { message }
    return uris
}
