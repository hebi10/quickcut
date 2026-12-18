package com.hebi.quickcut.editor

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hebi.quickcut.export.DamagedJournal
import com.hebi.quickcut.export.ExportWorkMonitor
import com.hebi.quickcut.settings.QuickTrimSettings
import com.hebi.quickcut.settings.QuickCutSettings
import com.hebi.quickcut.media.MediaReader
import com.hebi.quickcut.media.VideoExporter
import com.hebi.quickcut.media.SaveDateMode
import com.hebi.quickcut.media.ExportAssessment
import com.hebi.quickcut.media.ExportInputPreflight
import com.hebi.quickcut.media.ExportMode
import com.hebi.quickcut.media.ExportPlanner
import com.hebi.quickcut.media.ExportSpaceItem
import com.hebi.quickcut.media.ExportStorage
import com.hebi.quickcut.media.ExportQualityInspector
import com.hebi.quickcut.media.FastCutSuggestion
import com.hebi.quickcut.media.ExportQualitySettings
import com.hebi.quickcut.media.ExportReport
import com.hebi.quickcut.media.MediaOperationDiagnostics
import com.hebi.quickcut.media.ExportStage
import com.hebi.quickcut.media.ExportDiagnostics
import com.hebi.quickcut.media.ReencodeRequiredException
import com.hebi.quickcut.media.OriginalMediaDates
import com.hebi.quickcut.media.OutputCleanupException
import com.hebi.quickcut.media.exportFailureMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class QuickCutPage {
    PICKER, IMPORTING, EDITOR, EXPORTING, COMPLETED,
}

internal enum class TrimInputEdge { START, END }

internal sealed interface PickerOpenRequest {
    class Project(val id: String) : PickerOpenRequest
    class Videos(val uris: List<Uri>, val quickDefaults: QuickTrimSettings? = null) : PickerOpenRequest
}

internal data class EditorExportReview(
    val assessment: ExportAssessment,
    val timeline: EditTimeline,
    val originalAction: OriginalAction,
    val dateMode: SaveDateMode,
    val outputQuality: ExportQualitySettings = ExportQualitySettings(),
    val retryingFastExport: Boolean = false,
    val autoStart: Boolean = false,
    val autoSuggestion: FastCutSuggestion? = null,
    val suggestionSpace: Map<FastCutSuggestion, ExportSpaceItem> = emptyMap(),
)

private const val PROJECT_INDEX_PROTECTED =
    "프로젝트 목록을 읽지 못했습니다. 기존 기록은 유지되며 목록 확인 전에는 저장·삭제하지 않습니다."
private const val SESSION_RECORD_PROTECTED =
    "이전 편집 기록을 읽지 못했습니다. 기존 데이터를 보호하기 위해 새 편집을 중단했습니다. " +
        "다시 시도하거나 기록 삭제를 직접 확인해 주세요."

class EditorViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = QuickCutSettings(application)
    private val sessionStore = EditorSessionStore(application)
    private val initialSessionRead = runCatching { sessionStore.load() }
    private val projectStore = ProjectStore(application)
    private val initialProjectList = runCatching { projectStore.list() }
    var savedProjects by mutableStateOf(initialProjectList.getOrDefault(emptyList()))
        private set
    // A previously selected project is not proof of ownership of a recovery snapshot.
    var activeProjectId by mutableStateOf<String?>(null)
        private set

    fun refreshProjects() {
        runCatching { projectStore.list() }.onSuccess {
            savedProjects = it
        }.onFailure {
            reportError(PROJECT_INDEX_PROTECTED)
        }
    }

    fun saveCurrentProject(title: String): String? {
        if (page != QuickCutPage.EDITOR || timeline.isEmpty) return "저장할 편집 내용이 없습니다."
        val saved = try {
            projectStore.save(snapshotSession(), title, activeProjectId)
        } catch (error: Exception) {
            return error.localizedMessage ?: "프로젝트를 저장하지 못했습니다."
        }
        activeProjectId = saved.id
        saveSessionOnStop()
        val selection = runCatching { projectStore.setActiveId(saved.id) }
        refreshProjects()
        if (selection.isFailure) {
            reportError("프로젝트는 저장했지만 마지막 선택 상태를 기록하지 못했습니다.")
        }
        return null
    }

    internal var pendingDraftReplacement by mutableStateOf<PickerOpenRequest?>(null)
        private set

    internal fun requestOpenFromPicker(context: Context, request: PickerOpenRequest) {
        if (page != QuickCutPage.PICKER || isRecoveringExport || hasUnresolvedExport ||
            pendingDraftReplacement != null) return
        val draft = try {
            sessionStore.load()
        } catch (_: EditorSessionReadException) {
            unreadableSession = true
            hasRestorableSession = true
            restoreRecoveryNotice = SESSION_RECORD_PROTECTED
            return
        }
        if (draft?.needsReplacementConfirmation(projectStore::load) == true) {
            pendingDraftReplacement = request
            return
        }
        openFromPicker(context, request)
    }

    internal fun dismissDraftReplacement() { pendingDraftReplacement = null }

    internal fun confirmDraftReplacement(context: Context, request: PickerOpenRequest) {
        if (pendingDraftReplacement !== request) return
        pendingDraftReplacement = null
        openFromPicker(context, request)
    }

    private fun openFromPicker(context: Context, request: PickerOpenRequest) {
        if (page != QuickCutPage.PICKER || isRecoveringExport || hasUnresolvedExport) return
        // Do not clear the recovery record. Only a successful load may replace it.
        when (request) {
            is PickerOpenRequest.Project -> openProject(context, request.id)
            is PickerOpenRequest.Videos -> {
                changeQuickMode(request.quickDefaults != null)
                importVideos(context, request.uris, quickDefaults = request.quickDefaults)
            }
        }
    }

    fun openProject(context: Context, id: String) {
        if (unreadableSession) {
            restoreRecoveryNotice = SESSION_RECORD_PROTECTED
            return
        }
        if (page != QuickCutPage.PICKER || isRecoveringExport || hasUnresolvedExport) return
        val snapshot = try {
            projectStore.load(id)
        } catch (error: Exception) {
            reportError(error.localizedMessage ?: "프로젝트 기록을 읽지 못했습니다. 기존 데이터는 유지됩니다.")
            return
        }
        if (snapshot == null) {
            reportError("프로젝트를 불러올 수 없습니다.")
            return
        }
        pendingProjectId = id
        loadSavedSession(context, snapshot.copy(projectId = id))
    }

    fun deleteProject(id: String): String? {
        val status = try {
            projectStore.delete(id)
        } catch (error: Exception) {
            return error.localizedMessage ?: "프로젝트를 삭제하지 못했습니다. 기존 기록은 유지됩니다."
        }
        if (activeProjectId == id) activeProjectId = null
        refreshProjects()
        if (status == ProjectDeleteStatus.CLEANUP_PENDING) {
            reportError("프로젝트 목록에서는 삭제했지만 편집 기록을 완전히 정리하지 못했습니다. 저장 공간을 확인해 주세요.")
        }
        return null
    }

    private val exportStore = SingleExportStore(application)
    private var sessionSaveJob: Job? = null
    var isRecoveringExport by mutableStateOf(exportStore.hasRecord())
        private set
    var hasUnresolvedExport by mutableStateOf(isRecoveringExport)
        private set
    var exportRecoveryNotice by mutableStateOf<String?>(null)
        private set
    var canSetAsideFirstWrite by mutableStateOf(false)
        private set
    internal var damagedJournal by mutableStateOf<DamagedJournal?>(null)
        private set
    var isTrimInputValid by mutableStateOf(true)
        private set
    val canStartExport: Boolean
        get() = isTrimInputValid && !timeline.isEmpty && page == QuickCutPage.EDITOR &&
            !isRecoveringExport && !hasUnresolvedExport && !ExportWorkMonitor.isRunning

    fun setTrimInputValidity(valid: Boolean) { isTrimInputValid = valid }

    var quickMode by mutableStateOf(false)
        private set
    var unreadableSession by mutableStateOf(initialSessionRead.isFailure)
        private set
    var hasRestorableSession by mutableStateOf(
        initialSessionRead.isFailure || initialSessionRead.getOrNull() != null
    )
        private set
    var needsReencodeConsent by mutableStateOf(false)
        private set

    private fun snapshotSession() = EditorSessionSnapshot(
        timeline = timeline,
        selectedId = selectedId,
        playPositionMs = playPositionMs,
        quickMode = quickMode,
        projectId = activeProjectId,
    )

    // A valid prefix of a time (e.g. 1 while typing 1.9) is only a preview.
    // Until the edit is committed, recovery must retain the original captions and fades.
    private fun recoverySnapshot(): EditorSessionSnapshot {
        val baseline = activeTrim?.takeIf { timeEntryEdge != null } ?: return snapshotSession()
        return EditorSessionSnapshot(baseline.timeline, baseline.selectedId, baseline.playPositionMs,
            quickMode, activeProjectId)
    }

    private fun markSessionWriteFailure(error: Throwable) {
        if (error is EditorSessionReadException) {
            unreadableSession = true
            hasRestorableSession = true
            restoreRecoveryNotice = SESSION_RECORD_PROTECTED
        }
        reportError(error.localizedMessage ?: "편집 내용을 기록하지 못했습니다.")
    }

    private fun saveSessionSoon() {
        sessionSaveJob?.cancel()
        if (isRecoveringExport || hasUnresolvedExport || unreadableSession) return
        if (timeline.isEmpty) {
            runCatching { sessionStore.clear() }.onSuccess { hasRestorableSession = false }
                .onFailure(::markSessionWriteFailure)
            return
        }
        val snapshot = recoverySnapshot()
        sessionSaveJob = viewModelScope.launch {
            delay(300L)
            runCatching { sessionStore.save(snapshot) }.onSuccess { hasRestorableSession = true }
                .onFailure(::markSessionWriteFailure)
        }
    }

    fun saveSessionOnStop() {
        if (page != QuickCutPage.EDITOR || timeline.isEmpty || isRecoveringExport ||
            hasUnresolvedExport || unreadableSession) return
        sessionSaveJob?.cancel()
        runCatching { sessionStore.save(recoverySnapshot()) }.onSuccess { hasRestorableSession = true }
            .onFailure(::markSessionWriteFailure)
    }

    fun changeQuickMode(enabled: Boolean) {
        quickMode = enabled
        isTrimInputValid = true
        if (page == QuickCutPage.EDITOR) saveSessionSoon()
    }

    var restoreRecoveryNotice by mutableStateOf<String?>(
        if (unreadableSession) SESSION_RECORD_PROTECTED else null
    )
        private set
    var hasSourceReconnect by mutableStateOf(false)
        private set
    private var reconnectSourceUri: String? = null
    private var pendingProjectId: String? = null
    private val loadGeneration = EditorLoadGeneration()
    private var importJob: Job? = null
    private var pageBeforeImport = QuickCutPage.PICKER

    fun dismissRestoreNotice() {
        restoreRecoveryNotice = null
        pendingProjectId = null
        reconnectSourceUri = null
        hasSourceReconnect = false
    }

    fun retryRestore(context: Context) {
        val id = pendingProjectId
        if (id != null) openProject(context, id) else restoreSavedSession(context)
    }

    fun restoreSavedSession(context: Context) {
        if (page != QuickCutPage.PICKER || isRecoveringExport || hasUnresolvedExport) return
        pendingProjectId = null
        val old = try {
            sessionStore.load()
        } catch (_: EditorSessionReadException) {
            unreadableSession = true
            hasRestorableSession = true
            restoreRecoveryNotice = SESSION_RECORD_PROTECTED
            return
        } ?: run {
            unreadableSession = false
            hasRestorableSession = false
            hasSourceReconnect = false
            reconnectSourceUri = null
            restoreRecoveryNotice = "복원 가능한 편집 내용이 없습니다."
            return
        }
        unreadableSession = false
        loadSavedSession(context, old)
    }

    fun resetUnreadableSession() {
        if (!unreadableSession || page != QuickCutPage.PICKER ||
            isRecoveringExport || hasUnresolvedExport) return
        runCatching { sessionStore.resetUnreadableRecord() }.onSuccess {
            unreadableSession = false
            hasRestorableSession = false
            hasSourceReconnect = false
            reconnectSourceUri = null
            restoreRecoveryNotice = null
            // The verified export may have left only in-memory completed state.
            // Discard it after the user has explicitly confirmed the reset.
            if (completedUri != null) discardEditing()
        }.onFailure {
            restoreRecoveryNotice = "편집 기록을 정리하지 못했습니다. 다시 확인해 주세요. 기존 기록은 유지됩니다."
        }
    }

    fun reconnectSavedSource(context: Context, replacement: Uri) {
        if (page != QuickCutPage.PICKER || isRecoveringExport || hasUnresolvedExport) return
        val source = reconnectSourceUri ?: return
        val old = try {
            val id = pendingProjectId
            if (id == null) sessionStore.load() else projectStore.load(id)?.copy(projectId = id)
        } catch (error: Exception) {
            reportError(error.localizedMessage ?: "편집 기록을 읽지 못했습니다.")
            return
        } ?: return
        loadSavedSession(context, old, source to replacement)
    }

    private fun loadSavedSession(
        context: Context,
        old: EditorSessionSnapshot,
        replacement: Pair<String, Uri>? = null,
    ) {
        val appContext = context.applicationContext
        val projectId = pendingProjectId
        if (replacement == null) {
            reconnectSourceUri = null
            hasSourceReconnect = false
        }
        val token = loadGeneration.begin()
        pageBeforeImport = QuickCutPage.PICKER
        page = QuickCutPage.IMPORTING
        val diagnostics = runCatching {
            MediaOperationDiagnostics.begin(appContext, ExportStage.RESTORING,
                old.timeline.clips.map { it.uri }.distinct().size)
        }.getOrNull()
        importJob = viewModelScope.launch {
            var outcome = "실패"
            var diagnosticError: Throwable? = null
            try {
                val (candidate, validationError) = withContext(Dispatchers.IO) {
                    val coroutine = currentCoroutineContext()
                    fun metadata(raw: String): SavedSourceMetadata {
                        coroutine.ensureActive()
                        val meta = MediaReader.metadata(appContext, Uri.parse(raw))
                        coroutine.ensureActive()
                        return SavedSourceMetadata(meta.durationMs, meta.hasAudio)
                    }
                    val candidate = if (replacement == null) old else {
                        val (source, uri) = replacement
                        val timeline = reconnectSavedTimeline(old.timeline, source, uri.toString(), metadata(uri.toString()))
                        coroutine.ensureActive()
                        persistReadPermission(context, uri)
                        old.copy(timeline = timeline)
                    }
                    val validationError = try {
                        validateSavedTimeline(candidate.timeline, ::metadata)
                        null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: SavedSourceUnavailableException) {
                        error
                    }
                    candidate to validationError
                }
                if (!loadGeneration.isCurrent(token)) return@launch
                // Commit only a validated replacement, retaining every edit attribute.
                // A second inaccessible source can then be reconnected independently.
                if (replacement != null) {
                    // A replacement that becomes unreadable, or conflicts with another
                    // clip already using that URI, must not overwrite the saved source.
                    if (validationError?.sourceUri == replacement.second.toString())
                        throw IllegalArgumentException("Replacement source validation failed", validationError)
                    if (projectId == null) {
                        sessionStore.save(candidate)
                    } else {
                        val project = projectStore.list().firstOrNull { it.id == projectId }
                            ?: error("프로젝트를 찾을 수 없습니다.")
                        projectStore.save(candidate, project.title, projectId)
                        refreshProjects()
                    }
                }
                if (validationError != null) throw validationError
                val owner = projectId ?: candidate.projectId?.takeIf { id -> savedProjects.any { it.id == id } }
                projectStore.setActiveId(owner)
                activeProjectId = owner
                applyRestoredSession(candidate)
                hasRestorableSession = true
                outcome = "완료"
            } catch (cancelled: CancellationException) {
                outcome = "취소"
                diagnosticError = cancelled
                throw cancelled
            } catch (error: Exception) {
                diagnosticError = error
                if (loadGeneration.isCurrent(token)) {
                    if (error is SavedSourceUnavailableException) reconnectSourceUri = error.sourceUri
                    hasSourceReconnect = reconnectSourceUri != null
                    page = QuickCutPage.PICKER
                    restoreRecoveryNotice = runCatching {
                        MediaOperationDiagnostics.message(ExportStage.RESTORING, error)
                    }.getOrDefault("이전 영상에 접근할 수 없습니다. 편집 내용은 유지됩니다. 다시 시도하거나 원본 영상을 다시 연결해 주세요.")
                }
            } finally {
                runCatching { diagnostics?.finish(outcome, diagnosticError) }
                if (loadGeneration.isCurrent(token)) importJob = null
            }
        }
    }

    private fun applyRestoredSession(snapshot: EditorSessionSnapshot) {
        isTrimInputValid = true
        timeline = snapshot.timeline
        selectedId = snapshot.selectedId?.takeIf { timeline.clipAt(it) != null }
            ?: timeline.clips.first().id
        playPositionMs = snapshot.playPositionMs.coerceIn(0L, timeline.totalDurationMs)
        quickMode = snapshot.quickMode && timeline.clips.size == 1
        nextId = timeline.clips.maxOf { it.id } + 1L
        history.clear()
        activeTrim = null
        updateHistoryButtons()
        dismissRestoreNotice()
        page = QuickCutPage.EDITOR
        saveSessionSoon()
    }

    private fun persistReadPermission(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Some providers grant only session-scoped access.
        } catch (_: IllegalArgumentException) {
            // Persistable access is not available from this provider.
        }
    }

    fun cancelImport() {
        if (page != QuickCutPage.IMPORTING) return
        // Fence first: a blocking provider can finish after the UI has moved on.
        loadGeneration.cancel()
        val cancelledJob = importJob
        importJob = null
        page = pageBeforeImport
        cancelledJob?.cancel()
    }

    var page by mutableStateOf(QuickCutPage.PICKER)
        private set
    var timeline by mutableStateOf(EditTimeline())
        private set
    var selectedId by mutableStateOf<Long?>(null)
        private set
    var playPositionMs by mutableLongStateOf(0L)
        private set
    var progressPercent by mutableStateOf<Int?>(null)
        private set
    var exportStage by mutableStateOf(com.hebi.quickcut.media.ExportStage.PREPARING)
        private set
    var isFinalizing by mutableStateOf(false)
        private set
    var requestedExportMode by mutableStateOf(ExportMode.FAST_ONLY)
        private set
    var completedUri by mutableStateOf<Uri?>(null)
        private set
    var completedExportReport by mutableStateOf<ExportReport?>(null)
        private set
    var exportDiagnostics by mutableStateOf(ExportDiagnostics())
        private set
    var errorMessage by mutableStateOf<String?>(
        if (initialProjectList.isFailure) PROJECT_INDEX_PROTECTED else null
    )
        private set
    var showExitConfirmation by mutableStateOf(false)
        private set
    var originalAction by mutableStateOf(OriginalAction.KEEP)
        private set
    var savedDateMode by mutableStateOf(SaveDateMode.CURRENT)
        private set
    var originalActionStatus by mutableStateOf(OriginalActionStatus.NONE)
        private set
    var originalsFromSavedTimeline by mutableStateOf<List<String>>(emptyList())
        private set
    internal var originalApprovalOutput: SingleExportSnapshot? = null
        private set

    private var nextId = 1L
    private var exportJob: Job? = null
    private var activeExportRecord: SingleExportSnapshot? = null
    private val history = EditHistory()
    private var timeEntryEdge by mutableStateOf<TrimInputEdge?>(null)
    private var activeTrim: EditCheckpoint? = null
        set(value) {
            field = value
            if (value == null) timeEntryEdge = null
        }
    internal val timeEntryChanged: Boolean
        get() = timeEntryEdge != null && activeTrim?.timeline != timeline

    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    init {
        if (hasUnresolvedExport) launchExportRecovery()
    }

    fun retryExportRecovery() {
        if (isRecoveringExport || exportJob != null || ExportWorkMonitor.isRunning || !hasUnresolvedExport) return
        launchExportRecovery()
    }

    fun setAsideFirstWrite() {
        if (!canSetAsideFirstWrite || !hasUnresolvedExport || activeExportRecord?.outputUri != null ||
            isRecoveringExport || exportJob != null || ExportWorkMonitor.isRunning) return
        launchExportRecovery(setAside = true)
    }

    internal fun archiveDamagedJournal(candidate: DamagedJournal) {
        if (candidate !== damagedJournal || !hasUnresolvedExport || activeExportRecord != null ||
            isRecoveringExport || exportJob != null || ExportWorkMonitor.isRunning) return
        launchExportRecovery(archive = candidate)
    }

    private fun launchExportRecovery(setAside: Boolean = false, archive: DamagedJournal? = null) {
        isRecoveringExport = true
        canSetAsideFirstWrite = false
        damagedJournal = null
        sessionSaveJob?.cancel()
        viewModelScope.launch {
            try {
                if (archive != null) {
                    val archived = withContext(Dispatchers.IO) {
                        runCatching { exportStore.archiveDamagedJournal(archive) }.isSuccess
                    }
                    if (!archived) {
                        exportRecoveryNotice = "기록이 변경되었거나 따로 보관할 수 없습니다. 다시 확인해 주세요."
                        return@launch
                    }
                }
                val preserved = setAside && withContext(Dispatchers.IO) {
                    runCatching { exportStore.setAsideFirstWrite() }.isSuccess
                }
                recoverExportRecord()
                if (archive != null && !hasUnresolvedExport) {
                    exportRecoveryNotice = "손상된 저장 기록을 따로 보관했습니다. 다시 저장하기 전에 갤러리에서 기존 결과를 확인해 주세요."
                }
                if (preserved && !hasUnresolvedExport && page != QuickCutPage.COMPLETED) {
                    exportRecoveryNotice = "중단된 첫 기록을 따로 보관했습니다. 원본과 편집 내용은 유지됩니다. 편집을 확인한 뒤 다시 저장해 주세요."
                }
            } finally {
                isRecoveringExport = false
            }
        }
    }

    private suspend fun recoverExportRecord(showSuccessNotice: Boolean = true) {
        val result = withContext(Dispatchers.IO) {
            SingleExportRecovery(exportStore, MediaStoreSingleExportAccess(getApplication())).recover(activeExportRecord)
        }
        when (result) {
            is SingleExportRecoveryResult.Published -> {
                originalAction = OriginalAction.KEEP
                originalsFromSavedTimeline = emptyList()
                originalActionStatus = OriginalActionStatus.NONE
                savedDateMode = if (result.snapshot.expectedDateMs != null) SaveDateMode.ORIGINAL else SaveDateMode.CURRENT
                finishExport(Uri.parse(requireNotNull(result.snapshot.outputUri)), emptyList())
                if (showSuccessNotice && !hasUnresolvedExport) exportRecoveryNotice =
                    "이전에 저장이 완료된 영상을 복구했습니다. 중복 저장하지 않았으며 복구된 출력의 원본은 처리하지 않습니다."
            }
            is SingleExportRecoveryResult.Blocked -> {
                hasUnresolvedExport = true
                canSetAsideFirstWrite = activeExportRecord?.outputUri == null &&
                    withContext(Dispatchers.IO) { exportStore.canSetAsideFirstWrite() }
                if (!canSetAsideFirstWrite && activeExportRecord == null) {
                    damagedJournal = withContext(Dispatchers.IO) { exportStore.damagedJournal() }
                }
                exportRecoveryNotice = result.message
            }
            SingleExportRecoveryResult.NothingToRecover, SingleExportRecoveryResult.RetryAllowed -> {
                activeExportRecord = null
                hasUnresolvedExport = false
                val sessionRead = runCatching { sessionStore.load() }
                unreadableSession = sessionRead.isFailure
                hasRestorableSession = sessionRead.isFailure || sessionRead.getOrNull() != null
                if (unreadableSession) restoreRecoveryNotice = SESSION_RECORD_PROTECTED
                if (showSuccessNotice && result == SingleExportRecoveryResult.RetryAllowed) exportRecoveryNotice =
                    "중단된 저장을 정리했습니다. 이전 편집 내용을 복원하거나 확인한 뒤 다시 저장해 주세요. 원본은 그대로 유지됩니다."
            }
        }
    }

    private fun checkpoint() = EditCheckpoint(timeline, selectedId, playPositionMs)

    private fun updateHistoryButtons() {
        canUndo = history.canUndo
        canRedo = history.canRedo
    }

    private fun finishActiveTrim() {
        val baseline = activeTrim ?: return
        activeTrim = null
        if (baseline.timeline != timeline) {
            history.record(baseline)
            updateHistoryButtons()
        }
    }

    fun beginTrim() {
        if (activeTrim == null && page == QuickCutPage.EDITOR) activeTrim = checkpoint()
    }

    internal fun beginTimeEntry(edge: TrimInputEdge) {
        if (timeEntryEdge == edge) return
        finishTimeEntry()
        beginTrim()
        if (activeTrim != null) timeEntryEdge = edge
    }

    internal fun finishTimeEntry() {
        if (timeEntryEdge != null) finishTrim()
    }

    fun finishTrim() {
        finishActiveTrim()
        saveSessionSoon()
    }

    private fun recordChange() {
        finishActiveTrim()
        history.record(checkpoint())
        updateHistoryButtons()
    }

    fun undo() {
        if (isRecoveringExport || hasUnresolvedExport) return
        finishActiveTrim()
        val previous = history.undo(checkpoint()) ?: return
        restoreCheckpoint(previous)
        updateHistoryButtons()
    }

    fun redo() {
        if (isRecoveringExport || hasUnresolvedExport) return
        finishActiveTrim()
        val next = history.redo(checkpoint()) ?: return
        restoreCheckpoint(next)
        updateHistoryButtons()
    }

    private fun restoreCheckpoint(restored: EditCheckpoint) {
        timeline = restored.timeline
        selectedId = restored.selectedId?.takeIf { timeline.clipAt(it) != null }
            ?: timeline.clips.firstOrNull()?.id
        playPositionMs = restored.playPositionMs.coerceIn(0L, timeline.totalDurationMs)
        page = QuickCutPage.EDITOR
        saveSessionSoon()
    }

    val selectedClip: VideoClip?
        get() = selectedId?.let(timeline::clipAt)

    val canSplitSelected: Boolean
        get() {
            val index = timeline.clips.indexOfFirst { it.id == selectedId }
            if (index < 0) return false
            val clip = timeline.clips[index]
            val offset = playPositionMs - timeline.startOf(index)
            return offset >= 100L && offset <= Long.MAX_VALUE / 1_000L &&
                clip.durationUs - offset * 1_000L >= 100_000L
        }

    fun importVideos(
        context: Context,
        uris: List<Uri>,
        append: Boolean = false,
        quickDefaults: QuickTrimSettings? = null,
    ) {
        if (unreadableSession) {
            restoreRecoveryNotice = SESSION_RECORD_PROTECTED
            return
        }
        if (uris.isEmpty() || page == QuickCutPage.EXPORTING || page == QuickCutPage.IMPORTING ||
            isRecoveringExport || hasUnresolvedExport) return
        val previousPage = if (page == QuickCutPage.EDITOR) QuickCutPage.EDITOR else QuickCutPage.PICKER
        val previousPosition = playPositionMs
        val appContext = context.applicationContext
        val token = loadGeneration.begin()
        pageBeforeImport = previousPage
        page = QuickCutPage.IMPORTING
        val diagnostics = runCatching {
            MediaOperationDiagnostics.begin(appContext, ExportStage.IMPORTING, uris.size)
        }.getOrNull()
        importJob = viewModelScope.launch {
            var outcome = "실패"
            var diagnosticError: Throwable? = null
            try {
                val results = withContext(Dispatchers.IO) {
                    uris.map { uri ->
                        currentCoroutineContext().ensureActive()
                        try {
                            persistReadPermission(context, uri)
                            currentCoroutineContext().ensureActive()
                            val metadata = MediaReader.metadata(appContext, uri)
                            currentCoroutineContext().ensureActive()
                            Result.success(uri to metadata)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Result.failure(error)
                        }
                    }
                }
                if (!loadGeneration.isCurrent(token)) return@launch
                diagnosticError = results.firstNotNullOfOrNull { it.exceptionOrNull() }
                val valid = results.mapNotNull { it.getOrNull() }
                if (valid.isEmpty()) {
                    reportError("선택한 영상을 열 수 없습니다. 다른 파일을 선택해 주세요.")
                    page = previousPage
                    return@launch
                }
                val clips = valid.map { (uri, meta) ->
                    VideoClip(
                        id = nextId++,
                        uri = uri.toString(),
                        sourceDurationMs = meta.durationMs,
                        hasAudio = meta.hasAudio,
                    )
                }.let { imported ->
                    if (quickDefaults == null || append || imported.size != 1) imported
                    else imported.map { clip ->
                        val leading = quickDefaults.leadingMs
                        val trailing = quickDefaults.trailingMs
                        val validRange = leading >= 0L && trailing >= 0L &&
                            leading <= clip.sourceDurationMs - 100L &&
                            trailing <= clip.sourceDurationMs - leading - 100L
                        clip.copy(
                            startMs = if (validRange) leading else clip.startMs,
                            endMs = if (validRange) clip.sourceDurationMs - trailing else clip.endMs,
                            muted = quickDefaults.muteAudio,
                        )
                    }
                }
                isTrimInputValid = true
                dismissRestoreNotice()
                if (!append) {
                    activeProjectId = null
                    runCatching { projectStore.setActiveId(null) }
                }
                val wasAppending = append
                if (wasAppending) {
                    recordChange()
                } else {
                    history.clear()
                    activeTrim = null
                    updateHistoryButtons()
                }
                timeline = if (wasAppending) timeline.append(clips) else EditTimeline(clips)
                selectedId = if (wasAppending) selectedId ?: clips.first().id else clips.first().id
                playPositionMs = if (wasAppending) {
                    previousPosition.coerceIn(0L, timeline.totalDurationMs)
                } else {
                    0L
                }
                val rejected = uris.size - valid.size
                errorMessage = if (rejected > 0) {
                    "지원하지 않는 영상 " + rejected + "개를 제외하고 " +
                        valid.size + "개를 불러왔습니다."
                } else {
                    null
                }
                page = QuickCutPage.EDITOR
                saveSessionSoon()
                outcome = if (diagnosticError == null) "완료" else "실패"
            } catch (cancelled: CancellationException) {
                outcome = "취소"
                diagnosticError = cancelled
                throw cancelled
            } catch (error: Exception) {
                diagnosticError = error
                if (loadGeneration.isCurrent(token)) {
                    reportError(runCatching {
                        MediaOperationDiagnostics.message(ExportStage.IMPORTING, error)
                    }.getOrDefault("영상을 불러올 수 없습니다. 다른 파일을 선택해 주세요."))
                    page = previousPage
                }
            } finally {
                runCatching { diagnostics?.finish(outcome, diagnosticError) }
                if (loadGeneration.isCurrent(token)) importJob = null
            }
        }
    }

    fun selectClip(id: Long) {
        val index = timeline.clips.indexOfFirst { it.id == id }
        if (index < 0) return
        selectedId = id
        playPositionMs = timeline.startOf(index)
        saveSessionSoon()
    }

    fun seek(positionMs: Long) {
        playPositionMs = positionMs.coerceIn(0L, timeline.totalDurationMs)
    }

    fun trimSelected(startMs: Long, endMs: Long) {
        selectedId?.let { trimClip(it, startMs, endMs) }
    }

    fun applyFastCutSuggestion(suggestion: com.hebi.quickcut.media.FastCutSuggestion): Boolean {
        if (!canStartExport) return false
        val adjusted = suggestion.applyTo(timeline) ?: return false
        recordChange()
        timeline = adjusted
        needsReencodeConsent = false
        playPositionMs = playPositionMs.coerceIn(0L, timeline.totalDurationMs)
        saveSessionSoon()
        return true
    }

    internal fun snapTrim(clip: VideoClip, startUs: Long, endUs: Long): Boolean {
        if (page != QuickCutPage.EDITOR || isRecoveringExport || hasUnresolvedExport ||
            selectedClip != clip || endUs - startUs < TrimInput.MIN_DURATION_MS * 1_000L) return false
        val adjusted = clip.withRangeUs(startUs, endUs)
        recordChange()
        timeline = timeline.copy(clips = timeline.clips.map { if (it.id == clip.id) adjusted else it })
        needsReencodeConsent = false
        isTrimInputValid = true
        playPositionMs = playPositionMs.coerceIn(0L, timeline.totalDurationMs)
        saveSessionSoon()
        return true
    }

    fun trimClip(id: Long, startMs: Long, endMs: Long) {
        if (isRecoveringExport || hasUnresolvedExport) return
        if (timeline.clipAt(id) == null) return
        val edited = runCatching {
            timeline.updateRange(id, startMs, endMs, gestureStart = activeTrim?.timeline ?: timeline)
        }.getOrNull() ?: return
        if (edited == timeline) return
        needsReencodeConsent = false
        if (activeTrim == null) recordChange()
        timeline = edited
        playPositionMs = playPositionMs.coerceIn(0L, timeline.totalDurationMs)
        saveSessionSoon()
    }

    fun splitSelected() {
        if (isRecoveringExport || hasUnresolvedExport) return
        if (!canSplitSelected) return
        val index = timeline.clips.indexOfFirst { it.id == selectedId }
        val clip = timeline.clips[index]
        val offset = playPositionMs - timeline.startOf(index)
        recordChange()
        timeline = timeline.split(clip.id, offset, nextId++)
        saveSessionSoon()
    }

    fun deleteSelected() {
        if (isRecoveringExport || hasUnresolvedExport) return
        val id = selectedId ?: return
        val oldIndex = timeline.clips.indexOfFirst { it.id == id }
        recordChange()
        timeline = timeline.delete(id)
        if (timeline.isEmpty) {
            selectedId = null
            playPositionMs = 0L
        } else {
            selectedId = timeline.clips[oldIndex.coerceIn(0, timeline.clips.lastIndex)].id
            playPositionMs = timeline.startOf(
                timeline.clips.indexOfFirst { it.id == selectedId },
            )
        }
        saveSessionSoon()
    }

    fun moveClip(id: Long, direction: Int) {
        if (isRecoveringExport || hasUnresolvedExport) return
        if (timeline.clipAt(id) == null) return
        val updated = timeline.move(id, direction)
        if (updated == timeline) return
        recordChange()
        timeline = updated
        val index = timeline.clips.indexOfFirst { it.id == id }
        if (index >= 0) {
            selectedId = id
            playPositionMs = timeline.startOf(index)
        }
        saveSessionSoon()
    }

    fun moveSelected(direction: Int) {
        selectedId?.let { moveClip(it, direction) }
    }

    fun applyCrop(id: Long, crop: CropRegion?) {
        if (isRecoveringExport || hasUnresolvedExport || ExportWorkMonitor.isRunning) return
        if (timeline.clipAt(id) == null) return
        val changed = timeline.updateCrop(id, crop)
        if (changed == timeline) return
        recordChange()
        timeline = changed
        needsReencodeConsent = false
        saveSessionSoon()
    }

    fun applyAudioAdjustment(id: Long, adjustment: AudioAdjustment, muted: Boolean? = null) {
        if (isRecoveringExport || hasUnresolvedExport || ExportWorkMonitor.isRunning) return
        if (timeline.clipAt(id)?.hasAudio != true) return
        val edited = runCatching { timeline.updateAudio(id, adjustment) }.getOrNull() ?: return
        val updated = if (muted != null && edited.clipAt(id)?.muted != muted)
            edited.toggleMute(id) else edited
        if (updated == timeline) return
        recordChange()
        timeline = updated
        needsReencodeConsent = false
        saveSessionSoon()
    }

    fun applyTextLayers(id: Long, layers: List<TextLayer>) {
        if (isRecoveringExport || hasUnresolvedExport || ExportWorkMonitor.isRunning) return
        if (timeline.clipAt(id) == null) return
        val edited = try { timeline.updateTextLayers(id, layers) }
            catch (error: IllegalArgumentException) {
                reportError(error.localizedMessage ?: "텍스트 설정을 확인해 주세요.")
                return
            }
        if (edited == timeline) return
        recordChange()
        timeline = edited
        needsReencodeConsent = false
        saveSessionSoon()
    }

    fun toggleMute() {
        if (isRecoveringExport || hasUnresolvedExport) return
        val id = selectedId ?: return
        recordChange()
        timeline = timeline.toggleMute(id)
        saveSessionSoon()
    }

    internal var exportReview by mutableStateOf<EditorExportReview?>(null)
        private set
    internal var inspectingExport by mutableStateOf(false)
        private set
    internal var inspectionProgress by mutableStateOf<Int?>(null)
        private set
    private var inspectionJob: Job? = null

    internal fun inspectExport(
        originalAction: OriginalAction,
        dateMode: SaveDateMode,
        quality: ExportQualitySettings,
        allowNearby: Boolean = false,
    ) {
        if (!canStartExport || inspectingExport) return
        val requested = timeline
        val app = getApplication<Application>()
        dismissExportReview()
        inspectingExport = true
        inspectionProgress = null
        inspectionJob = viewModelScope.launch {
            val diagnostics = runCatching {
                MediaOperationDiagnostics.begin(app, ExportStage.REVIEWING,
                    requested.clips.map { it.uri }.distinct().size)
            }.getOrNull()
            var status = "실패"
            var failure: Throwable? = null
            try {
                val issue = ExportInputPreflight.inspect(app, requested)
                if (issue != null) {
                    val message = issue.message(requested.clips.size)
                    failure = java.io.IOException(message)
                    if (page == QuickCutPage.EDITOR && timeline == requested) reportError(message)
                    return@launch
                }
                val initial = if (quality.isAutomatic) {
                    ExportPlanner.analyze(app, requested, dateMode,
                        onProgress = { inspectionProgress = it })
                } else {
                    val evaluation = ExportQualityInspector.inspect(app, requested, quality)
                    val plan = evaluation.plan ?: error(
                        evaluation.error ?: "내보내기 설정을 확인할 수 없습니다."
                    )
                    withContext(Dispatchers.IO) {
                        val estimate = ExportStorage.estimateOutputBytes(app, requested, directWrite = false)
                        val bytes = plan.storageEstimate(estimate)
                        val space = ExportStorage.review(app, bytes, directWrite = false)
                        ExportAssessment(false, "선택한 출력: ${plan.detail}\n" +
                            "선택한 화질을 적용하기 위해 영상을 재인코딩합니다.\n" + space.explanation,
                            estimatedOutputBytes = bytes, spaceShortage = space.shortage)
                    }
                }
                val alternatives = listOfNotNull(initial.suggestion, initial.lessTrimSuggestion)
                    .mapNotNull { option ->
                        ExportPlanner.reviewAlternativeSpace(app, option)?.let { option to it }
                    }.toMap()
                val assessment = initial.withAvailableSuggestions(alternatives.keys)
                if (assessment.spaceShortage && assessment.suggestion == null && assessment.lessTrimSuggestion == null) {
                    val message = "현재 예상 저장 공간이 부족합니다. 공간을 확보한 뒤 다시 분석해 주세요."
                    failure = java.io.IOException(message)
                    if (page == QuickCutPage.EDITOR && timeline == requested) reportError(message)
                    return@launch
                }
                status = "완료"
                if (page != QuickCutPage.EDITOR || timeline != requested) return@launch
                val nearby = if (allowNearby && !assessment.fastAvailable && !needsReencodeConsent) {
                    listOfNotNull(assessment.suggestion, assessment.lessTrimSuggestion)
                        .filter { suggestion ->
                            val adjusted = suggestion.adjusted.clips.singleOrNull()
                            adjusted != null && adjusted.durationUs < adjusted.sourceDurationMs * 1_000L &&
                                kotlin.math.abs(suggestion.extraRemovedUs) <= 1_000_000L
                        }
                        .minByOrNull { kotlin.math.abs(it.extraRemovedUs) }
                } else null
                exportReview = EditorExportReview(
                    assessment, requested, originalAction, dateMode, quality,
                    autoStart = (assessment.fastAvailable && !needsReencodeConsent) || nearby != null,
                    autoSuggestion = nearby,
                    suggestionSpace = alternatives,
                )
            } catch (cancelled: CancellationException) {
                status = "취소"
                failure = cancelled
                throw cancelled
            } catch (error: Exception) {
                failure = error
                reportError(runCatching {
                    MediaOperationDiagnostics.message(ExportStage.REVIEWING, error)
                }.getOrDefault("저장 방식을 확인하지 못했습니다. 다시 시도해 주세요."))
            } finally {
                runCatching { diagnostics?.finish(status, failure) }
                inspectingExport = false
                inspectionJob = null
            }
        }
    }

    internal fun showFastExportRetry() {
        if (!canStartExport || !needsReencodeConsent || inspectingExport) return
        exportReview = EditorExportReview(
            ExportAssessment(false, exportDiagnostics.explanation().ifBlank {
                "고속 저장을 완료하지 못했습니다. 정확한 위치로 자동 저장을 선택할 수 있습니다."
            }),
            timeline, originalAction, savedDateMode, retryingFastExport = true,
        )
    }

    internal fun commitExportReview(
        context: Context,
        review: EditorExportReview,
        mode: ExportMode,
        suggestion: FastCutSuggestion? = null,
    ) {
        if (exportReview !== review || inspectingExport || !canStartExport ||
            timeline != review.timeline || !review.assessment.allows(suggestion)) return
        if (suggestion == null) {
            dismissExportReview()
            startExport(context, review.originalAction, review.dateMode, mode, review.outputQuality)
            return
        }
        // While the user reviewed the preview another app may have filled the
        // volume. Recheck before changing the timeline or recording an undo step.
        val item = review.suggestionSpace[suggestion] ?: return
        dismissExportReview()
        inspectionProgress = null
        inspectingExport = true
        inspectionJob = viewModelScope.launch {
            val space = try {
                withContext(Dispatchers.IO) {
                    ExportStorage.review(context.applicationContext, item.outputBytes, item.directWrite)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                reportError("저장 공간을 확인하지 못했습니다. 다시 시도해 주세요.")
                return@launch
            } finally {
                inspectingExport = false
                inspectionJob = null
            }
            if (timeline != review.timeline || !canStartExport) return@launch
            if (space.shortage) {
                reportError("추천 구간을 저장할 공간이 부족합니다. 편집 구간은 변경하지 않았습니다.")
                return@launch
            }
            if (applyFastCutSuggestion(suggestion)) {
                startExport(context, review.originalAction, review.dateMode, mode, review.outputQuality)
            }
        }
    }

    internal fun dismissExportReview() { exportReview = null }
    internal fun cancelExportInspection() { inspectionJob?.cancel() }

    fun startExport(
        context: Context,
        selectedOriginalAction: OriginalAction = settings.loadOriginalAction(),
        selectedDateMode: SaveDateMode = SaveDateMode.CURRENT,
        exportMode: ExportMode = ExportMode.ALLOW_REENCODE,
        outputQuality: ExportQualitySettings = ExportQualitySettings(),
    ) {
        if (!canStartExport) {
            reportError(if (isRecoveringExport || hasUnresolvedExport) "이전 저장 파일 확인을 먼저 완료해 주세요."
                else if (!isTrimInputValid) "시간 입력을 확인해 주세요. 최소 0.1초 이상 남겨야 합니다."
                else "다른 영상 저장이 진행 중이거나 저장할 영상이 없습니다.")
            return
        }
        val snapshot = timeline
        sessionSaveJob?.cancel()
        try {
            // Flush the latest edit before any output can be created, including
            // saves started within the editor's normal debounce interval.
            sessionStore.save(snapshotSession())
            hasRestorableSession = true
        } catch (_: Exception) {
            reportError("편집 내용을 기록하지 못해 저장을 시작하지 않았습니다. 저장 공간을 확인해 주세요.")
            return
        }
        val workId = try {
            ExportWorkMonitor.begin(context, "QuickCut 영상 저장", ::cancelExport) {
                exportJob?.cancel()
                if (page == QuickCutPage.EXPORTING)
                    reportError("백그라운드 저장이 시스템에 의해 중단됐습니다. 앱을 열고 다시 시도해 주세요.")
            }
        } catch (error: Exception) {
            reportError(error.localizedMessage ?: "저장 서비스를 시작하지 못했습니다.")
            return
        }
        val sourceSnapshot = uniqueExportSources(snapshot)
        originalAction = selectedOriginalAction
        savedDateMode = selectedDateMode
        needsReencodeConsent = false
        requestedExportMode = exportMode
        completedUri = null
        completedExportReport = null
        exportDiagnostics = ExportDiagnostics()
        exportRecoveryNotice = null
        activeExportRecord = null
        originalActionStatus = OriginalActionStatus.NONE
        originalsFromSavedTimeline = emptyList()
        originalApprovalOutput = null
        page = QuickCutPage.EXPORTING
        isFinalizing = false
        progressPercent = null
        exportStage = com.hebi.quickcut.media.ExportStage.PREPARING
        exportJob = viewModelScope.launch {
            try {
                ExportWorkMonitor.awaitReady(workId)
                val originalDate = if (selectedDateMode == SaveDateMode.ORIGINAL) withContext(Dispatchers.IO) {
                    OriginalMediaDates.resolve(context.applicationContext, Uri.parse(snapshot.clips.first().uri))
                        ?: throw java.io.IOException("원본에 확인 가능한 촬영/수정 날짜가 없어 원본 날짜로 저장할 수 없습니다.")
                } else null
                val initialRecord = SingleExportSnapshot(null, snapshot.totalDurationMs,
                    snapshot.clips.any { !it.muted && it.hasAudio }, originalDate?.epochMs,
                    expectedDurationUs = snapshot.totalDurationUs)
                activeExportRecord = initialRecord
                hasUnresolvedExport = true
                withContext(Dispatchers.IO) { exportStore.save(initialRecord) }
                var committedOutput: Uri? = null
                val uri = VideoExporter(context.applicationContext).export(
                    timeline = snapshot,
                    onProgress = {
                        progressPercent = it
                        ExportWorkMonitor.update(workId, exportStage.label, it, canCancel = !isFinalizing)
                    },
                    onFinalizing = {
                        isFinalizing = true
                        progressPercent = null
                        ExportWorkMonitor.update(workId, "갤러리 저장 완료 처리 중", canCancel = false)
                    },
                    onOutputCreated = { output ->
                        val record = requireNotNull(activeExportRecord).copy(outputUri = output.toString())
                        activeExportRecord = record
                        // GalleryWriter cannot write a byte until this atomic save
                        // succeeds. A failure propagates so its cleanup runs.
                        exportStore.save(record)
                    },
                    onCommitted = {
                        committedOutput = it
                        finishExport(it, sourceSnapshot)
                    },
                    saveDateMode = selectedDateMode,
                    resolvedOriginalDate = originalDate,
                    exportMode = exportMode,
                    outputQuality = outputQuality,
                    onDiagnostics = { exportDiagnostics = it },
                    onStage = { stage ->
                        if (stage != exportStage) {
                            exportStage = stage
                            progressPercent = null
                            ExportWorkMonitor.update(workId, stage.label, canCancel = !isFinalizing)
                        }
                    },
                    onReport = { report ->
                        if (committedOutput != null && page == QuickCutPage.COMPLETED &&
                            completedUri == committedOutput) completedExportReport = report
                    },
                )
                if (page != QuickCutPage.COMPLETED) finishExport(uri, sourceSnapshot)
            } catch (cancelled: CancellationException) {
                retainCleanupHandle(cancelled)
                if (page != QuickCutPage.COMPLETED) page = QuickCutPage.EDITOR
            } catch (required: ReencodeRequiredException) {
                needsReencodeConsent = true
                page = QuickCutPage.EDITOR
            } catch (error: Exception) {
                retainCleanupHandle(error)
                reportError("저장에 실패했습니다. " +
                    exportFailureMessage(error) +
                    exportDiagnostics.explanation().let { if (it.isBlank()) "" else "\n\n$it" })
                page = QuickCutPage.EDITOR
            } finally {
                if (page != QuickCutPage.COMPLETED && (activeExportRecord != null || hasUnresolvedExport)) {
                    isRecoveringExport = true
                    try {
                        // GalleryWriter cleanup has returned, even on cancellation.
                        // Confirm absence or retain the journal before enabling retry.
                        withContext(NonCancellable) { recoverExportRecord(showSuccessNotice = false) }
                    } finally {
                        isRecoveringExport = false
                    }
                }
                isFinalizing = false
                progressPercent = null
                exportJob = null
                ExportWorkMonitor.finish(workId)
            }
        }
    }

    private fun finishExport(uri: Uri, sources: List<String>) {
        completedUri = uri
        originalsFromSavedTimeline = if (originalAction == OriginalAction.KEEP) emptyList() else sources
        originalApprovalOutput = activeExportRecord?.takeIf {
            originalsFromSavedTimeline.isNotEmpty() && it.outputUri == uri.toString()
        }
        originalActionStatus = if (originalAction == OriginalAction.KEEP) OriginalActionStatus.NONE
            else OriginalActionStatus.READY
        page = QuickCutPage.COMPLETED
        errorMessage = null
        sessionSaveJob?.cancel()
        // Publication was already verified. Keep the completed URI and recovery
        // handle visible even when recording completion fails.
        try {
            try {
                sessionStore.clear()
                hasRestorableSession = false
            } catch (_: EditorSessionReadException) {
                // This published output is verified; keep the corrupt draft intact
                // but do not strand the independent export recovery journal.
                unreadableSession = true
                hasRestorableSession = true
                restoreRecoveryNotice = SESSION_RECORD_PROTECTED
            }
            exportStore.clear()
            activeExportRecord = null
            hasUnresolvedExport = false
        } catch (_: Exception) {
            hasUnresolvedExport = true
            originalAction = OriginalAction.KEEP
            originalsFromSavedTimeline = emptyList()
            originalActionStatus = OriginalActionStatus.NONE
            exportRecoveryNotice = "영상은 저장됐지만 완료 기록을 정리하지 못했습니다. 저장 공간을 확인한 뒤 다시 확인해 주세요."
        }
    }

    private fun retainCleanupHandle(error: Throwable) {
        val cleanup = (error as? OutputCleanupException)
            ?: error.suppressed.filterIsInstance<OutputCleanupException>().firstOrNull()
        if (cleanup != null) {
            activeExportRecord = activeExportRecord?.copy(outputUri = cleanup.outputUri.toString())
            hasUnresolvedExport = true
        }
    }

    fun cancelExport() {
        if (!isFinalizing) exportJob?.cancel()
    }

    fun retryOriginalApproval() {
        if (!hasUnresolvedExport && page == QuickCutPage.COMPLETED &&
            originalAction != OriginalAction.KEEP &&
            originalActionStatus in listOf(
                OriginalActionStatus.READY,
                OriginalActionStatus.SKIPPED,
                OriginalActionStatus.UNSUPPORTED,
            )
        ) {
            originalActionStatus = OriginalActionStatus.READY
        }
    }

    fun markOriginalSystemPrompt() {
        if (originalActionStatus == OriginalActionStatus.READY) {
            originalActionStatus = OriginalActionStatus.SYSTEM_PROMPT
        }
    }

    fun onOriginalSystemResult(approved: Boolean) {
        if (originalActionStatus == OriginalActionStatus.SYSTEM_PROMPT) {
            originalActionStatus = if (approved) {
                OriginalActionStatus.COMPLETED
            } else {
                OriginalActionStatus.SKIPPED
            }
        }
    }

    fun markOriginalUnsupported(detail: String) {
        originalActionStatus = OriginalActionStatus.UNSUPPORTED
        reportError(detail)
    }

    fun requestExit() {
        if (page == QuickCutPage.EDITOR) showExitConfirmation = true
    }

    fun hideExitConfirmation() {
        showExitConfirmation = false
    }

    fun discardEditing() {
        if (isRecoveringExport || hasUnresolvedExport || page == QuickCutPage.EXPORTING) {
            reportError("이전 저장 파일 확인을 먼저 완료해 주세요.")
            return
        }
        if (unreadableSession) {
            // Never discard a corrupt record implicitly. The picker provides
            // an explicit confirmation path after a verified export completes.
            if (page == QuickCutPage.COMPLETED) page = QuickCutPage.PICKER
            restoreRecoveryNotice = SESSION_RECORD_PROTECTED
            return
        }
        cancelImport()
        showExitConfirmation = false
        sessionSaveJob?.cancel()
        try {
            sessionStore.clear()
        } catch (_: Exception) {
            reportError("편집 기록을 정리하지 못했습니다. 저장 공간을 확인해 주세요.")
            return
        }
        hasRestorableSession = false
        activeProjectId = null
        runCatching { projectStore.setActiveId(null) }
        timeline = EditTimeline()
        quickMode = false
        isTrimInputValid = true
        needsReencodeConsent = false
        history.clear()
        activeTrim = null
        updateHistoryButtons()
        selectedId = null
        playPositionMs = 0L
        completedUri = null
        completedExportReport = null
        originalAction = OriginalAction.KEEP
        savedDateMode = SaveDateMode.CURRENT
        originalActionStatus = OriginalActionStatus.NONE
        originalsFromSavedTimeline = emptyList()
        originalApprovalOutput = null
        errorMessage = null
        exportRecoveryNotice = null
        dismissRestoreNotice()
        page = QuickCutPage.PICKER
    }

    fun startNew() = discardEditing()

    fun reportError(message: String) {
        errorMessage = message
    }

    fun dismissError() {
        errorMessage = null
    }
}


