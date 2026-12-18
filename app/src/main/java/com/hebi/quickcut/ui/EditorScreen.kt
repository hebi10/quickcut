package com.hebi.quickcut.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.hebi.quickcut.R
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.EditorViewModel
import com.hebi.quickcut.editor.TrimInput
import com.hebi.quickcut.editor.TrimInput.secondsText
import com.hebi.quickcut.editor.VideoClip
import com.hebi.quickcut.editor.formatTime
import com.hebi.quickcut.media.ExportStage
import com.hebi.quickcut.media.MediaOperationDiagnostics
import kotlinx.coroutines.CancellationException
import com.hebi.quickcut.media.CompositionFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToLong

private data class ActionItem(
    val key: String,
    val text: String,
    val icon: ImageVector,
)

private val actions = listOf(
    ActionItem("trim", "자르기", CutIcons.Trim),
    ActionItem("split", "분할", CutIcons.Split),
    ActionItem("move", "순서", CutIcons.Reorder),
    ActionItem("mute", "음소거", CutIcons.Mute),
    ActionItem("crop", "비율·크롭", CutIcons.Crop),
    ActionItem("audio", "오디오", CutIcons.Volume),
    ActionItem("text", "텍스트", CutIcons.Text),
    ActionItem("delete", "삭제", CutIcons.Delete),
)

/** Keep whole rows on screen, including the final action, at the user's text size. */
internal object EditorToolLayout {
    fun columns(contentWidth: Dp, fontScale: Float): Int {
        val itemWidth = 68.dp * fontScale.coerceAtLeast(1f)
        val gap = CutSpacing.xs
        fun fits(count: Int) = contentWidth >= itemWidth * count.toFloat() + gap * (count - 1).toFloat()
        return when {
            fits(8) -> 8
            fits(4) -> 4
            fits(2) -> 2
            else -> 1
        }
    }
}

