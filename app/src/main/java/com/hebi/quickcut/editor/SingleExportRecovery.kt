package com.hebi.quickcut.editor

data class SingleExportSnapshot(
    val outputUri: String?,
    val expectedDurationMs: Long,
    val expectedAudio: Boolean,
    val expectedDateMs: Long? = null,
    val expectedDurationUs: Long = Math.multiplyExact(expectedDurationMs, 1_000L),
) {
    init {
        require(outputUri == null || outputUri.isNotBlank())
        require(expectedDurationMs >= 100L)
        require(expectedDurationUs >= 100_000L && expectedDurationMs == expectedDurationUs / 1_000L +
            if (expectedDurationUs % 1_000L == 0L) 0L else 1L)
        require(expectedDateMs == null || expectedDateMs > 0L)
    }
}

interface SingleExportJournal {
    fun load(): SingleExportSnapshot?
    fun save(snapshot: SingleExportSnapshot)
    fun clear()
}

enum class SingleExportOutputState { ABSENT, OWNED_PENDING, VERIFIED, UNCERTAIN }

interface SingleExportOutputAccess {
    fun inspect(snapshot: SingleExportSnapshot): SingleExportOutputState
    /** Must verify ownership again and confirm removal; otherwise throw. */
    fun removePending(snapshot: SingleExportSnapshot)
}

sealed interface SingleExportRecoveryResult {
    data object NothingToRecover : SingleExportRecoveryResult
    data object RetryAllowed : SingleExportRecoveryResult
    data class Published(val snapshot: SingleExportSnapshot) : SingleExportRecoveryResult
    data class Blocked(val message: String) : SingleExportRecoveryResult
}

class SingleExportRecovery(
    private val journal: SingleExportJournal,
    private val output: SingleExportOutputAccess,
) {
    fun recover(active: SingleExportSnapshot? = null): SingleExportRecoveryResult = try {
        recoverKnownRecord(journal.load(), active)
    } catch (_: Exception) {
        SingleExportRecoveryResult.Blocked(
            "이전 저장 확인 또는 미완성 파일 정리를 완료하지 못했습니다. 저장 공간과 파일 접근을 확인한 뒤 다시 확인해 주세요.",
        )
    }

    private fun recoverKnownRecord(
        saved: SingleExportSnapshot?,
        active: SingleExportSnapshot?,
    ): SingleExportRecoveryResult {
        // Never replace an unreadable journal or a different export. A fallback
        // may replace its first URI only after that first row is confirmed gone.
        if (saved != null && active != null) {
            check(saved.copy(outputUri = active.outputUri) == active)
            if (active.outputUri != null && saved.outputUri != null && saved.outputUri != active.outputUri) {
                check(output.inspect(saved) == SingleExportOutputState.ABSENT)
            }
        }
        val snapshot = active?.takeIf { it.outputUri != null } ?: saved
            ?: return SingleExportRecoveryResult.NothingToRecover
        // On ENOSPC, clearing a known pending row must not depend on another write.
        val state = try {
            val found = if (snapshot.outputUri == null) SingleExportOutputState.ABSENT else output.inspect(snapshot)
            if (found == SingleExportOutputState.OWNED_PENDING) output.removePending(snapshot)
            found
        } catch (error: Exception) {
            if (snapshot != saved) journal.save(snapshot)
            throw error
        }
        if (state == SingleExportOutputState.ABSENT || state == SingleExportOutputState.OWNED_PENDING) {
            if (saved != null) journal.clear()
            return SingleExportRecoveryResult.RetryAllowed
        }
        if (snapshot != saved) journal.save(snapshot)
        return if (state == SingleExportOutputState.VERIFIED) SingleExportRecoveryResult.Published(snapshot)
        else SingleExportRecoveryResult.Blocked(
            "이전 저장 파일의 접근 권한이나 소유자를 확인할 수 없습니다. 파일 접근을 확인한 뒤 다시 확인해 주세요.",
        )
    }
}
