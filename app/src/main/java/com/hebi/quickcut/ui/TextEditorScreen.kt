package com.hebi.quickcut.ui

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Player
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.ui.PlayerView
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.TextLayer
import com.hebi.quickcut.editor.TextLayerAlignment
import com.hebi.quickcut.editor.TextLayerColor
import com.hebi.quickcut.editor.TextLayerPolicy
import com.hebi.quickcut.editor.TrimInput
import com.hebi.quickcut.editor.VideoClip
import com.hebi.quickcut.editor.formatTime
import com.hebi.quickcut.media.CompositionFactory
import com.hebi.quickcut.media.TextOverlayEffects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

@OptIn(UnstableApi::class, ExperimentalApi::class)
@kotlin.OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun TextEditorScreen(
    clip: VideoClip,
    onApply: (List<TextLayer>) -> Unit,
    onCancel: () -> Unit,
    onHelp: (String) -> Unit = {},
) {
    key(clip.id, clip.uri, clip.startUs, clip.endUs) {
        TextEditorContent(clip, onApply, onCancel, onHelp)
    }
}

@OptIn(UnstableApi::class, ExperimentalApi::class)
@kotlin.OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun TextEditorContent(
    clip: VideoClip,
    onApply: (List<TextLayer>) -> Unit,
    onCancel: () -> Unit,
    onHelp: (String) -> Unit,
) {
    val palette = LocalCutPalette.current
    BackHandler(onBack = onCancel)
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val player = remember(context) { CompositionPlayer.Builder(context.applicationContext).build() }
    val layerSaver = remember(clip) {
        listSaver<List<TextLayer>, Any>(
            save = { clip.saveTextDraft(it) },
            restore = { clip.restoreTextDraft(it) },
        )
    }
    var layers by rememberSaveable(stateSaver = layerSaver) {
        mutableStateOf(clip.textLayers)
    }
    var selectedId by rememberSaveable { mutableStateOf(layers.firstOrNull()?.id) }
    var positionMs by rememberSaveable { mutableStateOf(layers.firstOrNull()?.startMs ?: 0L) }
    var pendingSeekMs by remember(player) { mutableStateOf<Long?>(null) }
    var playing by remember(player) { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && pendingSeekMs == null) positionMs = clip.durationMs
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    var previewFailure by remember(clip.id) { mutableStateOf<String?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewActive = rememberAuxiliaryPreviewActive(
        player,
        onInactive = {
            if (player.isPlaying && pendingSeekMs == null) {
                positionMs = player.currentPosition.coerceIn(0L, clip.durationMs)
            }
            player.pause()
        },
        onError = { previewFailure = "영상 미리보기를 정지하지 못했습니다." },
    )
    val current = layers.firstOrNull { it.id == selectedId }
    var startDraft by rememberSaveable(current?.id, current?.startMs) {
        mutableStateOf(current?.let { TrimInput.secondsText(it.startMs) }.orEmpty())
    }
    var endDraft by rememberSaveable(current?.id, current?.endMs) {
        mutableStateOf(current?.let { TrimInput.secondsText(it.endMs) }.orEmpty())
    }
    val pendingTiming = current != null && !current.matchesTimingInput(startDraft, endDraft)
    val previewLayers = layers.filter { TextLayerPolicy.isValid(it, clip.durationMs) }
    val valid = previewLayers.size == layers.size
    val visibleLayers = previewLayers.filter { it.visibleAt(positionMs) }

    fun seekWhenReady(targetMs: Long) {
        // During preparation only the latest requested position should survive.
        pendingSeekMs = targetMs
        if (previewCanLoadMedia(lifecycleOwner) &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED)) {
            pendingSeekMs = null
            runCatching {
                if (player.playbackState == Player.STATE_ENDED) player.pause()
                player.seekTo(targetMs)
                previewFailure = null
            }
                .onFailure { previewFailure = "영상 미리보기 위치를 변경하지 못했습니다." }
        }
    }

    val fallbackSize = IntSize(1920, 1080)
    val sourceSize by produceState(fallbackSize, clip.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context.applicationContext, Uri.parse(clip.uri))
                    val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                        ?.toIntOrNull() ?: fallbackSize.width
                    val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                        ?.toIntOrNull() ?: fallbackSize.height
                    val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                        ?.toIntOrNull() ?: 0
                    require(w > 0 && h > 0)
                    if (rotation % 180 != 0) IntSize(h, w) else IntSize(w, h)
                } finally { retriever.release() }
            }.getOrDefault(fallbackSize)
        }
    }
    // CompositionFactory crops the source before positioning text on the visible frame.
    val outputWidth = (sourceSize.width * (clip.crop?.width ?: 1f)).coerceAtLeast(1f)
    val outputHeight = (sourceSize.height * (clip.crop?.height ?: 1f)).coerceAtLeast(1f)
    val aspect = outputWidth / outputHeight

    LaunchedEffect(clip.id, clip.uri, clip.startMs, clip.endMs, previewLayers, previewActive) {
        if (!previewActive) return@LaunchedEffect
        delay(180)
        if (!previewCanLoadMedia(lifecycleOwner)) return@LaunchedEffect
        val at = (pendingSeekMs ?: positionMs).coerceIn(0L, clip.durationMs)
        pendingSeekMs = null
        player.pause()
        try {
            player.setComposition(
                CompositionFactory.from(EditTimeline(listOf(clip.copy(textLayers = previewLayers)))),
                at,
            )
            player.prepare()
            previewFailure = null
        } catch (error: Exception) {
            previewFailure = error.localizedMessage ?: "텍스트 미리보기를 준비하지 못했습니다."
        }
    }
    LaunchedEffect(player, lifecycleOwner) {
        while (isActive) {
            val target = pendingSeekMs
            if (target != null) {
                seekWhenReady(target)
            } else if (player.isPlaying) {
                positionMs = player.currentPosition.coerceIn(0L, clip.durationMs)
            }
            delay(120L)
        }
    }

    fun updateLayer(update: (TextLayer) -> TextLayer) {
        val id = selectedId ?: return
        layers = layers.map { if (it.id == id) update(it) else it }
    }

    fun selectLayer(layer: TextLayer) {
        focus.clearFocus()
        if (player.isPlaying) player.pause()
        selectedId = layer.id
        positionMs = layer.startMs
        seekWhenReady(layer.startMs)
    }

    Column(Modifier.fillMaxSize().background(palette.background).imePadding()) {
        ClipToolHeader("text", "텍스트 오버레이", "현재 클립 · ${formatTime(clip.durationMs)}", onCancel, onHelp)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(CutSpacing.sm),
        ) {
            FirstVisitGuideBanner("text", onHelp)
            BoxWithConstraints(
                Modifier.fillMaxWidth().heightIn(max = 280.dp).background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                val videoHeight = minOf(280.dp, maxWidth / aspect)
                val videoWidth = videoHeight * aspect
                Box(Modifier.size(videoWidth, videoHeight).clipToBounds().testTag("text-video-preview")) {
                    AndroidView(
                        factory = { viewContext ->
                            PlayerView(viewContext).apply {
                                this.player = player
                                useController = false
                            }
                        },
                        update = { it.player = player },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (current != null && current in visibleLayers) {
                        val bounds = remember(current.text, current.size, current.alignment) {
                            TextOverlayEffects.selectionBounds(current)
                        }
                        val sx = videoWidth / outputWidth
                        val sy = videoHeight / outputHeight
                        val frameWidth = minOf(videoWidth,
                            maxOf(CutSizes.touchTarget, sx * bounds.width() + 12.dp))
                        val frameHeight = minOf(videoHeight,
                            maxOf(CutSizes.touchTarget, sy * bounds.height() + 12.dp))
                        val centerX = videoWidth * current.x + sx * bounds.centerX()
                        val centerY = videoHeight * current.y + sy * bounds.centerY()
                        Box(
                            Modifier.offset(
                                x = (centerX - frameWidth / 2f).coerceIn(0.dp, videoWidth - frameWidth),
                                y = (centerY - frameHeight / 2f).coerceIn(0.dp, videoHeight - frameHeight),
                            ).size(frameWidth, frameHeight)
                                .testTag("text-selected-frame")
                                .semantics { contentDescription = "선택한 문구 이동, ${current.text}" }
                                .pointerInput(current.id, videoWidth, videoHeight) {
                                    detectDragGestures(
                                        onDragStart = { if (player.isPlaying) player.pause() },
                                    ) { change, drag ->
                                        change.consume()
                                        // Pointer deltas are relative to the full visible video.
                                        val width = videoWidth.toPx().coerceAtLeast(1f)
                                        val height = videoHeight.toPx().coerceAtLeast(1f)
                                        updateLayer { it.moved(drag.x / width, drag.y / height) }
                                    }
                                }
                                .border(2.dp, Color.White, CutSmallShape)
                                .padding(2.dp)
                                .border(1.dp, Color.Black.copy(alpha = 0.72f), CutSmallShape),
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        if (!previewCanLoadMedia(lifecycleOwner)) return@OutlinedButton
                        val state = player.playbackState
                        if (state == Player.STATE_READY || state == Player.STATE_ENDED) {
                            runCatching {
                                if (state == Player.STATE_ENDED) {
                                    player.seekTo(0L)
                                    positionMs = 0L
                                    player.play()
                                } else if (player.isPlaying) player.pause() else player.play()
                                previewFailure = null
                            }.onFailure { previewFailure = "영상 미리보기를 재생하지 못했습니다." }
                        } else {
                            previewFailure = "영상 미리보기가 준비된 후 다시 시도해 주세요."
                        }
                    },
                    enabled = previewActive,
                    contentPadding = PaddingValues(horizontal = CutSpacing.sm),
                    modifier = Modifier.heightIn(min = CutSizes.touchTarget).testTag("text-preview-play"),
                ) {
                    Icon(if (playing) CutIcons.Pause else CutIcons.Play, contentDescription = null)
                    Text(if (playing) "일시정지" else "재생")
                }
                Text("${formatTime(positionMs)} / ${formatTime(clip.durationMs)}",
                    modifier = Modifier.weight(1f), color = palette.secondaryText,
                    style = MaterialTheme.typography.bodySmall)
            }
            Slider(
                value = positionMs.toFloat(),
                onValueChange = {
                    positionMs = it.roundToLong().coerceIn(0L, clip.durationMs)
                    seekWhenReady(positionMs)
                },
                valueRange = 0f..clip.durationMs.coerceAtLeast(100L).toFloat(),
                modifier = Modifier.fillMaxWidth().testTag("text-preview-seek").semantics {
                    contentDescription = "영상 미리보기 위치"
                    stateDescription = formatTime(positionMs)
                },
            )
            previewFailure?.let {
                Text("미리보기 오류 · $it", color = palette.error,
                    style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("레이어 ${layers.size}/${TextLayerPolicy.MAX_LAYERS}",
                    color = palette.primaryText, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f))
                OutlinedButton(
                    enabled = !pendingTiming && layers.size < TextLayerPolicy.MAX_LAYERS &&
                        clip.durationMs >= TextLayerPolicy.MIN_DURATION_MS,
                    onClick = {
                        val layer = TextLayerPolicy.newLayer(layers, clip.durationMs, positionMs)
                        layers = layers + layer
                        selectLayer(layer)
                    },
                    modifier = Modifier.heightIn(min = CutSizes.touchTarget).testTag("text-layer-add"),
                    contentPadding = PaddingValues(horizontal = CutSpacing.md), shape = CutShape,
                ) {
                    Icon(CutIcons.Add, contentDescription = null)
                    Text("문구 추가")
                }
            }
            if (layers.isEmpty()) {
                Text("문구를 추가한 뒤 영상 위에서 위치를 옮기고 표시 시간을 조절하세요.",
                    color = palette.secondaryText, style = MaterialTheme.typography.bodySmall)
            } else {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val columns = when {
                        maxWidth < 340.dp && LocalDensity.current.fontScale >= 1.5f -> 1
                        maxWidth < 560.dp -> 2
                        else -> 3
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
                        layers.withIndex().chunked(columns).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
                                row.forEach { (index, item) ->
                                    val status = when (item) {
                                        in visibleLayers -> "영상에 표시 중"
                                        in previewLayers -> "표시 구간 밖"
                                        else -> "문구 확인 필요"
                                    }
                                    TextOption(
                                        label = "${index + 1}. ${item.text.ifBlank { "새 텍스트" }}",
                                        isSelected = item.id == selectedId,
                                        detail = status,
                                        enabled = !pendingTiming || item.id == selectedId,
                                        modifier = Modifier.weight(1f).testTag("text-layer-${item.id}"),
                                        onClick = { selectLayer(item) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (current != null) {
                var activeSection by rememberSaveable(current.id) { mutableStateOf("content") }
                val enteredRange = TrimInput.selectedRange(
                    startDraft, endDraft, clip.durationMs,
                )
                HorizontalDivider(color = palette.border)
                val selectedStatus = when (current) {
                    in visibleLayers -> "영상에서 드래그로 이동"
                    in previewLayers -> "다시 선택하면 시작 위치로 이동"
                    else -> "문구를 확인해 주세요"
                }
                Text("선택한 레이어 · ${layers.indexOf(current) + 1}/${layers.size} · $selectedStatus",
                    color = palette.secondaryText,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.testTag("ui05a-selected-text-layer"))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("content" to "내용", "style" to "스타일", "timing" to "표시 시간").forEach { (id, label) ->
                        TextOption(label, activeSection == id,
                            modifier = Modifier.weight(1f).testTag("text-section-$id"),
                            onClick = {
                                focus.clearFocus()
                                activeSection = id
                            },
                        )
                    }
                }
                if (activeSection == "content") {
                    key(current.id) {
                        OutlinedTextField(
                            value = current.text,
                            onValueChange = { entry ->
                                updateLayer { it.copy(text = entry.take(TextLayerPolicy.MAX_CHARS)) }
                            },
                            placeholder = { Text("영상에 표시할 문구") },
                            label = { Text("텍스트 내용") },
                            isError = current !in previewLayers,
                            modifier = Modifier.fillMaxWidth().testTag("text-layer-input"),
                            minLines = 2, maxLines = TextLayerPolicy.MAX_LINES,
                            supportingText = {
                                val lines = current.text.count { it == '\n' } + 1
                                Text("${current.text.length}/${TextLayerPolicy.MAX_CHARS}자 · " +
                                    "$lines/${TextLayerPolicy.MAX_LINES}줄 · 줄당 최대 32자")
                            },
                        )
                    }
                }
                if (activeSection == "style") {
                    Text("글자 색상", color = palette.primaryText, style = MaterialTheme.typography.titleSmall)
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val columns = if (maxWidth < 480.dp || LocalDensity.current.fontScale >= 1.5f) 2 else 4
                        Column(verticalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
                            TextLayerColor.entries.chunked(columns).forEach { colors ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
                                    colors.forEach { color ->
                                        TextOption(color.label, current.color == color,
                                            modifier = Modifier.weight(1f).testTag("text-color-${color.name}"),
                                            swatch = Color(color.argb),
                                            onClick = { updateLayer { it.copy(color = color) } },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("글자 배경", color = palette.primaryText, modifier = Modifier.weight(1f))
                        Switch(
                            checked = current.darkBackground,
                            onCheckedChange = { active -> updateLayer { it.copy(darkBackground = active) } },
                            modifier = Modifier.testTag("text-layer-background")
                                .semantics { contentDescription = "글자 배경" },
                        )
                    }
                    Column {
                        Text("글자 크기 · ${current.size}%", color = palette.primaryText,
                            style = MaterialTheme.typography.titleSmall)
                        Slider(
                            value = current.size.toFloat(),
                            onValueChange = { size ->
                                updateLayer { it.copy(size = size.roundToLong().toInt()) }
                            },
                            valueRange = 60f..170f,
                            modifier = Modifier.testTag("text-layer-size").semantics {
                                contentDescription = "글자 크기"
                                stateDescription = "${current.size}%"
                            },
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("60%", color = palette.secondaryText, style = MaterialTheme.typography.labelMedium)
                            Text("170%", color = palette.secondaryText, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Text("정렬", color = palette.primaryText, style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
                        TextLayerAlignment.entries.forEach { option ->
                            TextOption(option.label, current.alignment == option,
                                modifier = Modifier.weight(1f).testTag("text-align-${option.name}"),
                                onClick = { updateLayer { it.copy(alignment = option) } },
                            )
                        }
                    }
                }
                if (activeSection == "timing") {
                    Text("현재 구간 · ${formatTime(current.startMs)} ~ ${formatTime(current.endMs)}",
                        color = palette.primaryText, style = MaterialTheme.typography.titleSmall)
                    RangeSlider(
                        value = current.startMs.toFloat()..current.endMs.toFloat(),
                        onValueChange = { range ->
                            val start = range.start.roundToLong()
                                .coerceIn(0L, clip.durationMs - 100L)
                            val end = range.endInclusive.roundToLong()
                                .coerceIn(start + 100L, clip.durationMs)
                            updateLayer { it.copy(startMs = start, endMs = end) }
                        },
                        enabled = !pendingTiming,
                        valueRange = 0f..clip.durationMs.toFloat(),
                        modifier = Modifier.testTag("text-layer-timing"),
                    )
                    BoxWithConstraints(Modifier.fillMaxWidth().testTag("ui05a-text-timing-fields")) {
                        val stacked = maxWidth < 400.dp || LocalDensity.current.fontScale >= 1.5f
                        if (stacked) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextTimingInput(startDraft, { startDraft = it.take(14) },
                                    "시작(초)", "text-start-seconds", Modifier.fillMaxWidth())
                                TextTimingInput(endDraft, { endDraft = it.take(14) },
                                    "종료(초)", "text-end-seconds", Modifier.fillMaxWidth())
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextTimingInput(startDraft, { startDraft = it.take(14) },
                                    "시작(초)", "text-start-seconds", Modifier.weight(1f))
                                TextTimingInput(endDraft, { endDraft = it.take(14) },
                                    "종료(초)", "text-end-seconds", Modifier.weight(1f))
                            }
                        }
                    }
                    OutlinedButton(
                        enabled = enteredRange != null && pendingTiming,
                        onClick = {
                            enteredRange?.let { selectedRange ->
                                focus.clearFocus()
                                updateLayer { it.copy(
                                    startMs = selectedRange.startMs,
                                    endMs = selectedRange.endMs,
                                ) }
                                positionMs = selectedRange.startMs
                                seekWhenReady(selectedRange.startMs)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .testTag("text-time-apply"),
                        shape = CutShape,
                    ) { Text("표시 시간 적용") }
                    if (pendingTiming && enteredRange == null) {
                        Text("클립 안에서 시작과 종료 사이가 0.1초 이상이 되도록 입력해 주세요.",
                            color = palette.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedButton(
                    enabled = !pendingTiming,
                    onClick = {
                        focus.clearFocus()
                        layers = layers.filterNot { it.id == current.id }
                        layers.firstOrNull()?.let(::selectLayer) ?: run { selectedId = null }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("text-layer-remove"),
                    shape = CutShape,
                ) { Text("이 텍스트 제거") }
            }
            if (pendingTiming) Text("입력한 표시 시간을 적용하면 다른 레이어를 편집할 수 있습니다.",
                color = palette.warning, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("text-time-pending"))
            if (!valid) Text("텍스트는 1~80자, 최대 3줄(한 줄 32자), 최소 0.1초로 설정해 주세요.",
                color = palette.error, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("text-invalid"))
            Spacer(Modifier.height(10.dp))
        }
        ClipToolActions {
            OutlinedButton(onClick = onCancel, shape = CutShape,
                contentPadding = PaddingValues(horizontal = CutSpacing.sm),
                modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("취소") }
            Button(
                onClick = { onApply(layers) },
                enabled = valid && !pendingTiming, shape = CutShape,
                contentPadding = PaddingValues(horizontal = CutSpacing.sm),
                modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("text-apply"),
            ) { Text("텍스트 적용") }
        }
    }
}

@Composable
private fun TextOption(
    label: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    swatch: Color? = null,
    detail: String? = null,
    onClick: () -> Unit,
) {
    val palette = LocalCutPalette.current
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = CutSizes.touchTarget).semantics { selected = isSelected },
        shape = CutShape,
        contentPadding = PaddingValues(horizontal = CutSpacing.sm, vertical = CutSpacing.sm),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (isSelected) palette.accent else palette.surface,
            contentColor = if (isSelected) palette.onAccent else palette.primaryText,
        ),
        border = BorderStroke(1.dp, if (isSelected) palette.accent else palette.border),
    ) {
        if (swatch != null) {
            Box(Modifier.size(16.dp).background(swatch, CutSmallShape)
                .border(1.dp, palette.secondaryText, CutSmallShape))
            Spacer(Modifier.size(CutSpacing.sm))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, overflow = TextOverflow.Ellipsis, maxLines = if (detail == null) 2 else 1)
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun TextTimingInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    tag: String,
    modifier: Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        modifier = modifier.heightIn(min = 56.dp).testTag(tag),
    )
}