@OptIn(UnstableApi::class, ExperimentalApi::class)
@Composable
fun EditorScreen(
    model: EditorViewModel,
    addVideos: () -> Unit,
    save: () -> Unit,
    onHelp: (String) -> Unit = {},
    onSaveProject: (() -> Unit)? = null,
) {
    val palette = LocalCutPalette.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val player = remember(context) { CompositionPlayer.Builder(context.applicationContext).build() }
    var showTrim by rememberSaveable { mutableStateOf(false) }
    val stripState = rememberSaveableStateHolder()
    var showMove by rememberSaveable { mutableStateOf(false) }
    var showDelete by rememberSaveable { mutableStateOf(false) }
    var showCrop by rememberSaveable { mutableStateOf(false) }
    var showAudio by rememberSaveable { mutableStateOf(false) }
    var showText by rememberSaveable { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    val selectedClip = model.selectedClip
    // Keep raw drafts above adaptive layout branches. Showing the keyboard can replace the
    // compact/normal TrimEditor instance while the user is still editing the same clip.
    var trimStartText by rememberSaveable(showTrim, selectedClip?.id, selectedClip?.uri,
        selectedClip?.startMs, selectedClip?.endMs) {
        mutableStateOf(selectedClip?.let { secondsText(it.startMs) }.orEmpty())
    }
    var trimEndText by rememberSaveable(showTrim, selectedClip?.id, selectedClip?.uri,
        selectedClip?.startMs, selectedClip?.endMs) {
        mutableStateOf(selectedClip?.let { secondsText(it.endMs) }.orEmpty())
    }
    val onTrimDraftChange: (String, String) -> Unit = { start, end ->
        trimStartText = start
        trimEndText = end
    }
    // As with one slider drag, all keystrokes in a field share the original layers,
    // fades and undo checkpoint, even when an intermediate time is a valid trim.
    var timeEntryStart by remember(model) { mutableStateOf<EditTimeline?>(null) }
    fun beginTimeEntry() {
        if (timeEntryStart == null) {
            timeEntryStart = model.timeline
            model.beginTrim()
        }
    }
    fun finishTimeEntry() {
        if (timeEntryStart != null) {
            timeEntryStart = null
            model.finishTrim()
        }
    }
    fun beginHandleTrim() {
        finishTimeEntry()
        model.beginTrim()
    }
    DisposableEffect(model) {
        onDispose { finishTimeEntry() }
    }
    val timeEntryChanged = timeEntryStart?.let { it != model.timeline } == true
    val preview = remember(player, model) {
        EditorPreviewCoordinator(
            object : EditorPreviewPlayback {
                override val positionMs get() = player.currentPosition
                override val playing get() = player.isPlaying
                override val ended get() = player.playbackState == Player.STATE_ENDED
                override fun pause() = player.pause()
                override fun play() = player.play()
                override fun stop() = player.stop()
                override fun seekTo(positionMs: Long) = player.seekTo(positionMs)
                override fun replace(timeline: EditTimeline, positionMs: Long) {
                    player.setComposition(CompositionFactory.from(timeline), positionMs)
                    player.prepare()
                }
            },
            timeline = { model.timeline },
            modelPosition = { model.playPositionMs },
            publishPosition = model::seek,
            initiallyActive = false,
        )
    }
    var previewFailure by remember(player) { mutableStateOf<String?>(null) }
    val reportPreviewFailure: (Exception) -> Unit = { error ->
        preview.playbackFailed()
        MediaOperationDiagnostics.recordFailure(context, ExportStage.PREVIEWING, error,
            model.timeline.clips.map { it.uri }.distinct().size)
        previewFailure = MediaOperationDiagnostics.message(ExportStage.PREVIEWING, error)
    }
    val retryPreview: () -> Unit = {
        if (previewCanLoadMedia(lifecycleOwner)) {
            try {
                // Clear before prepare, so a synchronous new error remains visible.
                previewFailure = null
                preview.retryPlayback()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                reportPreviewFailure(error)
            }
        }
    }
    val previewActive = rememberPreviewActive(preview,
        onStopped = model::saveSessionOnStop, onError = reportPreviewFailure)
    SideEffect { preview.onModelChanged() }

    DisposableEffect(player, model, preview) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                reportPreviewFailure(error)
            }
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (player.playerError != null) preview.playbackFailed()
                else if (!playing) preview.synchronizePosition()
            }
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (player.playerError != null) preview.playbackFailed()
                else preview.synchronizePosition()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) previewFailure = null
                if (player.playerError != null) preview.playbackFailed()
                else if (playbackState == Player.STATE_ENDED) preview.synchronizePosition()
            }
        }
        player.addListener(listener)
        onDispose {
            preview.setActive(false)
            player.removeListener(listener)
            player.release()
        }
    }

    val timeline = model.timeline
    LaunchedEffect(preview, timeline, previewActive) {
        if (!previewActive) return@LaunchedEffect
        preview.onModelChanged()
        if (!timeline.isEmpty) delay(160)
        try {
            if (!previewCanLoadMedia(lifecycleOwner)) {
                preview.setActive(false)
                return@LaunchedEffect
            }
            preview.replaceTimeline(timeline)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            reportPreviewFailure(error)
        }
    }

    LaunchedEffect(preview) {
        while (isActive) {
            delay(120)
            if (player.isPlaying) preview.synchronizePosition()
        }
    }

    val onSeek: (Long) -> Unit = preview::seek
    val onSelect: (Long) -> Unit = { id ->
        finishTimeEntry()
        if (id != model.selectedId && model.timeline.clipAt(id) != null)
            model.setTrimInputValidity(true)
        model.selectClip(id)
        preview.seek(model.playPositionMs)
    }
    val onClipMoved: (Long, Int) -> Unit = { id, direction ->
        finishTimeEntry()
        model.moveClip(id, direction)
    }
    val onClipTrimmed: (Long, Long, Long) -> Unit = { id, start, end ->
        model.trimClip(id, start, end)
    }
    val onAction: (String) -> Unit = { key ->
        finishTimeEntry()
        when (key) {
            "trim" -> {
                model.setTrimInputValidity(true)
                showTrim = !showTrim
            }
            "split" -> {
                preview.pause()
                model.splitSelected()
            }
            "delete" -> showDelete = true
            "move" -> showMove = true
            "mute" -> model.toggleMute()
            "crop" -> { preview.pause(); showCrop = true }
            "audio" -> { preview.pause(); showAudio = true }
            "text" -> { preview.pause(); showText = true }
        }
    }
    val previewPlaying = isPlaying
    val onPlay: () -> Unit = {
        if (previewFailure != null) retryPreview() else preview.togglePlayback(playingAtRender = previewPlaying)
    }

    if (showAudio && selectedClip != null) {
        AudioEditorScreen(
            clip = selectedClip,
            onApply = { audio, muted ->
                model.applyAudioAdjustment(selectedClip.id, audio, muted)
                showAudio = false
            },
            onCancel = { showAudio = false },
            onHelp = onHelp,
        )
        return
    }
    if (showText && selectedClip != null) {
        TextEditorScreen(
            clip = selectedClip,
            onApply = { layers ->
                model.applyTextLayers(selectedClip.id, layers)
                showText = false
            },
            onCancel = { showText = false },
            onHelp = onHelp,
        )
        return
    }

    if (showCrop && selectedClip != null) {
        CropEditorScreen(
            clip = selectedClip,
            onApply = { region ->
                model.applyCrop(selectedClip.id, region)
                showCrop = false
            },
            onCancel = { showCrop = false },
            onHelp = onHelp,
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize().background(palette.background)) {
        EditorHeader(
            onBack = { finishTimeEntry(); model.requestExit() },
            onAdd = { finishTimeEntry(); addVideos() },
            onSave = { if (model.canStartExport) { finishTimeEntry(); preview.pause(); save() } },
            onUndo = { finishTimeEntry(); model.undo() },
            onRedo = { finishTimeEntry(); model.redo() },
            canUndo = model.canUndo || timeEntryChanged,
            canRedo = model.canRedo && !timeEntryChanged,
            canSave = model.canStartExport,
            onHelp = { onHelp("editor") },
            onSaveProject = onSaveProject?.let { saveProject -> { finishTimeEntry(); saveProject() } },
        )
        if (model.timeline.isEmpty) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(painterResource(R.drawable.quickcut_new_edit),
                    contentDescription = null, modifier = Modifier.size(108.dp),
                    colorFilter = ColorFilter.tint(palette.secondaryAccent))
                Text("편집할 영상이 없습니다.", color = palette.primaryText,
                    style = MaterialTheme.typography.titleMedium)
                Text("실행을 취소하거나 다른 영상을 추가할 수 있습니다.",
                    color = palette.secondaryText)
                Button(onClick = addVideos, shape = CutShape,
                    modifier = Modifier.heightIn(min = 52.dp)) { Text("영상 추가") }
            }
            return@Column
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val availableWidth = maxWidth
            val density = LocalDensity.current
            val keyboardInset = (WindowInsets.ime.getBottom(density) -
                WindowInsets.navigationBars.getBottom(density)).coerceAtLeast(0)
            val keyboardVisible = keyboardInset > 0
            // IME resize must not replace the focused field with another layout's instance.
            val layoutHeight = maxHeight + with(density) { keyboardInset.toDp() }
            val compactLandscape = availableWidth >= 500.dp && layoutHeight < 480.dp
            val wide = availableWidth >= 840.dp && availableWidth / density.fontScale >= 700.dp &&
                !compactLandscape
            val toolsScroll = rememberScrollState()
            LaunchedEffect(showTrim, previewFailure) {
                if (showTrim || previewFailure != null) toolsScroll.scrollTo(0)
            }

            val strip: @Composable (Boolean) -> Unit = { hint ->
                // Zoom and horizontal scroll survive opening the keyboard or a clip tool.
                stripState.SaveableStateProvider("editor-timeline") {
                    TimelineStrip(
                        timeline = model.timeline,
                        selectedId = model.selectedId,
                        playheadMs = model.playPositionMs,
                        onSelect = onSelect,
                        onMove = onClipMoved,
                        onTrim = onClipTrimmed,
                        onTrimStart = ::beginHandleTrim,
                        onTrimEnd = model::finishTrim,
                        showHint = hint,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            val controls: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier.background(palette.surface)) {
                    previewFailure?.let { PreviewRecoveryNotice(it, onRetry = retryPreview) }
                    if (!wide && !keyboardVisible) {
                        strip(!compactLandscape && !showTrim && layoutHeight >= 480.dp)
                    }
                    if (showTrim && selectedClip != null) {
                        TrimEditor(
                            selectedClip, trimStartText, trimEndText, onTrimDraftChange,
                            model::trimSelected, ::beginHandleTrim, model::finishTrim,
                            ::beginTimeEntry, ::finishTimeEntry, model::setTrimInputValidity,
                            onSnap = { clip, start, end ->
                                finishTimeEntry()
                                model.snapTrim(clip, start, end)
                            },
                            onClose = { onAction("trim") },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = CutSpacing.md),
                        )
                    }
                    ToolButtons(selectedClip, model, onAction, showTrim)
                    FirstVisitGuideBanner("editor", onHelp)
                }
            }
            val renderPreview: @Composable (Modifier) -> Unit = { modifier ->
                PreviewPanel(
                    player = player,
                    playing = previewPlaying,
                    timelineDuration = model.timeline.totalDurationMs,
                    currentPosition = model.playPositionMs,
                    onPlay = onPlay,
                    onSeek = onSeek,
                    modifier = modifier,
                    compact = compactLandscape || layoutHeight < 540.dp,
                )
            }

            val minimumPreview = 120.dp + 74.dp * density.fontScale.coerceAtLeast(1f)
            if (wide || compactLandscape) {
                // A short landscape window cannot fit a timeline *under* the preview.
                // Put it in the scrollable tool pane. Tablets keep the full-width strip.
                val paneWidth = if (wide) 336.dp else minOf(360.dp, availableWidth * 0.48f)
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        BoxWithConstraints(
                            Modifier.weight(1f).fillMaxHeight().padding(horizontal = CutSpacing.sm),
                        ) {
                            val height = maxOf(maxHeight, minimumPreview)
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                renderPreview(Modifier.fillMaxWidth().height(height))
                            }
                        }
                        controls(Modifier.width(paneWidth).fillMaxHeight().verticalScroll(toolsScroll))
                    }
                    if (wide && !keyboardVisible) strip(true)
                }
            } else {
                // Let secondary operations scroll before the video or trim handles collapse.
                val scrollTogether = layoutHeight < minimumPreview + 180.dp
                val previewReserve = if (showTrim) minimumPreview else maxOf(228.dp, minimumPreview)
                val controlsHeight = if (keyboardVisible) maxHeight
                    else maxOf(180.dp, maxHeight - previewReserve)
                val scroll = Modifier.verticalScroll(toolsScroll)
                Column(Modifier.fillMaxSize().then(if (scrollTogether) scroll else Modifier)) {
                    val previewSize = when {
                        keyboardVisible -> Modifier.height(0.dp).clipToBounds()
                        scrollTogether -> Modifier.height(minimumPreview)
                        else -> Modifier.weight(1f)
                    }
                    renderPreview(previewSize.fillMaxWidth().padding(horizontal = CutSpacing.sm))
                    val toolSize = if (scrollTogether) Modifier
                        else Modifier.heightIn(max = controlsHeight).then(scroll)
                    controls(Modifier.fillMaxWidth().then(toolSize))
                }
            }
        }
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { QuickCutDialogHeading("클립을 삭제할까요?") },
            text = {
                CutInfoSection(
                    title = "클립 삭제",
                    message = "선택한 구간만 편집 목록에서 제거합니다. 원본 영상은 삭제되지 않습니다.",
                    caution = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        model.deleteSelected()
                        showDelete = false
                    },
                    shape = CutShape,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("삭제") }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false }, shape = CutShape,
                    modifier = Modifier.heightIn(min = 48.dp)) { Text("취소") }
            },
            containerColor = palette.panel,
            shape = CutDialogShape,
        )
    }

    if (showMove) {
        val index = model.timeline.clips.indexOfFirst { it.id == model.selectedId }
        AlertDialog(
            onDismissRequest = { showMove = false },
            title = { QuickCutDialogHeading("클립 순서 변경") },
            text = { Text("선택한 클립을 앞이나 뒤로 이동합니다.") },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = index > 0,
                        onClick = { model.moveSelected(-1); showMove = false },
                        shape = CutShape,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("앞으로") }
                    Button(
                        enabled = index >= 0 && index < model.timeline.clips.lastIndex,
                        onClick = { model.moveSelected(1); showMove = false },
                        shape = CutShape,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("뒤로") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showMove = false }, shape = CutShape,
                    modifier = Modifier.heightIn(min = 48.dp)) { Text("닫기") }
            },
            containerColor = palette.panel,
            shape = CutDialogShape,
        )
    }
}

