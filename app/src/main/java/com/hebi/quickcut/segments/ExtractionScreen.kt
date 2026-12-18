package com.hebi.quickcut.segments

import com.hebi.quickcut.ui.fastCutSuggestionText
import com.hebi.quickcut.ui.CutIcons
import com.hebi.quickcut.ui.FirstVisitGuideBanner
import android.app.NotificationManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.hebi.quickcut.editor.TrimInput
import com.hebi.quickcut.editor.formatTime
import com.hebi.quickcut.export.ExportWorkMonitor
import com.hebi.quickcut.ui.ClipThumbnail
import com.hebi.quickcut.ui.CutSmallShape
import com.hebi.quickcut.ui.preciseTime
import com.hebi.quickcut.ui.LocalCutPalette
import com.hebi.quickcut.ui.CutShape

private fun segmentTime(ms: Long): String =
    if (ms % 100L == 0L) formatTime(ms) else preciseTime(ms * 1_000L).removePrefix("00:")

private val ExtractionItem.displayDurationMs: Long
    get() = if (status == ExtractionStatus.SAVED) outputDurationMs ?: range.durationMs
        else range.durationMs

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtractionScreen(
    model: ExtractionViewModel,
    onSelectVideo: () -> Unit,
    onBack: () -> Unit,
    onHelp: (String) -> Unit = {},
) {
    val palette = LocalCutPalette.current
    val context = LocalContext.current
    val activity = LocalActivity.current
    val session = model.session
    val selected = model.selected
    val draft = if (session != null && selected != null) {
        rememberRangeDraft(session.sourceUri, selected.range)
    } else null
    val pendingInput = draft?.hasChanges == true
    val canSwitch = !model.busy && !pendingInput && draft?.slider == null
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val leave: () -> Unit = { if (pendingInput) confirmDiscard = true else onBack() }
    var confirmInterruptedJournalReset by remember { mutableStateOf(false) }
    val player = remember(context) { ExoPlayer.Builder(context.applicationContext).build() }

    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(session?.sourceUri, selected?.range) {
        val source = session?.sourceUri
        val range = selected?.range
        player.pause()
        if (source == null || range == null) {
            player.clearMediaItems()
        } else {
            player.setMediaItem(
                MediaItem.Builder()
                    .setUri(Uri.parse(source))
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(range.startMs)
                            .setEndPositionMs(range.endMs)
                            .build()
                    ).build()
            )
            player.prepare()
        }
    }
    LaunchedEffect(model.busy) { if (model.busy) player.pause() }
    BackHandler(enabled = model.busy || pendingInput) { if (!model.busy) leave() }

    Column(
        Modifier.fillMaxSize().background(palette.background)
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compactHeader = maxWidth / LocalDensity.current.fontScale < 480.dp
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(onClick = leave, enabled = !model.busy) {
                        Icon(CutIcons.Back, contentDescription = "뒤로가기")
                    }
                    Column(Modifier.weight(1f)) {
                        Text("여러 구간 추출", style = MaterialTheme.typography.titleLarge,
                            color = palette.primaryText)
                        if (!compactHeader) {
                            Text("한 영상의 원하는 장면을 개별 MP4로 저장",
                                style = MaterialTheme.typography.bodySmall, color = palette.secondaryText)
                        }
                    }
                    IconButton(onClick = { onHelp("extraction") }, enabled = !model.busy,
                        modifier = Modifier.size(48.dp).testTag("extraction-help")) {
                        Icon(CutIcons.Info, contentDescription = "여러 구간 추출 사용법")
                    }
                    if (!compactHeader) {
                        OutlinedButton(onClick = onSelectVideo, enabled = canSwitch && !model.blocked,
                            modifier = Modifier.heightIn(min = 48.dp)) { Text("영상 선택") }
                    }
                }
                if (compactHeader) {
                    Text("한 영상의 원하는 장면을 개별 MP4로 저장",
                        style = MaterialTheme.typography.bodySmall, color = palette.secondaryText)
                    OutlinedButton(onClick = onSelectVideo, enabled = canSwitch && !model.blocked,
                        modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) { Text("영상 선택") }
                }
            }
        }
        if (!model.busy) {
            FirstVisitGuideBanner("extraction", onHelp)
        }

        if (session == null) {
            Surface(shape = CutShape, color = palette.panel,
                border = BorderStroke(1.dp, palette.border)) {
                Column(Modifier.fillMaxWidth().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (model.blocked) "이전 구간 저장 기록을 확인할 수 없습니다." else "추출할 영상이 없습니다.",
                        color = if (model.blocked) palette.error else palette.primaryText)
                    Text("영상을 하나 선택하면 구간을 추가할 수 있습니다.",
                        color = palette.secondaryText,
                        style = MaterialTheme.typography.bodySmall)
                    Button(onClick = onSelectVideo, enabled = !model.importing && !model.blocked) {
                        Text("영상 선택")
                    }
                    if (model.canDiscardInterruptedInitialRecord) {
                        Text("첫 구간 기록 작성이 중단되었습니다. 자동 삭제하지 않고 직접 확인을 받습니다.",
                            color = palette.secondaryText,
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { confirmInterruptedJournalReset = true }) {
                            Text("중단된 구간 기록 정리")
                        }
                    }
                }
            }
        } else {
            val savedCount = session.items.count { it.status == ExtractionStatus.SAVED }
            val remaining = session.items.size - savedCount
            val pendingCount = session.items.count {
                it.status != ExtractionStatus.SAVED && it.outputUri == null
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(session.sourceName, color = palette.primaryText,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall)
                Text("원본 " + segmentTime(session.durationMs) + " · 추출 구간 ${session.items.size}개",
                    color = palette.secondaryText, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("extraction-session-summary"))
            }
            BoxWithConstraints {
                val wide = maxWidth >= 760.dp
                if (wide) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("선택 구간 미리보기", color = palette.primaryText,
                                style = MaterialTheme.typography.titleSmall)
                            ExtractionPlayer(player)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            ExtractionRangeEditor(model, selected, draft)
                            ExtractionRows(model, canSwitch)
                        }
                    }
                } else {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(
                            Modifier.fillMaxWidth().testTag("extraction-preview"),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("선택 구간 미리보기", color = palette.primaryText,
                                style = MaterialTheme.typography.titleSmall)
                            ExtractionPlayer(player)
                        }
                        ExtractionRangeEditor(model, selected, draft)
                        ExtractionRows(model, canSwitch)
                    }
                }
            }
            Text("저장 완료 ${savedCount}개 · 남은 ${remaining}개",
                color = if (remaining == 0) palette.success else palette.primaryText,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.testTag("extraction-save-summary"))
            if (model.importing || model.inspecting || model.recovering) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.width(20.dp))
                    Text(when {
                        model.importing -> "영상 정보를 확인하는 중"
                        model.inspecting -> "구간별 저장 방식을 확인하는 중"
                        else -> "이전 저장 결과를 확인하는 중"
                    }, color = palette.secondaryText)
                }
            }
            if (model.exporting) {
                val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
                val notificationsEnabled = remember(context, lifecycleState) {
                    context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
                }
                Text("${model.activeIndex}/${session.items.size} · ${model.currentStage.label}",
                    color = palette.primaryText)
                if (model.progressPercent != null) {
                    LinearProgressIndicator(
                        progress = { (model.progressPercent ?: 0) / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Text(if (model.finalizing) "완료 파일 확인 중에는 취소할 수 없습니다."
                    else if (!notificationsEnabled) "알림이 꺼져 있습니다. 저장은 계속되며 이 화면에서 중단할 수 있습니다."
                    else "완료된 파일은 보존되며 현재 작업은 취소할 수 있습니다.",
                    color = palette.secondaryText,
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = model::cancel, enabled = !model.finalizing,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("저장 중단") }
            } else {
                if (model.blocked) {
                    Text("확인되지 않은 저장 파일이 있어 중복 저장을 제한했습니다.",
                        color = palette.error)
                    OutlinedButton(onClick = model::recoverOutputs, enabled = !model.busy) {
                        Text("저장 결과 다시 확인")
                    }
                }
                if (pendingInput) {
                    Text("다른 구간을 선택하거나 저장하려면 입력한 시간을 적용하거나 되돌려 주세요.",
                        color = palette.secondaryText, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        // The export itself uses the application, so request from the visible host only.
                        activity?.let(ExportWorkMonitor::requestNotification)
                        model.inspectBeforeSave()
                    },
                    enabled = canSwitch && !model.blocked && pendingCount > 0,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = CutShape,
                ) {
                    Text(when {
                        remaining == 0 -> "모든 구간 저장 완료"
                        pendingCount == 0 -> "저장 결과 확인 필요"
                        else -> "개별 저장 · ${pendingCount}개"
                    })
                }
            }
        }
    }

    if (confirmDiscard && pendingInput) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("입력한 시간을 적용하지 않고 나갈까요?") },
            text = { Text("마지막으로 적용한 구간은 유지됩니다.") },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; onBack() }) { Text("나가기") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("계속 편집") }
            },
            containerColor = palette.panel,
        )
    }

    model.pendingReplacement?.let { uri ->
        val restart = uri.toString() == session?.sourceUri
        AlertDialog(
            onDismissRequest = model::cancelReplacement,
            title = { Text(if (restart) "같은 영상으로 다시 시작할까요?" else "다른 영상을 열까요?") },
            text = {
                Text(if (restart) "저장한 구간 목록을 비우고 다시 편집합니다. 원본 영상과 저장한 MP4는 유지됩니다."
                    else "새 영상을 열면 지금 편집하는 구간과 재시도 기록이 사라집니다. " +
                        "원본 영상과 이미 저장한 MP4는 유지됩니다.")
            },
            confirmButton = {
                TextButton(onClick = model::confirmReplacement) { Text(if (restart) "새로 시작" else "새 영상 열기") }
            },
            dismissButton = {
                TextButton(onClick = model::cancelReplacement) { Text("기존 구간 유지") }
            },
            containerColor = palette.panel,
        )
    }

    if (model.requiresReencodeApproval) {
        AlertDialog(
            onDismissRequest = model::declineReencode,
            title = { Text("구간 저장 방식 선택") },
            text = {
                Column(
                    Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("원래 시작·끝 시간을 유지하면 일부 구간을 재인코딩할 수 있습니다.")
                    val suggestions = model.fastSuggestions
                    val fastCount = model.fastSelectionCount
                    if (fastCount > 0) {
                        session?.items?.forEachIndexed { index, item ->
                            suggestions[item.range.id]?.let { suggestion ->
                                Text("구간 ${index + 1}", style = MaterialTheme.typography.titleSmall)
                                Text(fastCutSuggestionText(suggestion))
                            }
                        }
                        OutlinedButton(
                            onClick = model::approveFastSelection,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(if (suggestions.isEmpty()) "${fastCount}개 고속 저장"
                                else "추천 적용 · ${fastCount}개 고속 저장")
                        }
                        Text("고속 저장이 어려운 구간은 이후 다시 선택할 수 있습니다.")
                    }
                }
            },
            confirmButton = {
                Button(onClick = model::approveReencode) { Text("재인코딩 허용 후 저장") }
            },
            dismissButton = {
                TextButton(onClick = model::declineReencode) { Text("취소") }
            },
            containerColor = palette.panel,
        )
    }

    if (confirmInterruptedJournalReset) {
        AlertDialog(
            onDismissRequest = { confirmInterruptedJournalReset = false },
            title = { Text("중단된 구간 기록 정리") },
            text = { Text("이전 구간 기록의 첫 저장이 중단되어 읽을 수 없습니다. " +
                "확인되지 않은 편집 구간 정보만 삭제합니다. 원본 영상과 갤러리의 결과물은 삭제하지 않습니다. " +
                "갤러리에 저장 중이었던 파일이 있다면 직접 확인한 뒤 진행해 주세요.") },
            confirmButton = {
                Button(onClick = {
                    model.discardInterruptedInitialRecord()
                    confirmInterruptedJournalReset = false
                }) { Text("기록 정리") }
            },
            dismissButton = {
                TextButton(onClick = { confirmInterruptedJournalReset = false }) { Text("취소") }
            },
            containerColor = palette.panel,
        )
    }

    model.notice?.let { message ->
        AlertDialog(
            onDismissRequest = model::dismissNotice,
            title = { Text("여러 구간 추출") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = model::dismissNotice) { Text("확인") }
            },
            containerColor = palette.panel,
        )
    }
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@Composable
private fun ExtractionPlayer(player: ExoPlayer) {
    val palette = LocalCutPalette.current
    Surface(shape = CutShape, color = Color.Black,
        border = BorderStroke(1.dp, palette.border)) {
        AndroidView(
            factory = { context -> PlayerView(context).apply {
                this.player = player
                useController = true
            } },
            update = { it.player = player },
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
        )
    }
}

