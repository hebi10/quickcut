package com.hebi.quickcut.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.hebi.quickcut.QuickCutApplication
import com.hebi.quickcut.batch.BatchScreen
import com.hebi.quickcut.batch.BatchViewModel
import com.hebi.quickcut.segments.ExtractionScreen
import com.hebi.quickcut.segments.ExtractionViewModel
import com.hebi.quickcut.editor.EditorViewModel
import com.hebi.quickcut.editor.PickerOpenRequest
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.TrimInput
import com.hebi.quickcut.editor.OriginalAction
import com.hebi.quickcut.editor.OriginalActionStatus
import com.hebi.quickcut.export.DamagedJournal
import com.hebi.quickcut.export.ExportWorkMonitor
import com.hebi.quickcut.media.OriginalMediaActions
import com.hebi.quickcut.media.SaveDateMode
import com.hebi.quickcut.media.ExportMode
import com.hebi.quickcut.media.ExportQualitySettings
import com.hebi.quickcut.media.ExportReport
import com.hebi.quickcut.media.ExportStage
import com.hebi.quickcut.media.MediaOperationDiagnostics
import com.hebi.quickcut.settings.QuickCutSettings
import com.hebi.quickcut.settings.QuickCutThemeMode
import com.hebi.quickcut.settings.QuickTrimSettings
import com.hebi.quickcut.update.ProductionUpdate
import com.hebi.quickcut.update.availableProductionUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hebi.quickcut.editor.QuickCutPage

@Composable
internal fun DamagedJournalAction(record: DamagedJournal, onConfirm: (DamagedJournal) -> Unit) {
    var confirming by remember(record) { mutableStateOf(false) }
    TextButton(onClick = { confirming = true },
        modifier = Modifier.heightIn(min = 48.dp).testTag("journal-archive-request")) {
        Text("손상된 기록 따로 보관")
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { QuickCutDialogHeading("손상된 저장 기록을 따로 보관할까요?") },
            text = {
                Text("이 기록은 앱 안에 보관되며 이전 저장 작업은 자동으로 복구할 수 없습니다. " +
                    "원본 영상과 갤러리의 저장본은 그대로 유지됩니다. " +
                    "중복 저장을 피하려면 새 작업 전에 갤러리를 확인해 주세요.",
                    modifier = Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                Button(onClick = { confirming = false; onConfirm(record) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("journal-archive-confirm"),
                    shape = CutShape) { Text("따로 보관하고 계속") }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("journal-archive-cancel")) {
                    Text("취소")
                }
            },
            containerColor = LocalCutPalette.current.panel,
            shape = CutDialogShape,
        )
    }
}