@Composable
private fun EditorHeader(
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onSave: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    canUndo: Boolean,
    canRedo: Boolean,
    canSave: Boolean,
    onHelp: () -> Unit,
    onSaveProject: (() -> Unit)?,
) {
    val palette = LocalCutPalette.current
    BoxWithConstraints(Modifier.fillMaxWidth()
        .background(palette.surface)
        .padding(horizontal = CutSpacing.sm)) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val extraNarrow = maxWidth / fontScale < 230.dp
        val singleRow = maxWidth >= (if (onSaveProject == null) 460.dp else 590.dp) * fontScale
        val historyActions: @Composable () -> Unit = {
            IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.size(48.dp)) {
                Icon(CutIcons.Undo, contentDescription = "실행 취소")
            }
            IconButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.size(48.dp)) {
                Icon(CutIcons.Redo, contentDescription = "다시 실행")
            }
            IconButton(onClick = onAdd, modifier = Modifier.size(48.dp)) {
                Icon(CutIcons.Add, contentDescription = "영상 추가")
            }
        }
        val projectButton: @Composable () -> Unit = {
            if (onSaveProject != null) {
                TextButton(
                    onClick = onSaveProject,
                    shape = CutShape,
                    contentPadding = PaddingValues(horizontal = CutSpacing.sm),
                    modifier = Modifier.heightIn(min = CutSizes.touchTarget)
                        .testTag("editor-save-project"),
                ) {
                    Text("편집 내용 저장", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        val videoButton: @Composable () -> Unit = {
            Button(
                onClick = onSave, enabled = canSave,
                modifier = Modifier.heightIn(min = CutSizes.touchTarget),
                shape = CutShape,
                contentPadding = PaddingValues(horizontal = CutSpacing.md),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent, contentColor = palette.onAccent,
                ),
            ) {
                Text("영상 저장", style = MaterialTheme.typography.labelLarge)
            }
        }
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = CutSizes.appBar),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(CutSizes.touchTarget)) {
                    Icon(CutIcons.Back, contentDescription = "편집 종료")
                }
                Text("상세 편집", color = palette.primaryText,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f))
                if (singleRow) {
                    historyActions()
                    projectButton()
                }
                IconButton(onClick = onHelp, modifier = Modifier.size(CutSizes.touchTarget)
                    .testTag("editor-help")) {
                    Icon(CutIcons.Info, contentDescription = "상세 편집 사용법")
                }
                if (!extraNarrow) videoButton()
            }
            if (!singleRow) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    historyActions()
                    Spacer(Modifier.weight(1f))
                    if (!extraNarrow) projectButton()
                }
                if (extraNarrow) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { projectButton() }
                        videoButton()
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class, ExperimentalApi::class)
@Composable
private fun PreviewPanel(
    player: CompositionPlayer,
    playing: Boolean,
    timelineDuration: Long,
    currentPosition: Long,
    onPlay: () -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier,
    compact: Boolean,
) {
    val palette = LocalCutPalette.current
    Column(modifier.background(palette.background)) {
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth()
                .clip(CutShape).background(Color.Black)
                .border(1.dp, palette.border, CutShape),
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        this.player = player
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                    }
                },
                update = { view -> view.player = player },
                modifier = Modifier.fillMaxSize(),
            )
            if (!playing) {
                IconButton(
                    onClick = onPlay,
                    modifier = Modifier.size(64.dp)
                        .background(Color.Black.copy(alpha = 0.62f), CircleShape)
                        .testTag("editor-preview-overlay-play"),
                ) {
                    Icon(CutIcons.Play,
                        contentDescription = "미리보기 중앙 재생",
                        tint = Color.White, modifier = Modifier.size(36.dp))
                }
            }
        }
        PreviewPlaybackControls(playing, timelineDuration, currentPosition, onPlay, onSeek,
            modifier = Modifier.padding(vertical = if (compact) 0.dp else 4.dp))
    }
}