private class ExtractionRangeDraft(val range: ExtractionRange) {
    var startText by mutableStateOf(TrimInput.secondsText(range.startMs))
    var endText by mutableStateOf(TrimInput.secondsText(range.endMs))
    var slider by mutableStateOf<ClosedFloatingPointRange<Float>?>(null)
    val hasChanges get() = !range.matchesInput(startText, endText)

    fun reset() {
        startText = TrimInput.secondsText(range.startMs)
        endText = TrimInput.secondsText(range.endMs)
    }
}

@Composable
private fun rememberRangeDraft(source: String, range: ExtractionRange): ExtractionRangeDraft {
    val saver = remember(source, range) {
        val key = listOf(source, range.id.toString(), range.startMs.toString(), range.endMs.toString())
        listSaver<ExtractionRangeDraft, String>(
            save = { key + listOf(it.startText, it.endText) },
            restore = { values ->
                if (values.size != 6 || values.take(4) != key) null else ExtractionRangeDraft(range).apply {
                    startText = values[4]
                    endText = values[5]
                }
            },
        )
    }
    return rememberSaveable(source, range, saver = saver) { ExtractionRangeDraft(range) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtractionRangeEditor(
    model: ExtractionViewModel,
    selected: ExtractionItem?,
    draft: ExtractionRangeDraft?,
) {
    val palette = LocalCutPalette.current
    val session = model.session ?: return
    if (selected == null || draft == null) return
    val range = selected.range
    val canEdit = !model.busy && !model.blocked &&
        selected.status != ExtractionStatus.SAVED && selected.outputUri == null
    var showManualInputs by rememberSaveable(session.sourceUri, range.id) { mutableStateOf(false) }
    val startMs = TrimInput.millisValue(draft.startText)
    val endMs = TrimInput.millisValue(draft.endText)
    val valid = startMs != null && endMs != null &&
        TrimInput.range(startMs, endMs, session.durationMs) != null &&
        (session.items.none { it.range.id != range.id &&
            it.range.startMs == startMs && it.range.endMs == endMs })

    Surface(
        modifier = Modifier.fillMaxWidth().testTag("extraction-range-editor"),
        shape = CutShape, color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.fillMaxWidth().testTag("ui04b-extraction-range-summary"),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("선택한 구간 ${session.items.indexOfFirst { it.range.id == range.id } + 1}",
                        style = MaterialTheme.typography.titleMedium, color = palette.primaryText)
                    Text("길이 " + segmentTime(range.durationMs),
                        style = MaterialTheme.typography.titleSmall, color = palette.primaryText)
                }
                Text(segmentTime(range.startMs) + " → " + segmentTime(range.endMs),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium, color = palette.secondaryText)
            }
            SegmentOverview(session, range.id)
            RangeSlider(
                value = draft.slider ?: (range.startMs.toFloat()..range.endMs.toFloat()),
                onValueChange = { draft.slider = it },
                onValueChangeFinished = {
                    val next = draft.slider
                    // Once the gesture ends, only the persisted range drives the slider.
                    draft.slider = null
                    if (canEdit && next != null) {
                        model.updateSegment(range.id, next.start.toLong(), next.endInclusive.toLong())
                    }
                },
                valueRange = 0f..session.durationMs.toFloat(),
                enabled = canEdit && !draft.hasChanges,
            )
            TextButton(
                onClick = { showManualInputs = !showManualInputs },
                enabled = canEdit,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("extraction-manual-time-toggle"),
            ) {
                Text(if (showManualInputs) "시작·종료 시간 직접 입력 접기"
                    else "시작·종료 시간 직접 입력 펼치기")
            }
            if (showManualInputs) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compactInputs = maxWidth < 400.dp || LocalDensity.current.fontScale >= 1.5f
                if (compactInputs) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExtractionTimeInput(draft.startText, { draft.startText = it.take(14) },
                            "시작(초)", canEdit, Modifier.fillMaxWidth())
                        ExtractionTimeInput(draft.endText, { draft.endText = it.take(14) },
                            "종료(초)", canEdit, Modifier.fillMaxWidth())
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExtractionTimeInput(draft.startText, { draft.startText = it.take(14) },
                            "시작(초)", canEdit, Modifier.weight(1f))
                        ExtractionTimeInput(draft.endText, { draft.endText = it.take(14) },
                            "종료(초)", canEdit, Modifier.weight(1f))
                    }
                }
            }
            if (!valid) {
                Text("원본 안에서 0.1초 이상 선택해 주세요. 시작과 끝이 모두 같은 구간은 추가할 수 없습니다.",
                    color = palette.error, style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(
                onClick = { if (startMs != null && endMs != null)
                    model.updateSegment(range.id, startMs, endMs) },
                enabled = canEdit && valid,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("구간 적용") }
            }
            if (draft.hasChanges) {
                TextButton(onClick = draft::reset, enabled = canEdit,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("입력 되돌리기")
                }
            }
        }
    }
}