@Composable
fun QuickCutApp(
    model: EditorViewModel =
        (LocalContext.current.applicationContext as QuickCutApplication).editorModel,
    batchModel: BatchViewModel =
        (LocalContext.current.applicationContext as QuickCutApplication).batchModel,
    extractionModel: ExtractionViewModel =
        (LocalContext.current.applicationContext as QuickCutApplication).extractionModel,
) {
    val palette = LocalCutPalette.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings = remember(context) { QuickCutSettings(context) }
    val onboardingPreferences = remember(context) {
        context.getSharedPreferences("quickcut_onboarding", android.content.Context.MODE_PRIVATE)
    }
    var onboardingComplete by rememberSaveable {
        mutableStateOf(onboardingPreferences.getBoolean("complete", false))
    }
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    var showBatch by rememberSaveable { mutableStateOf(false) }
    var showExtraction by rememberSaveable { mutableStateOf(false) }
    var selectedGalleryUris by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var showProjectSave by rememberSaveable { mutableStateOf(false) }
    var projectName by rememberSaveable { mutableStateOf("") }
    var projectSaveError by rememberSaveable { mutableStateOf<String?>(null) }

    var showLastSettings by rememberSaveable { mutableStateOf(false) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    var activeGuide by rememberSaveable { mutableStateOf<String?>(null) }
    val showGuide: (String) -> Unit = { id ->
        if (QuickCutGuides.find(id) != null && !ExportWorkMonitor.isRunning &&
            !model.isRecoveringExport && !model.hasUnresolvedExport &&
            !batchModel.isRunning && !batchModel.isRecovering &&
            !extractionModel.busy) {
            activeGuide = id
        }
    }
    val exportReview = model.exportReview
    val inspectingExport = model.inspectingExport
    var dismissedRecoveryNotice by remember { mutableStateOf<String?>(null) }
    var confirmUnreadableSessionReset by rememberSaveable { mutableStateOf(false) }
    val exportingId = if (model.page == QuickCutPage.EXPORTING) {
        ExportWorkMonitor.status.collectAsState().value?.id
    } else null
    var cancelTargetId by rememberSaveable(exportingId) { mutableStateOf<String?>(null) }
    var showSaveOptions by rememberSaveable { mutableStateOf(false) }
    val selectedSaveAction by remember(settings) { settings.observeOriginalAction() }
        .collectAsState(initial = settings.loadOriginalAction())
    val themeMode by remember(settings) { settings.observeThemeMode() }
        .collectAsState(initial = settings.loadThemeMode())
    var pendingOriginalAction by rememberSaveable { mutableStateOf<OriginalAction?>(null) }
    var selectedSaveDateMode by rememberSaveable {
        mutableStateOf(settings.loadSaveDate())
    }
    val saveOptions = rememberSaveOptionState(selectedSaveDateMode)
    val openSaveOptions: () -> Unit = {
        if (model.canStartExport && !inspectingExport) {
            saveOptions.begin(selectedSaveDateMode)
            showSaveOptions = true
        }
    }
    LaunchedEffect(selectedSaveDateMode) {
        settings.saveSaveDate(selectedSaveDateMode)
    }
    DisposableEffect(model, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) model.saveSessionOnStop()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val beginExportAfterReview: () -> Unit = {
        model.inspectExport(selectedSaveAction, selectedSaveDateMode, saveOptions.quality)
    }
    LaunchedEffect(model.needsReencodeConsent, model.page, model.timeline,
        model.isTrimInputValid, model.canStartExport) {
        model.showFastExportRetry()
    }
    LaunchedEffect(exportReview, lifecycleState, model.canStartExport) {
        val review = exportReview
        if (review?.autoStart == true && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            model.commitExportReview(context, review, ExportMode.FAST_ONLY, review.autoSuggestion)
        }
    }
    LaunchedEffect(model.page) {
        if (model.page == QuickCutPage.IMPORTING) selectedGalleryUris = emptyList()
        if (model.page != QuickCutPage.EDITOR) {
            model.dismissExportReview()
            model.cancelExportInspection()
            showSaveOptions = false
        }
        if (model.page == QuickCutPage.PICKER || model.page == QuickCutPage.COMPLETED) {
            saveOptions.resetQuality()
        }
    }
    val originalActionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        model.onOriginalSystemResult(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(model.page, model.completedUri, model.originalActionStatus, lifecycleState, showBatch) {
        if (!showBatch && model.page == QuickCutPage.COMPLETED &&
            model.originalActionStatus == OriginalActionStatus.READY &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            try {
                val output = checkNotNull(model.originalApprovalOutput)
                val sources = model.originalsFromSavedTimeline
                val action = model.originalAction
                val request = withContext(Dispatchers.IO) {
                    OriginalMediaActions.prepareRequest(context, sources, listOf(output), action)
                }
                if (model.page != QuickCutPage.COMPLETED || model.originalApprovalOutput !== output ||
                    model.originalActionStatus != OriginalActionStatus.READY || showBatch ||
                    !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
                model.markOriginalSystemPrompt()
                originalActionLauncher.launch(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: UnsupportedOperationException) {
                model.markOriginalUnsupported(error.message ?: "원본 처리를 지원하지 않아 원본을 유지했습니다.")
            } catch (_: Exception) {
                model.markOriginalUnsupported("저장본 또는 원본 처리 권한을 확인할 수 없어 원본을 유지했습니다.")
            }
        }
    }
    val galleryPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(30)
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedGalleryUris = (selectedGalleryUris + uris.map { it.toString() }).distinct()
        }
    }
    val quickPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            model.requestOpenFromPicker(context, PickerOpenRequest.Videos(listOf(uri), settings.loadQuick()))
        }
    }
    var replacementUri by rememberSaveable { mutableStateOf<String?>(null) }
    val reconnectPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (model.hasSourceReconnect) replacementUri = uri?.toString()
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            if (model.page == QuickCutPage.EDITOR) {
                model.changeQuickMode(false)
                model.importVideos(context, uris, append = true)
            } else {
                model.requestOpenFromPicker(context, PickerOpenRequest.Videos(uris))
            }
        }
    }
    val batchPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        batchModel.addVideos(context, uris)
    }
    val extractionPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) extractionModel.importVideo(context, uri)
    }
    val batchOriginalLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        batchModel.originalApprovalResult(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(showBatch) {
        if (showBatch) batchModel.loadTemplates(context)
    }
    val guideRoute = when {
        showBatch -> "batch"
        selectedGalleryUris.isNotEmpty() && model.page == QuickCutPage.PICKER -> "gallery"
        showExtraction && model.page == QuickCutPage.PICKER -> "extraction"
        else -> model.page.name
    }
    var previousGuideRoute by remember { mutableStateOf(guideRoute) }
    val recoveryVisible = model.isRecoveringExport || model.exportRecoveryNotice?.let {
        model.hasUnresolvedExport || it != dismissedRecoveryNotice
    } == true
    LaunchedEffect(guideRoute) {
        if (previousGuideRoute != guideRoute) {
            activeGuide = null
            previousGuideRoute = guideRoute
        }
    }

    model.pendingDraftReplacement?.let { request ->
        AlertDialog(
            onDismissRequest = model::dismissDraftReplacement,
            title = { QuickCutDialogHeading("이전 편집을 교체할까요?") },
            text = {
                CutInfoSection(
                    title = "따로 보관하지 않은 편집 내용이 있습니다",
                    message = "새 작업을 열면 ‘이전 편집 이어서 진행’에 남아 있는 내용이 바뀝니다. " +
                        "기존 작업을 남기려면 먼저 이전 편집을 열어 프로젝트로 보관해 주세요.",
                    caution = true,
                )
            },
            confirmButton = {
                Button(onClick = { model.confirmDraftReplacement(context, request) },
                    shape = CutShape) { Text("교체하고 열기") }
            },
            dismissButton = {
                TextButton(onClick = model::dismissDraftReplacement,
                    shape = CutShape) { Text("취소") }
            },
            containerColor = palette.panel,
            shape = CutDialogShape,
        )
    }

    if (showProjectSave) {
        AlertDialog(
            onDismissRequest = {
                showProjectSave = false
                projectSaveError = null
            },
            title = { Text("편집 내용 저장") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(CutSpacing.md)) {
                    Text(
                        "편집 내용을 프로젝트로 보관해 나중에 다시 편집할 수 있습니다. " +
                            "MP4 영상 파일은 생성하지 않습니다.",
                        color = palette.secondaryText,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = projectName,
                        onValueChange = {
                            projectName = it.take(80)
                            projectSaveError = null
                        },
                        label = { Text("프로젝트 이름") },
                        singleLine = true,
                    )
                    projectSaveError?.let { message ->
                        Text(message, color = palette.secondaryText,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val error = model.saveCurrentProject(projectName)
                    if (error == null) {
                        showProjectSave = false
                        projectSaveError = null
                        android.widget.Toast.makeText(context, "프로젝트를 저장했습니다.",
                            android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        projectSaveError = error
                    }
                }, enabled = projectName.isNotBlank()) { Text("프로젝트 보관") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showProjectSave = false
                    projectSaveError = null
                }) { Text("취소") }
            },
            containerColor = palette.panel,
            shape = CutDialogShape,
        )
    }

    BackHandler(enabled = selectedGalleryUris.isNotEmpty() && model.page == QuickCutPage.PICKER) {
        selectedGalleryUris = emptyList()
    }

    BackHandler(enabled = onboardingComplete && !showBatch && model.page != QuickCutPage.PICKER &&
        model.page != QuickCutPage.IMPORTING) {
        when (model.page) {
            QuickCutPage.EDITOR -> model.requestExit()
            QuickCutPage.EXPORTING -> if (!model.isFinalizing)
                cancelTargetId = exportingId
            QuickCutPage.COMPLETED -> model.startNew()
            else -> Unit
        }
    }

    BackHandler(enabled = showExtraction && model.page == QuickCutPage.PICKER) {
        if (!extractionModel.busy) showExtraction = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .safeDrawingPadding(),
    ) {
        if (onboardingComplete && !showBatch && model.page == QuickCutPage.PICKER &&
            selectedGalleryUris.isNotEmpty()) {
            SelectedVideoGallery(
                uris = selectedGalleryUris,
                onAdd = {
                    galleryPicker.launch(
                        androidx.activity.result.PickVisualMediaRequest(
                            ActivityResultContracts.PickVisualMedia.VideoOnly
                        )
                    )
                },
                onImport = { selections ->
                    model.requestOpenFromPicker(context,
                        PickerOpenRequest.Videos(selections.map(android.net.Uri::parse)))
                },
                onDismiss = { selectedGalleryUris = emptyList() },
                onHelp = showGuide,
            )
        } else if (!onboardingComplete && model.page == QuickCutPage.PICKER && !showBatch) {
            QuickCutWelcome(onFinish = {
                onboardingPreferences.edit().putBoolean("complete", true).apply()
                onboardingComplete = true
            })
        } else if (showExtraction && model.page == QuickCutPage.PICKER) {
            ExtractionScreen(
                model = extractionModel,
                onSelectVideo = { extractionPicker.launch(arrayOf("video/*")) },
                onBack = { if (!extractionModel.busy) showExtraction = false },
                onHelp = showGuide,
            )
        } else if (showBatch) {
            BatchScreen(
                model = batchModel,
                onSelectVideos = { batchPicker.launch(arrayOf("video/*")) },
                onBack = {
                    settings.saveSaveDate(batchModel.saveDateMode)
                    selectedSaveDateMode = batchModel.saveDateMode
                    showBatch = false
                },
                onHelp = showGuide,
                onApproveOriginals = { sources, outputs, action ->
                    val request = withContext(Dispatchers.IO) {
                        OriginalMediaActions.prepareRequest(context, sources, outputs, action)
                    }
                    if (!showBatch || batchModel.originalStatus != OriginalActionStatus.READY ||
                        batchModel.originalCandidates != sources || batchModel.outputsForConfirmation != outputs ||
                        batchModel.performedOriginalAction != action ||
                        !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        throw CancellationException("Original approval is no longer current")
                    }
                    batchOriginalLauncher.launch(request)
                },
            )
        } else when (model.page) {
            QuickCutPage.PICKER -> StartScreen(
                checkForUpdate = if (
                    !ExportWorkMonitor.isRunning && !recoveryVisible && !model.hasUnresolvedExport &&
                    model.restoreRecoveryNotice == null && !confirmUnreadableSessionReset &&
                    !batchModel.isRunning && !batchModel.isRecovering && !batchModel.isImporting &&
                    !batchModel.hasUnresolvedRecovery && !extractionModel.busy && !extractionModel.blocked &&
                    activeGuide == null && model.pendingDraftReplacement == null &&
                    model.errorMessage == null && !model.showExitConfirmation && !showProjectSave &&
                    !showLicenses && !showLastSettings && !showSaveOptions && pendingOriginalAction == null &&
                    !inspectingExport && exportReview == null
                ) {
                    { availableProductionUpdate(context.applicationContext) }
                } else null,
                onQuick = { quickPicker.launch(arrayOf("video/*")) },
                onSelect = { picker.launch(arrayOf("video/*")) },
                onBatch = {
                    batchModel.saveDateMode = selectedSaveDateMode
                    showBatch = true
                },
                onExtraction = { showExtraction = true },
                canRestore = model.hasRestorableSession,
                onRestore = { model.restoreSavedSession(context) },
                quickSettings = settings.loadQuick(),
                dateMode = selectedSaveDateMode,
                themeMode = themeMode,
                onThemeModeChange = settings::saveThemeMode,
                onPreferences = { showLastSettings = true },
                onLicenses = { showLicenses = true },
                projects = model.savedProjects,
                onOpenProject = { model.requestOpenFromPicker(context, PickerOpenRequest.Project(it)) },
                onDeleteProject = model::deleteProject,
                onGallery = {
                    galleryPicker.launch(
                        androidx.activity.result.PickVisualMediaRequest(
                            ActivityResultContracts.PickVisualMedia.VideoOnly
                        )
                    )
                },
                onHelp = showGuide,
            )
            QuickCutPage.IMPORTING -> ImportingStatus(onCancel = model::cancelImport)
            QuickCutPage.EDITOR -> {
                val saveProject = {
                    projectName = model.savedProjects.firstOrNull { it.id == model.activeProjectId }?.title
                        ?: "새 프로젝트"
                    projectSaveError = null
                    showProjectSave = true
                }
                if (model.quickMode && model.timeline.clips.size == 1) {
                    QuickTrimScreen(
                        model = model,
                        settings = settings,
                        onBack = model::requestExit,
                        onDetailedEdit = { model.changeQuickMode(false) },
                        onSave = { beginExportAfterReview() },
                        onSaveOptions = openSaveOptions,
                        originalAction = selectedSaveAction,
                        onFastSave = {
                            model.inspectExport(OriginalAction.KEEP, selectedSaveDateMode,
                                ExportQualitySettings(), allowNearby = true)
                        },
                        onHelp = showGuide,
                        onSaveProject = saveProject,
                    )
                } else {
                    EditorScreen(
                        model = model,
                        addVideos = { picker.launch(arrayOf("video/*")) },
                        save = openSaveOptions,
                        onHelp = showGuide,
                        onSaveProject = saveProject,
                    )
                }
            }
            QuickCutPage.EXPORTING -> CenterStatus(
                title = model.exportStage.label,
                subtitle = (if (model.isFinalizing)
                    "결과물을 확인하고 갤러리에 등록하고 있습니다. 완료 단계에서는 취소할 수 없습니다."
                else "현재 처리 단계의 진행률입니다. 처리 방식에 따라 진행률이 다시 시작될 수 있으며, " +
                    "실제 저장 방식은 완료 후 표시합니다. 다른 앱을 사용하거나 화면을 꺼도 저장은 계속됩니다.") +
                    model.exportDiagnostics.explanation().let { if (it.isBlank()) "" else "\n\n$it" },
                progress = if (model.isFinalizing) null else model.progressPercent,
                onCancel = if (model.isFinalizing || exportingId == null) null
                    else { { cancelTargetId = exportingId } },
            )
            QuickCutPage.COMPLETED -> CompletedScreen(
                videoUri = model.completedUri?.toString(),
                onOpen = {
                    val uri = model.completedUri ?: return@CompletedScreen
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "video/mp4")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try {
                        context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        model.reportError("영상을 열 수 있는 앱을 찾을 수 없습니다.")
                    } catch (_: SecurityException) {
                        model.reportError("저장된 영상에 접근할 수 없습니다.")
                    }
                },
                onNew = model::startNew,
                onShare = {
                    val uri = model.completedUri ?: return@CompletedScreen
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "video/mp4"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try {
                        context.startActivity(Intent.createChooser(intent, "영상 공유"))
                    } catch (_: ActivityNotFoundException) {
                        model.reportError("영상을 공유할 수 있는 앱을 찾을 수 없습니다.")
                    } catch (_: SecurityException) {
                        model.reportError("공유할 영상에 접근할 수 없습니다.")
                    }
                },
                originalAction = model.originalAction,
                savedDateMode = model.savedDateMode,
                exportReport = model.completedExportReport,
                originalStatus = model.originalActionStatus,
                originalCount = model.originalsFromSavedTimeline.size,
                onRetryOriginalAction = model::retryOriginalApproval,
            )
        }
    }


    if (showLicenses) OpenSourceLicensesDialog(onDismiss = { showLicenses = false })

    // Live export rollback already owns the screen until its cleanup completes.
    if (!ExportWorkMonitor.isRunning && recoveryVisible) {
        var confirmSetAside by remember(model.canSetAsideFirstWrite) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = {
                if (!model.isRecoveringExport && !model.hasUnresolvedExport)
                    dismissedRecoveryNotice = model.exportRecoveryNotice
            },
            title = { QuickCutDialogHeading("이전 저장 확인") },
            text = {
                Column(
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(CutSpacing.md),
                ) {
                    CutInfoSection(
                        title = if (model.isRecoveringExport) "저장 파일 확인 중"
                            else "저장 결과 확인 필요",
                        message = if (model.isRecoveringExport)
                            "중단된 저장 파일과 완료 여부를 확인하고 있습니다."
                        else model.exportRecoveryNotice.orEmpty(),
                        caution = model.hasUnresolvedExport,
                    )
                    Text(
                        "확인되지 않은 저장 결과는 자동으로 다시 등록하지 않습니다. " +
                            "원본 영상은 자동 삭제하지 않으며, 먼저 ‘다시 확인’을 누르세요. " +
                            "결과가 계속 불명확하면 아래 진단 기록을 확인해 주세요.",
                        color = palette.secondaryText,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!model.isRecoveringExport) {
                        model.damagedJournal?.let { DamagedJournalAction(it, model::archiveDamagedJournal) }
                    }
                    if (model.canSetAsideFirstWrite && !model.isRecoveringExport) {
                        if (confirmSetAside) {
                            Text("갤러리 파일을 만들기 전 중단된 첫 기록만 따로 보관합니다. 원본 영상과 편집 기록은 그대로 둡니다.")
                        }
                        TextButton(onClick = {
                            if (confirmSetAside) model.setAsideFirstWrite() else confirmSetAside = true
                        }) { Text(if (confirmSetAside) "확인하고 따로 보관" else "중단된 첫 기록 따로 보관") }
                        if (confirmSetAside) TextButton(onClick = { confirmSetAside = false }) { Text("취소") }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !model.isRecoveringExport,
                modifier = Modifier.heightIn(min = 48.dp), onClick = {
                    if (model.hasUnresolvedExport) model.retryExportRecovery()
                    else dismissedRecoveryNotice = model.exportRecoveryNotice
                }) { Text(if (model.hasUnresolvedExport) "다시 확인" else "확인") }
            },
            dismissButton = { ExportDiagnosticButton() },
            containerColor = palette.panel, shape = CutDialogShape,
        )
    }

    model.restoreRecoveryNotice?.takeIf {
        !showBatch && !confirmUnreadableSessionReset && model.page == QuickCutPage.PICKER &&
            !model.isRecoveringExport && !model.hasUnresolvedExport
    }?.let { notice ->
        val replacement = replacementUri
        if (replacement != null && model.hasSourceReconnect) {
            AlertDialog(
                onDismissRequest = { replacementUri = null },
                title = { QuickCutDialogHeading("원본 영상 확인") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ClipThumbnail(replacement, 0L, Modifier.fillMaxWidth().height(144.dp))
                        Text("편집에 사용한 원본과 같은 영상인지 확인해 주세요. 연결하면 편집 기록에 이 영상이 반영됩니다.")
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        replacementUri = null
                        model.reconnectSavedSource(context, android.net.Uri.parse(replacement))
                    }) { Text("이 영상으로 연결") }
                },
                dismissButton = { TextButton(onClick = { replacementUri = null }) { Text("취소") } },
                containerColor = palette.panel,
                shape = CutDialogShape,
            )
        } else RestoreRecoveryDialog(
            notice = notice,
            onHelp = showGuide,
            canReconnect = model.hasSourceReconnect,
            onRetry = { model.retryRestore(context) },
            onReconnect = { reconnectPicker.launch(arrayOf("video/*")) },
            onDismiss = model::dismissRestoreNotice,
            onResetUnreadable = if (model.unreadableSession) {
                { confirmUnreadableSessionReset = true }
            } else null,
        )
    }
    if (confirmUnreadableSessionReset) {
        AlertDialog(
            onDismissRequest = { confirmUnreadableSessionReset = false },
            title = { QuickCutDialogHeading("손상된 편집 기록 삭제") },
            text = {
                CutInfoSection(
                    title = "편집 기록만 삭제",
                    message = "읽을 수 없는 이전 편집 기록을 영구 삭제합니다. " +
                        "원본 영상과 이름이 있는 프로젝트는 삭제하지 않습니다. " +
                        "삭제한 편집 기록은 되돌릴 수 없습니다.",
                    caution = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    model.resetUnreadableSession()
                    confirmUnreadableSessionReset = false
                }, modifier = Modifier.heightIn(min = 48.dp), shape = CutShape) {
                    Text("편집 기록 삭제")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnreadableSessionReset = false },
                    modifier = Modifier.heightIn(min = 48.dp), shape = CutShape) {
                    Text("취소")
                }
            },
            containerColor = palette.panel,
            shape = CutDialogShape,
        )
    }

    if (showSaveOptions && model.page == QuickCutPage.EDITOR) {
        SaveOptionsDialog(
            originalAction = selectedSaveAction,
            onOriginalActionChange = { action ->
                if (action == OriginalAction.KEEP) settings.saveOriginalAction(action)
                else if (action != selectedSaveAction) pendingOriginalAction = action
            },
            dateMode = saveOptions.draftDate,
            onDateModeChange = { saveOptions.draftDate = it },
            timeline = model.timeline,
            outputQuality = saveOptions.draftQuality,
            onOutputQualityChange = { saveOptions.draftQuality = it },
            onHelp = showGuide,
            canSave = model.canStartExport && !inspectingExport,
            onSave = {
                if (model.canStartExport && !inspectingExport) {
                    selectedSaveDateMode = saveOptions.confirm()
                    showSaveOptions = false
                    beginExportAfterReview()
                }
            },
            onDismiss = {
                showSaveOptions = false
            },
        )
    }

    if (exportingId != null && cancelTargetId == exportingId) {
        ExportCancelDialog(
            canCancel = !model.isFinalizing,
            onCancel = {
                cancelTargetId = null
                ExportWorkMonitor.cancel(exportingId)
            },
            onDismiss = { cancelTargetId = null },
        )
    }

    if (showLastSettings) {
        LastSettingsDialog(
            settings = settings,
            dateMode = selectedSaveDateMode,
            onDateChange = { selectedSaveDateMode = it },
            onDismiss = { showLastSettings = false },
        )
    }

    if (inspectingExport) ExportInspectionDialog(
        progress = model.inspectionProgress, onCancel = model::cancelExportInspection,
    )
    exportReview?.takeIf {
        !it.autoStart && model.page == QuickCutPage.EDITOR && model.timeline == it.timeline
    }?.let { review ->
        fun saveSuggested(suggestion: com.hebi.quickcut.media.FastCutSuggestion?): (() -> Unit)? {
            if (suggestion == null || review.retryingFastExport) return null
            return { model.commitExportReview(context, review, ExportMode.FAST_ONLY, suggestion) }
        }
        ExportModeDialog(
            requested = review.timeline,
            assessment = if (review.retryingFastExport) review.assessment.copy(
                explanation = model.exportDiagnostics.explanation().ifBlank {
                    "고속 복사를 완료하지 못했습니다. 세부 원인은 확인할 수 없습니다."
                },
            ) else review.assessment,
            retryingFastExport = review.retryingFastExport,
            canSave = model.canStartExport,
            onAllowReencode = { model.commitExportReview(context, review, ExportMode.ALLOW_REENCODE) },
            onSuggestedCut = saveSuggested(review.assessment.suggestion),
            onLessTrim = saveSuggested(review.assessment.lessTrimSuggestion),
            onDismiss = model::dismissExportReview,
        )
    }

    pendingOriginalAction?.let { action ->
        OriginalActionEnableDialog(action,
            onConfirm = {
                settings.saveOriginalAction(action)
                pendingOriginalAction = null
            },
            onDismiss = { pendingOriginalAction = null },
        )
    }

    model.errorMessage?.let { message ->
        TaskErrorDialog(message, model::dismissError, onHelp = showGuide)
    }

    if (model.showExitConfirmation) {
        AlertDialog(
            onDismissRequest = model::hideExitConfirmation,
            title = { QuickCutDialogHeading("편집을 종료할까요?") },
            text = {
                CutInfoSection(
                    title = "편집 내용 확인",
                    message = "저장하지 않은 편집 내용이 사라집니다. 원본 영상은 삭제되지 않습니다.",
                    caution = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = model::discardEditing,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = CutShape,
                ) { Text("나가기") }
            },
            dismissButton = {
                TextButton(onClick = model::hideExitConfirmation, shape = CutShape,
                    modifier = Modifier.heightIn(min = 48.dp)) { Text("계속 편집") }
            },
            containerColor = palette.panel,
            shape = CutDialogShape,
        )
    }

    if (activeGuide != null && !ExportWorkMonitor.isRunning &&
        model.page != QuickCutPage.EXPORTING && !model.isRecoveringExport &&
        !model.hasUnresolvedExport && !batchModel.isRunning && !batchModel.isRecovering &&
        !extractionModel.busy && !inspectingExport) {
        ScreenGuideDialog(screenId = activeGuide!!, onDismiss = { activeGuide = null })
    }
}

