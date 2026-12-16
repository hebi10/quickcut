package com.hebi.quickcut.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Player
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.ui.PlayerView
import android.net.Uri
import com.hebi.quickcut.editor.AudioAdjustment
import com.hebi.quickcut.editor.AudioEnvelope
import com.hebi.quickcut.media.AudioWaveform
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.VideoClip
import com.hebi.quickcut.editor.formatTime
import com.hebi.quickcut.media.AudioWaveformReader
import com.hebi.quickcut.media.CompositionFactory
import kotlinx.coroutines.delay
import kotlin.math.roundToLong

@OptIn(UnstableApi::class, ExperimentalApi::class)
@Composable
fun AudioEditorScreen(
    clip: VideoClip,
    onApply: (AudioAdjustment, Boolean) -> Unit,
    onCancel: () -> Unit,
    onHelp: (String) -> Unit = {},
) {
    val palette = LocalCutPalette.current
    BackHandler(onBack = onCancel)
    val context = LocalContext.current
    var volume by rememberSaveable(clip.id) { mutableStateOf(clip.audio.volumePercent) }
    var fadeIn by rememberSaveable(clip.id) { mutableStateOf(clip.audio.fadeInMs) }
    var fadeOut by rememberSaveable(clip.id) { mutableStateOf(clip.audio.fadeOutMs) }
    var muted by rememberSaveable(clip.id) { mutableStateOf(clip.muted) }
    var showFadeDetails by rememberSaveable(clip.id) {
        mutableStateOf(clip.audio.fadeInMs > 0L || clip.audio.fadeOutMs > 0L)
    }
    val draft = AudioAdjustment(volume, fadeIn, fadeOut).bounded(clip.durationMs)
    var previewAdjustment by remember(clip.id) { mutableStateOf(draft) }
    var previewMuted by remember(clip.id) { mutableStateOf(muted) }
    var previewFailure by remember(clip.id) { mutableStateOf<String?>(null) }
    val player = remember(context, clip.id, clip.uri, clip.hasAudio) {
        CompositionPlayer.Builder(context.applicationContext).build()
    }
    var playing by remember(player) { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewActive = rememberAuxiliaryPreviewActive(
        player,
        onInactive = { player.pause() },
        onError = { previewFailure = "소리 미리보기를 정지하지 못했습니다." },
    )
    LaunchedEffect(player, clip.startMs, clip.endMs, clip.hasAudio, previewAdjustment, previewMuted, previewActive) {
        if (!clip.hasAudio || !previewActive || !previewCanLoadMedia(lifecycleOwner)) return@LaunchedEffect
        val previousPosition = player.currentPosition.coerceIn(0L, clip.durationMs)
        player.pause()
        try {
            player.setComposition(
                CompositionFactory.from(EditTimeline(listOf(clip.copy(audio = previewAdjustment, muted = previewMuted)))),
                previousPosition,
            )
            player.prepare()
            previewFailure = null
        } catch (error: Exception) {
            previewFailure = error.localizedMessage ?: "미리보기 설정을 적용하지 못했습니다."
        }
    }
    LaunchedEffect(draft, muted) {
        delay(250)
        previewAdjustment = draft
        previewMuted = muted
    }
    // Never show the previous clip's peaks while a new source is being decoded.
    val waveformResult by key(clip.uri, clip.startMs, clip.endMs, clip.hasAudio) {
        produceState(WaveformResult(loading = clip.hasAudio)) {
            if (clip.hasAudio) {
                value = WaveformResult(
                    loading = false,
                    waveform = AudioWaveformReader.read(
                        context.applicationContext, Uri.parse(clip.uri), clip.startMs, clip.durationMs,
                        bars = 96,
                    ),
                )
            }
        }
    }
    val editable = clip.hasAudio && !muted
    val limitMs = minOf(clip.durationMs, 5_000L)
    val maxSeconds = (limitMs / 1_000f).coerceAtLeast(0.1f)

    Column(Modifier.fillMaxSize().background(palette.background)) {
        ClipToolHeader("audio", "오디오 편집", "현재 클립 · ${formatTime(clip.durationMs)}", onCancel, onHelp)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            FirstVisitGuideBanner("audio", onHelp)
            if (clip.hasAudio) {
                Box(Modifier.fillMaxWidth().height(200.dp).background(Color.Black)) {
                    AndroidView(
                        factory = { viewContext -> PlayerView(viewContext).apply {
                            this.player = player
                            useController = true
                        } },
                        update = { it.player = player },
                        modifier = Modifier.fillMaxSize().testTag("audio-preview"),
                    )
                }
                previewFailure?.let {
                    Text("미리보기 오류 · $it", color = palette.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                AudioWaveformPreview(waveformResult, clip.durationMs, draft, muted)
                AudioSettingComparison(clip, draft, muted)
            } else {
                Text("이 영상에는 오디오 트랙이 없습니다. 소리가 있는 클립을 선택해 주세요.",
                    color = palette.secondaryText, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("audio-no-track"))
            }
            if (clip.hasAudio && muted) {
                Text("현재 클립이 음소거 상태입니다. 스위치를 끄면 소리 조절을 다시 사용할 수 있습니다.",
                    color = palette.secondaryText, style = MaterialTheme.typography.bodySmall)
            }
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("원본 음량 · $volume%", color = palette.primaryText,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text("음소거", color = palette.secondaryText, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(end = CutSpacing.sm))
                    Switch(
                        checked = clip.hasAudio && muted,
                        onCheckedChange = { muted = it },
                        enabled = clip.hasAudio,
                        modifier = Modifier.testTag("audio-mute-toggle")
                            .semantics { contentDescription = "현재 클립 음소거" },
                    )
                }
                Slider(
                    value = volume.toFloat(), onValueChange = { volume = it.roundToLong().toInt() },
                    valueRange = 0f..100f, enabled = editable,
                    modifier = Modifier.fillMaxWidth().testTag("audio-volume")
                        .semantics { contentDescription = "원본 음량" },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("0%", color = palette.secondaryText, style = MaterialTheme.typography.labelMedium)
                    Text("100%", color = palette.secondaryText, style = MaterialTheme.typography.labelMedium)
                }
            }
            TextButton(onClick = { showFadeDetails = !showFadeDetails },
                enabled = clip.hasAudio,
                modifier = Modifier.fillMaxWidth().heightIn(min = CutSizes.touchTarget)
                    .testTag("audio-fade-toggle")) {
                Text(if (showFadeDetails) "페이드 세부 설정 접기" else "페이드 세부 설정 펼치기")
            }
            if (showFadeDetails) {
                AudioFadeControl("페이드 인", "audio-fade-in", fadeIn, limitMs, maxSeconds, editable) {
                    fadeIn = it
                }
                AudioFadeControl("페이드 아웃", "audio-fade-out", fadeOut, limitMs, maxSeconds, editable) {
                    fadeOut = it
                }
                Text("각각 최대 ${formatTime(limitMs)}까지 0.5초 간격으로 조절합니다. 저장 시 오디오 변환이 필요할 수 있습니다.",
                    color = palette.secondaryText, style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(
                onClick = { volume = 100; fadeIn = 0L; fadeOut = 0L },
                enabled = editable, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("audio-reset"),
                shape = CutShape,
            ) { Text("음량과 페이드 초기화") }
        }
        ClipToolActions {
            OutlinedButton(
                onClick = {
                    if (previewCanLoadMedia(lifecycleOwner)) {
                        runCatching {
                            if (player.isPlaying) {
                                player.pause()
                            } else {
                                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                                player.play()
                            }
                        }.onFailure { previewFailure = "소리 미리보기를 시작하지 못했습니다." }
                    }
                }, enabled = previewActive && clip.hasAudio && previewFailure == null &&
                    previewAdjustment == draft && previewMuted == muted,
                contentPadding = PaddingValues(horizontal = CutSpacing.sm),
                modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("audio-play-preview"),
                shape = CutShape,
            ) {
                Icon(if (playing) CutIcons.Pause else CutIcons.Play, contentDescription = null,
                    modifier = Modifier.size(CutSizes.icon))
                Text(if (playing) "일시정지" else "미리듣기")
            }
            Button(onClick = { onApply(draft, muted) }, enabled = clip.hasAudio,
                contentPadding = PaddingValues(horizontal = CutSpacing.sm),
                modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("audio-apply"),
                shape = CutShape) { Text("오디오 적용") }
        }
    }
}

@Composable
private fun AudioFadeControl(
    label: String,
    tag: String,
    durationMs: Long,
    limitMs: Long,
    maxSeconds: Float,
    enabled: Boolean,
    onChange: (Long) -> Unit,
) {
    val palette = LocalCutPalette.current
    val valueText = formatTime(durationMs)
    Column {
        Text("$label · $valueText", color = palette.primaryText, style = MaterialTheme.typography.titleSmall)
        Slider(
            value = (durationMs / 1_000f).coerceIn(0f, maxSeconds),
            onValueChange = { onChange(((it * 2).roundToLong() * 500L).coerceAtMost(limitMs)) },
            valueRange = 0f..maxSeconds,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag(tag).semantics {
                contentDescription = label
                stateDescription = valueText
            },
        )
    }
}

@Composable
private fun AudioSettingComparison(clip: VideoClip, draft: AudioAdjustment, muted: Boolean) {
    val palette = LocalCutPalette.current
    BoxWithConstraints(Modifier.fillMaxWidth().background(palette.surface, CutShape)
        .padding(CutSpacing.md).testTag("ui05a-audio-summary")) {
        val compact = maxWidth < 260.dp || (maxWidth < 420.dp && LocalDensity.current.fontScale >= 1.5f)
        Column(verticalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
            if (!compact) {
                Row(Modifier.fillMaxWidth()) {
                    Text("설정 비교", modifier = Modifier.weight(1f), color = palette.primaryText,
                        style = MaterialTheme.typography.titleSmall)
                    Text("이전", modifier = Modifier.weight(1f), color = palette.secondaryText,
                        style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.End)
                    Text("현재", modifier = Modifier.weight(1f), color = palette.primaryText,
                        style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.End)
                }
            }
            AudioComparisonRow("volume", "음량", if (clip.muted) "음소거" else "${clip.audio.volumePercent}%",
                if (muted) "음소거" else "${draft.volumePercent}%", compact)
            AudioComparisonRow("fade-in", "페이드 인", formatTime(clip.audio.fadeInMs),
                formatTime(draft.fadeInMs), compact)
            AudioComparisonRow("fade-out", "페이드 아웃", formatTime(clip.audio.fadeOutMs),
                formatTime(draft.fadeOutMs), compact)
        }
    }
}

@Composable
private fun AudioComparisonRow(key: String, label: String, before: String, after: String, compact: Boolean) {
    val palette = LocalCutPalette.current
    val previous = Modifier.testTag("audio-previous-$key")
    val current = Modifier.testTag("audio-current-$key")
    if (compact) {
        Column {
            Text(label, color = palette.primaryText, style = MaterialTheme.typography.titleSmall)
            Text("이전 · $before", modifier = previous, color = palette.secondaryText,
                style = MaterialTheme.typography.bodySmall)
            Text("현재 · $after", modifier = current, color = palette.primaryText,
                style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), color = palette.secondaryText,
                style = MaterialTheme.typography.bodyMedium)
            Text(before, modifier = previous.weight(1f), color = palette.secondaryText,
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
            Text(after, modifier = current.weight(1f), color = palette.primaryText,
                style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.End)
        }
    }
}

@Composable
private fun AudioWaveformPreview(
    result: WaveformResult,
    clipDurationMs: Long,
    draft: AudioAdjustment,
    muted: Boolean,
) {
    val palette = LocalCutPalette.current
    val waveform = result.waveform
    Column(verticalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
        Text("소리 적용 예상 파형", color = palette.primaryText, style = MaterialTheme.typography.titleMedium)
        if (result.loading) {
            Text("오디오 파형을 분석하고 있습니다.", color = palette.secondaryText,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("audio-analyzing"))
        } else if (waveform == null) {
            Text("파형을 불러오지 못했습니다. 소리 조절과 저장은 계속 사용할 수 있습니다.",
                color = palette.secondaryText, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("audio-waveform-unavailable"))
        } else {
            val scope = if (waveform.sampledDurationMs < clipDurationMs)
                "처음 ${formatTime(waveform.sampledDurationMs)}" else "전체 ${formatTime(clipDurationMs)}"
            val status = if (muted) "음소거" else "음량 ${draft.volumePercent}%"
            // Scale against the unedited peaks once so volume and fades stay comparable.
            val reference = remember(waveform) { (waveform.peaks.maxOrNull() ?: 1f).coerceAtLeast(0.01f) }
            Canvas(Modifier.fillMaxWidth().height(88.dp).background(palette.surface, CutShape)
                .testTag("audio-waveform").semantics { contentDescription = "$scope, 원본 파형 대비 $status" }) {
                val center = size.height / 2f
                drawLine(palette.border, Offset(0f, center), Offset(size.width, center), 1.dp.toPx())
                if (!muted) {
                    val step = size.width / waveform.peaks.size
                    waveform.peaks.forEachIndexed { index, peak ->
                        val x = step * (index + 0.5f)
                        val time = waveform.sampledDurationMs * (index + 0.5) / waveform.peaks.size
                        val applied = (peak / reference) * AudioEnvelope.gainAtMs(draft, clipDurationMs, time)
                        val height = applied.coerceIn(0f, 1f) * center * 0.9f
                        if (height > 0f) {
                            drawLine(palette.accent, Offset(x, center - height),
                                Offset(x, center + height), strokeWidth = step * 0.55f)
                        }
                    }
                }
            }
            Text("$scope · 원본 파형 대비 $status", color = palette.secondaryText,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("audio-waveform-range"))
        }
    }
}

private data class WaveformResult(
    val loading: Boolean,
    val waveform: AudioWaveform? = null,
)