@Composable
private fun ExtractionTimeInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    modifier: Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier.heightIn(min = 56.dp),
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

@Composable
private fun ExtractionRows(model: ExtractionViewModel, canSwitch: Boolean) {
    val palette = LocalCutPalette.current
    val session = model.session ?: return
    Column(
        Modifier.fillMaxWidth().testTag("extraction-rows"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("추출할 구간 (${session.items.size}개)",
                color = palette.primaryText, style = MaterialTheme.typography.titleMedium)
            Text("총 " + segmentTime(session.items.sumOf { it.displayDurationMs }),
                color = palette.secondaryText, style = MaterialTheme.typography.bodyMedium)
        }
        session.items.forEachIndexed { index, item ->
            ExtractionRow(model, session, item, index, canSwitch)
        }
        OutlinedButton(
            onClick = {
                val suggestedStart = (model.selected?.range?.endMs ?: 0L)
                    .coerceAtMost(session.durationMs - TrimInput.MIN_DURATION_MS)
                model.addSegment(suggestedStart)
            },
            enabled = canSwitch && !model.blocked &&
                session.items.size < ExtractionPlanner.MAX_SEGMENTS,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) {
            Icon(CutIcons.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("구간 추가")
        }
        Text("완료된 구간은 다시 저장하지 않습니다. 원본 영상은 삭제하지 않습니다.",
            color = palette.secondaryText, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider(color = palette.border)
    }
}

@Composable
private fun ExtractionRow(
    model: ExtractionViewModel,
    session: ExtractionSession,
    item: ExtractionItem,
    index: Int,
    canSwitch: Boolean,
) {
    val palette = LocalCutPalette.current
    val context = LocalContext.current
    val active = item.range.id == model.selectedId
    val canRemove = session.items.size > 1 && item.outputUri == null &&
        (item.status == ExtractionStatus.WAITING || item.status == ExtractionStatus.FAILED)
    Surface(
        onClick = { model.selectRange(item.range.id) },
        modifier = Modifier.fillMaxWidth().testTag("extraction-row-${item.range.id}")
            .semantics { selected = active },
        shape = CutShape,
        color = if (active) palette.accentMuted else palette.surface,
        border = BorderStroke(1.dp, if (active) palette.accent else palette.border),
        enabled = canSwitch,
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ClipThumbnail(
                    uri = session.sourceUri,
                    timeMs = item.range.startMs,
                    modifier = Modifier.size(76.dp, 52.dp).clip(CutSmallShape)
                        .semantics { contentDescription = "구간 시작 장면 미리보기" },
                    exact = true,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (active) {
                            Icon(CutIcons.Check, contentDescription = null, tint = palette.primaryText,
                                modifier = Modifier.size(18.dp))
                        }
                        Text("구간 ${index + 1}", color = palette.primaryText,
                            style = MaterialTheme.typography.titleSmall)
                    }
                    val lengthLabel = if (item.displayDurationMs == item.range.durationMs) "길이" else "저장본"
                    Text(lengthLabel + " " + segmentTime(item.displayDurationMs),
                        color = palette.primaryText, style = MaterialTheme.typography.bodySmall)
                }
                if (item.status == ExtractionStatus.SAVED && item.outputUri != null) {
                    TextButton(onClick = { model.openResult(context, item.outputUri) },
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("열기") }
                } else if (canRemove) {
                    IconButton(onClick = { model.removeSegment(item.range.id) },
                        enabled = canSwitch && !model.blocked,
                        modifier = Modifier.size(48.dp)) {
                        Icon(CutIcons.Delete, contentDescription = "구간 ${index + 1} 제거",
                            tint = palette.secondaryText)
                    }
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val rangeLabel = if (item.displayDurationMs == item.range.durationMs) "" else "요청 "
                Text(rangeLabel + segmentTime(item.range.startMs) + " → " + segmentTime(item.range.endMs),
                    color = palette.secondaryText, fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall)
                Text(
                    when (item.status) {
                        ExtractionStatus.WAITING -> "저장 대기"
                        ExtractionStatus.SAVING -> "저장 중"
                        ExtractionStatus.SAVED -> "저장 완료"
                        ExtractionStatus.FAILED -> item.message ?: "저장 실패 · 재시도 가능"
                        ExtractionStatus.BLOCKED -> item.message ?: "저장 상태 확인 필요"
                    },
                    color = when (item.status) {
                        ExtractionStatus.SAVED -> palette.success
                        ExtractionStatus.FAILED -> palette.error
                        ExtractionStatus.BLOCKED -> palette.warning
                        else -> palette.secondaryText
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("ui04b-extraction-status-" + index),
                )
            }
        }
    }
}

@Composable
private fun SegmentOverview(session: ExtractionSession, selectedId: Long) {
    val palette = LocalCutPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("구간 타임라인", color = palette.secondaryText,
            style = MaterialTheme.typography.bodySmall)
        BoxWithConstraints(
            Modifier.fillMaxWidth().height(26.dp).clip(CutShape).background(palette.border)
        ) {
            val duration = session.durationMs.toFloat().coerceAtLeast(1f)
            // Overlapping ranges must never cover the active one.
            session.items.sortedBy { it.range.id == selectedId }.forEach { item ->
                val left = item.range.startMs / duration
                val width = (maxWidth * (item.range.durationMs / duration)).coerceAtLeast(1.dp)
                Box(
                    Modifier.offset(x = (maxWidth * left).coerceAtMost(maxWidth - width))
                        .width(width)
                        .fillMaxHeight()
                        .background(if (item.range.id == selectedId) palette.accent
                            else palette.secondaryAccent.copy(alpha = 0.48f))
                )
            }
        }
        Text("진하게 표시된 범위가 현재 선택한 구간입니다. 겹친 구간도 각각 저장합니다.",
            color = palette.secondaryText,
            style = MaterialTheme.typography.bodySmall)
    }
}