/** Both previews use result-relative positions from EditorPreviewCoordinator. */
@Composable
internal fun PreviewPlaybackControls(
    playing: Boolean,
    timelineDuration: Long,
    currentPosition: Long,
    onPlay: () -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalCutPalette.current
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        IconButton(onClick = onPlay, modifier = Modifier.size(48.dp)) {
            Icon(if (playing) CutIcons.Pause else CutIcons.Play,
                contentDescription = if (playing) "일시정지" else "재생")
        }
        Column(Modifier.weight(1f).padding(end = CutSpacing.sm)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compactTime = maxWidth < 250.dp || LocalDensity.current.fontScale >= 1.5f
                if (compactTime) {
                    Column(verticalArrangement = Arrangement.spacedBy(CutSpacing.xs)) {
                        Text("현재 " + formatTime(currentPosition),
                            color = palette.primaryText,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.testTag("editor-playback-time"))
                        Text("전체 " + formatTime(timelineDuration),
                            color = palette.secondaryText,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace)
                    }
                } else {
                    Row(Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("현재 " + formatTime(currentPosition),
                            color = palette.primaryText,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.testTag("editor-playback-time"))
                        Text("전체 " + formatTime(timelineDuration),
                            color = palette.secondaryText,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace)
                    }
                }
            }
            Slider(
                value = currentPosition.toFloat().coerceIn(0f, timelineDuration.coerceAtLeast(1L).toFloat()),
                onValueChange = { onSeek(it.roundToLong()) },
                valueRange = 0f..timelineDuration.coerceAtLeast(1L).toFloat(),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "결과 미리보기 위치" },
            )
        }
    }
}