@Composable
private fun StartScreen(
    checkForUpdate: (suspend () -> ProductionUpdate)?,
    onQuick: () -> Unit,
    onSelect: () -> Unit,
    onBatch: () -> Unit,
    onExtraction: () -> Unit,
    canRestore: Boolean,
    onRestore: () -> Unit,
    quickSettings: QuickTrimSettings,
    dateMode: SaveDateMode,
    themeMode: QuickCutThemeMode,
    onThemeModeChange: (QuickCutThemeMode) -> Unit,
    onPreferences: () -> Unit,
    onLicenses: () -> Unit,
    projects: List<com.hebi.quickcut.editor.SavedProject>,
    onOpenProject: (String) -> Unit,
    onDeleteProject: (String) -> String?,
    onGallery: () -> Unit,
    onHelp: (String) -> Unit = {},
) {
    StudioStartScreen(
        checkForUpdate = checkForUpdate,
        onQuick = onQuick, onSelect = onSelect, onBatch = onBatch,
        onExtraction = onExtraction,
        canRestore = canRestore, onRestore = onRestore,
        quickSettings = quickSettings, dateMode = dateMode,
        themeMode = themeMode, onThemeModeChange = onThemeModeChange,
        onPreferences = onPreferences, onLicenses = onLicenses,
        projects = projects,
        onOpenProject = onOpenProject,
        onDeleteProject = onDeleteProject,
        onGallery = onGallery,
        onHelp = onHelp,
    )
}