@Composable
private fun ToolButtons(
    selected: VideoClip?,
    model: EditorViewModel,
    onAction: (String) -> Unit,
    showTrim: Boolean,
) {
    val palette = LocalCutPalette.current
    val canSplit = model.canSplitSelected
    val hint = when {
        selected == null -> "타임라인에서 편집할 클립을 선택하세요."
        selected.durationUs < TrimInput.MIN_DURATION_MS * 2_000L ->
            "분할하려면 클립이 0.2초 이상이어야 합니다."
        !canSplit -> "분할하려면 재생선을 선택한 클립 안쪽으로 옮기세요."
        !selected.hasAudio -> "원본에 소리가 없어 오디오를 조절할 수 없습니다."
        else -> null
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = CutSpacing.sm)) {
        val scale = LocalDensity.current.fontScale
        val columns = EditorToolLayout.columns(maxWidth, scale)
        val stackSummary = maxWidth / scale < 280.dp
        Column(Modifier.fillMaxWidth().padding(vertical = CutSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(CutSpacing.xs)) {
            if (selected != null) {
                val clipNumber = model.timeline.clips.indexOfFirst { it.id == selected.id } + 1
                val clipLabel: @Composable () -> Unit = {
                    Text(
                        "선택 클립 " + clipNumber + " · " + formatTime(selected.durationMs),
                        style = MaterialTheme.typography.titleSmall, color = palette.primaryText,
                        modifier = Modifier.testTag("ui04a-selected-clip"),
                    )
                }
                val audioLabel: @Composable () -> Unit = {
                    val sound = when {
                        !selected.hasAudio -> "원본 소리 없음"
                        selected.muted -> "원본 소리 음소거"
                        else -> "원본 소리 유지"
                    }
                    Text(sound, style = MaterialTheme.typography.labelMedium,
                        color = palette.secondaryText, modifier = Modifier.testTag("editor-clip-audio"))
                }
                val summary = Modifier.fillMaxWidth().padding(horizontal = CutSpacing.xs)
                if (stackSummary) {
                    Column(summary) {
                        clipLabel()
                        audioLabel()
                    }
                } else {
                    Row(summary, verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
                        Box(Modifier.weight(1f)) { clipLabel() }
                        audioLabel()
                    }
                }
            }
            hint?.let {
                Text(it, color = palette.secondaryText,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = CutSpacing.xs).testTag("editor-tool-hint"))
            }
            actions.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CutSpacing.xs)) {
                    group.forEach { action ->
                        val enabled = selected != null && when (action.key) {
                            "split" -> canSplit
                            "audio", "mute" -> selected.hasAudio
                            else -> true
                        }
                        ToolTile(
                            item = action, enabled = enabled, muted = selected?.muted == true,
                            showTrim = showTrim, onAction = onAction, modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolTile(
    item: ActionItem,
    enabled: Boolean,
    muted: Boolean,
    showTrim: Boolean,
    onAction: (String) -> Unit,
    modifier: Modifier,
) {
    val palette = LocalCutPalette.current
    val restoreSound = item.key == "mute" && muted
    val active = enabled && ((item.key == "trim" && showTrim) || restoreSound)
    val icon = if (restoreSound) CutIcons.Volume else item.icon
    val label = if (restoreSound) "소리 복원" else item.text
    val foreground = if (enabled) palette.primaryText else palette.mutedText
    Column(
        modifier = modifier.heightIn(min = CutSizes.touchTarget)
            .clip(CutShape)
            .background(if (active) palette.accentMuted else Color.Transparent)
            .testTag("editor-tool-${item.key}")
            .semantics {
                if (item.key == "trim" || item.key == "mute") selected = active
            }
            .clickable(enabled = enabled, role = Role.Button) { onAction(item.key) }
            .padding(horizontal = 2.dp, vertical = CutSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = foreground, modifier = Modifier.size(CutSizes.icon))
        Text(label, color = foreground, style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center)
    }
}

@Composable
private fun TrimEditor(
    clip: VideoClip,
    startText: String,
    endText: String,
    onDraftChange: (String, String) -> Unit,
    onTrim: (Long, Long) -> Unit,
    onBeginTrim: () -> Unit,
    onEndTrim: () -> Unit,
    onBeginTimeEntry: () -> Unit,
    onEndTimeEntry: () -> Unit,
    onValidityChange: (Boolean) -> Unit,
    onSnap: (VideoClip, Long, Long) -> Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalCutPalette.current
    fun inputRange(start: String, end: String) {
        val range = TrimInput.selectedRange(start, end, clip.sourceDurationMs)
        onValidityChange(range != null)
        if (range == null) return
        onBeginTimeEntry()
        onTrim(range.startMs, range.endMs)
    }
    val valid = TrimInput.selectedRange(startText, endText, clip.sourceDurationMs) != null
    SideEffect { onValidityChange(valid) }
    Column(modifier.padding(bottom = CutSpacing.sm)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("자르기 범위", color = palette.primaryText,
                style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose, shape = CutShape,
                modifier = Modifier.heightIn(min = CutSizes.touchTarget)) { Text("접기") }
        }
        RangeSlider(
            value = clip.startMs.toFloat()..clip.endMs.toFloat(),
            onValueChange = { range ->
                val start = range.start.roundToLong().coerceIn(0L, clip.sourceDurationMs)
                val end = range.endInclusive.roundToLong().coerceIn(0L, clip.sourceDurationMs)
                if (TrimInput.range(start, end, clip.sourceDurationMs) != null) {
                    onDraftChange(secondsText(start), secondsText(end))
                    onValidityChange(true)
                    onBeginTrim()
                    onTrim(start, end)
                }
            },
            valueRange = 0f..clip.sourceDurationMs.toFloat(),
            onValueChangeFinished = onEndTrim,
            enabled = clip.sourceDurationMs >= TrimInput.MIN_DURATION_MS,
            modifier = Modifier.fillMaxWidth().testTag("detailed-trim-range"),
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val time: @Composable (String, Long) -> Unit = { label, millis ->
                Text(label + " " + formatTime(millis), color = palette.secondaryText,
                    style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
            }
            if (maxWidth / LocalDensity.current.fontScale < 260.dp) {
                Column {
                    time("시작", clip.startMs)
                    time("끝", clip.endMs)
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    time("시작", clip.startMs)
                    time("끝", clip.endMs)
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val changeStart: (String) -> Unit = {
                onDraftChange(it, endText)
                inputRange(it, endText)
            }
            val changeEnd: (String) -> Unit = {
                onDraftChange(startText, it)
                inputRange(startText, it)
            }
            if (maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.5f) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TrimTimeField(startText, changeStart, "시작 시간 (초)", !valid, onEndTimeEntry,
                        Modifier.fillMaxWidth())
                    TrimTimeField(endText, changeEnd, "종료 시간 (초)", !valid, onEndTimeEntry,
                        Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TrimTimeField(startText, changeStart, "시작 시간 (초)", !valid, onEndTimeEntry,
                        Modifier.weight(1f))
                    TrimTimeField(endText, changeEnd, "종료 시간 (초)", !valid, onEndTimeEntry,
                        Modifier.weight(1f))
                }
            }
        }
        if (!valid) {
            Text("시간을 확인해 주세요. 결과 영상은 최소 0.1초 이상이어야 합니다.",
                color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        }
        KeyframeTrimControls(clip, valid, onSnap)
    }
}

@Composable
private fun TrimTimeField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    isError: Boolean,
    onDone: () -> Unit,
    modifier: Modifier,
) {
    var wasFocused by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = isError,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            onDone()
            defaultKeyboardAction(ImeAction.Done)
        }),
        singleLine = true,
        shape = CutShape,
        modifier = modifier.onFocusChanged {
            if (wasFocused && !it.isFocused) onDone()
            wasFocused = it.isFocused
        },
    )
}