@Composable
private fun LastSettingsDialog(
    settings: QuickCutSettings,
    dateMode: SaveDateMode,
    onDateChange: (SaveDateMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalCutPalette.current
    val initial = remember(settings) { settings.loadQuick() }
    var headText by rememberSaveable(initial) {
        mutableStateOf((initial.leadingMs / 1_000.0).toString().removeSuffix(".0"))
    }
    var tailText by rememberSaveable(initial) {
        mutableStateOf((initial.trailingMs / 1_000.0).toString().removeSuffix(".0"))
    }
    var mute by rememberSaveable(initial) { mutableStateOf(initial.muteAudio) }
    var chosenDate by rememberSaveable(dateMode) { mutableStateOf(dateMode) }
    fun timeValue(input: String): Long? =
        TrimInput.millisValue(input)?.takeIf { it <= 86_400_000L }
    val head = timeValue(headText)
    val tail = timeValue(tailText)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { QuickCutDialogHeading("마지막 사용 설정") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CutInfoSection(
                    title = "빠른 편집 기본값",
                    message = "새 영상 선택 시 적용됩니다. 기존 영상은 변경되지 않습니다.",
                )
                OutlinedTextField(
                    value = headText,
                    onValueChange = { headText = it.take(12) },
                    label = { Text("앞부분 자르기 (초)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                )
                OutlinedTextField(
                    value = tailText,
                    onValueChange = { tailText = it.take(12) },
                    label = { Text("뒷부분 자르기 (초)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                )
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable { mute = !mute },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = mute, onCheckedChange = { mute = it })
                    Text("영상 음소거")
                }
                CutChoiceDropdown(
                    label = "저장 날짜",
                    selected = chosenDate,
                    options = listOf(
                        CutChoice(SaveDateMode.ORIGINAL, "원본 날짜 유지"),
                        CutChoice(SaveDateMode.CURRENT, "현재 날짜 저장"),
                    ),
                    onSelected = { chosenDate = it },
                )
                CutInfoSection(
                    title = "원본 보호",
                    message = "원본 휴지통 이동·영구 삭제는 자동 설정하지 않습니다.",
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    settings.saveQuick(QuickTrimSettings(head!!, tail!!, mute))
                    onDateChange(chosenDate)
                    onDismiss()
                },
                enabled = head != null && tail != null,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = CutShape,
            ) { Text("설정 저장") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = CutShape,
                modifier = Modifier.heightIn(min = 48.dp)) { Text("취소") }
        },
        containerColor = palette.panel,
        shape = CutDialogShape,
    )
}

// A rotation restores both the approved quality and any unconfirmed dialog edits.
// Original-file permission is intentionally outside this state.
internal class SaveOptionState(
    date: SaveDateMode,
    confirmed: ExportQualitySettings = ExportQualitySettings(),
    draft: ExportQualitySettings = confirmed,
) {
    var draftDate by mutableStateOf(date)
    var draftQuality by mutableStateOf(draft)
    var quality by mutableStateOf(confirmed)
        private set

    fun begin(date: SaveDateMode) {
        draftDate = date
        draftQuality = quality
    }

    fun confirm(): SaveDateMode {
        quality = draftQuality
        return draftDate
    }

    fun resetQuality() {
        quality = ExportQualitySettings()
        draftQuality = quality
    }
}

private val saveOptionSaver = listSaver<SaveOptionState, String>(
    save = { listOf(it.draftDate.name) + it.quality.savedNames() + it.draftQuality.savedNames() },
    restore = { values ->
        if (values.size != 7) return@listSaver null
        val date = SaveDateMode.entries.find { it.name == values[0] } ?: return@listSaver null
        val confirmed = restoreQuality(values.subList(1, 4)) ?: return@listSaver null
        val draft = restoreQuality(values.subList(4, 7)) ?: return@listSaver null
        SaveOptionState(date, confirmed, draft)
    },
)

@Composable
internal fun rememberSaveOptionState(date: SaveDateMode): SaveOptionState =
    rememberSaveable(saver = saveOptionSaver) { SaveOptionState(date) }

@Composable
internal fun RestoreRecoveryDialog(
    notice: String,
    canReconnect: Boolean,
    onRetry: () -> Unit,
    onReconnect: () -> Unit,
    onDismiss: () -> Unit,
    onResetUnreadable: (() -> Unit)? = null,
    onHelp: (String) -> Unit = {},
) {
    val palette = LocalCutPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { QuickCutDialogHeading("이전 편집 복원") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CutInfoSection(
                    title = "원본 확인 필요",
                    message = notice,
                    caution = true,
                )
                Text("편집 기록은 유지됩니다. 원본 영상에 접근할 수 있으면 다시 시도해 주세요.",
                    color = palette.secondaryText,
                    style = MaterialTheme.typography.bodySmall)
                Text("복원 방법", color = palette.primaryText,
                    style = MaterialTheme.typography.titleSmall)
                if (canReconnect) {
                    Text("원본을 찾을 수 없다면 같은 영상을 다시 선택해 연결할 수 있습니다.",
                        color = palette.secondaryText,
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = onReconnect, shape = CutShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("원본 영상 다시 연결")
                    }
                }
                if (onResetUnreadable != null) {
                    OutlinedButton(onClick = onResetUnreadable, shape = CutShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("손상된 편집 기록 삭제")
                    }
                }
                TextButton(onClick = { onHelp("recovery") },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("restore-help")) {
                    Text("복구 사용법")
                }
                ExportDiagnosticButton()
            }
        },
        confirmButton = {
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp), shape = CutShape) {
                Text("다시 시도")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp), shape = CutShape) {
                Text("닫기")
            }
        },
        containerColor = palette.panel, shape = CutDialogShape,
    )
}

@Composable
internal fun ImportingStatus(onCancel: () -> Unit) {
    BackHandler(onBack = onCancel)
    CenterStatus("영상 불러오는 중", "선택한 파일을 확인하고 있습니다.", null, onCancel)
}

@Composable
internal fun CenterStatus(
    title: String,
    subtitle: String,
    progress: Int?,
    onCancel: (() -> Unit)? = null,
) {
    val palette = LocalCutPalette.current
    Column(
        modifier = Modifier.fillMaxSize().background(palette.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = CutSpacing.lg, vertical = CutSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth()
                .background(palette.surface, CutPanelShape)
                .border(1.dp, palette.border, CutPanelShape)
                .padding(CutSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(CutSpacing.lg),
        ) {
            Text(
                if (title.contains("불러오는")) "영상 불러오기" else "영상 내보내기",
                color = palette.secondaryText,
                style = MaterialTheme.typography.labelLarge,
            )
            Text(title, color = palette.primaryText,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.testTag("ui05b-export-stage"))
            if (progress == null) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().testTag("ui05b-export-progress"),
                    color = palette.accent,
                )
                Text("처리 중",
                    color = palette.primaryText,
                    style = MaterialTheme.typography.bodyMedium)
                Text("진행률을 확인할 수 없는 단계입니다.",
                    color = palette.secondaryText,
                    style = MaterialTheme.typography.bodySmall)
            } else {
                val actualProgress = progress.coerceIn(0, 100)
                Text("$actualProgress%",
                    color = palette.primaryText,
                    style = MaterialTheme.typography.headlineMedium)
                LinearProgressIndicator(
                    progress = { actualProgress / 100f },
                    modifier = Modifier.fillMaxWidth().testTag("ui05b-export-progress"),
                    color = palette.accent,
                )
                Text("현재 처리 단계의 진행률",
                    color = palette.secondaryText,
                    style = MaterialTheme.typography.bodySmall)
            }
            Text(subtitle, color = palette.secondaryText,
                style = MaterialTheme.typography.bodySmall)
        }
        if (onCancel != null) {
            Spacer(Modifier.height(CutSpacing.xl))
            OutlinedButton(
                onClick = onCancel,
                shape = CutShape,
                modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth()
                    .heightIn(min = CutSizes.primaryButton),
            ) { Text("취소") }
        }
    }
}

@Composable
internal fun CompletedScreen(
    videoUri: String?,
    onOpen: () -> Unit,
    onNew: () -> Unit,
    onShare: () -> Unit,
    originalAction: OriginalAction,
    savedDateMode: SaveDateMode,
    exportReport: ExportReport?,
    originalStatus: OriginalActionStatus,
    originalCount: Int,
    onRetryOriginalAction: () -> Unit,
) {
    val palette = LocalCutPalette.current
    val actionLabel = if (originalAction == OriginalAction.TRASH) "휴지통 이동" else "영구 삭제"
    val originalStatusText = when {
        originalAction == OriginalAction.KEEP -> "원본 유지"
        originalStatus == OriginalActionStatus.READY ||
            originalStatus == OriginalActionStatus.CONFIRMING ->
            "원본 " + originalCount + "개 " + actionLabel + " 확인 대기 중"
        originalStatus == OriginalActionStatus.SYSTEM_PROMPT ->
            "Android 원본 처리 승인 대기 중"
        originalStatus == OriginalActionStatus.COMPLETED ->
            "원본 " + originalCount + "개 " + actionLabel + " 완료"
        originalStatus == OriginalActionStatus.SKIPPED ->
            "원본은 삭제하지 않고 유지했습니다."
        originalStatus == OriginalActionStatus.UNSUPPORTED ->
            "원본 처리를 지원하지 않아 파일을 유지했습니다."
        else -> "원본 유지"
    }

    Column(
        modifier = Modifier.fillMaxSize().background(palette.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = CutSpacing.lg, vertical = CutSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CutSpacing.lg),
    ) {
        Column(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(CutSpacing.xs),
        ) {
            Text("저장 완료", color = palette.primaryText,
                style = MaterialTheme.typography.headlineMedium)
            Text("영상이 기기 갤러리에 저장되었습니다.",
                color = palette.secondaryText,
                style = MaterialTheme.typography.bodyMedium)
        }

        if (videoUri != null) {
            Column(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                    .testTag("ui05b-completed-result"),
                verticalArrangement = Arrangement.spacedBy(CutSpacing.sm),
            ) {
                Text("저장된 영상 미리보기", color = palette.primaryText,
                    style = MaterialTheme.typography.titleMedium)
                ClipThumbnail(
                    uri = videoUri,
                    timeMs = 0L,
                    modifier = Modifier.fillMaxWidth().height(196.dp)
                        .clip(CutShape).border(1.dp, palette.border, CutShape),
                )
            }
        }

        Column(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                .testTag("ui05b-completed-actions"),
            verticalArrangement = Arrangement.spacedBy(CutSpacing.md),
        ) {
            Button(
                onClick = onOpen,
                enabled = videoUri != null,
                modifier = Modifier.fillMaxWidth().heightIn(min = CutSizes.primaryButton),
                shape = CutShape,
            ) {
                Icon(CutIcons.Preview, contentDescription = null,
                    modifier = Modifier.size(CutSizes.icon))
                Spacer(Modifier.width(CutSpacing.sm))
                Text("갤러리에서 열기", fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = onShare,
                enabled = videoUri != null,
                modifier = Modifier.fillMaxWidth().heightIn(min = CutSizes.primaryButton),
                shape = CutShape,
            ) {
                Icon(CutIcons.Share, contentDescription = null,
                    modifier = Modifier.size(CutSizes.icon))
                Spacer(Modifier.width(CutSpacing.sm))
                Text("영상 공유")
            }
        }

        Column(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                .background(palette.surface, CutPanelShape)
                .border(1.dp, palette.border, CutPanelShape)
                .padding(CutSpacing.lg)
                .testTag("ui05b-completed-facts"),
            verticalArrangement = Arrangement.spacedBy(CutSpacing.sm),
        ) {
            Text("출력 결과", color = palette.primaryText,
                style = MaterialTheme.typography.titleMedium)
            Text("저장 위치 · 기기 갤러리",
                color = palette.secondaryText,
                style = MaterialTheme.typography.bodyMedium)
            Text(
                if (savedDateMode == SaveDateMode.ORIGINAL) "날짜 설정 · 원본 날짜 유지"
                else "날짜 설정 · 현재 날짜 저장",
                color = palette.secondaryText,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(exportReportText(exportReport),
                color = palette.secondaryText,
                style = MaterialTheme.typography.bodySmall)
            if (videoUri != null) CompletedExportFacts(videoUri)
            ExportDiagnosticButton()
        }

        Column(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                .background(palette.surface, CutPanelShape)
                .border(1.dp, palette.border, CutPanelShape)
                .padding(CutSpacing.lg)
                .testTag("ui05b-original-status"),
            verticalArrangement = Arrangement.spacedBy(CutSpacing.sm),
        ) {
            Text("원본 영상 처리", color = palette.primaryText,
                style = MaterialTheme.typography.titleMedium)
            Text(
                originalStatusText,
                color = palette.secondaryText,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (originalAction != OriginalAction.KEEP &&
                originalStatus == OriginalActionStatus.SKIPPED) {
                OutlinedButton(
                    onClick = onRetryOriginalAction,
                    modifier = Modifier.fillMaxWidth().heightIn(min = CutSizes.touchTarget),
                    shape = CutShape,
                ) { Text("원본 " + actionLabel + " 다시 요청") }
            }
        }

        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
            OutlinedButton(
                onClick = onNew,
                modifier = Modifier.fillMaxWidth().heightIn(min = CutSizes.primaryButton),
                shape = CutShape,
            ) { Text("새 영상 편집") }
        }
    }
}

