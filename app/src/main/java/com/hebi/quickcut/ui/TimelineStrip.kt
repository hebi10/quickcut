package com.hebi.quickcut.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.TrimInput
import com.hebi.quickcut.editor.VideoClip
import com.hebi.quickcut.editor.formatTime
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
fun TimelineStrip(
    timeline: EditTimeline,
    selectedId: Long?,
    playheadMs: Long,
    onSelect: (Long) -> Unit,
    onMove: (Long, Int) -> Unit,
    onTrim: (Long, Long, Long) -> Unit,
    onTrimStart: () -> Unit,
    onTrimEnd: () -> Unit,
    showHint: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val palette = LocalCutPalette.current
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    val totalDurationMs = remember(timeline) { timeline.totalDurationMs }
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Column(modifier.background(palette.surface).padding(bottom = CutSpacing.sm)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = CutSpacing.md)) {
            val scaleWidth = maxWidth / fontScale
            val heading: @Composable () -> Unit = {
                Text("타임라인", style = MaterialTheme.typography.titleSmall,
                    color = palette.primaryText)
            }
            val duration: @Composable () -> Unit = {
                Text("전체 " + formatTime(totalDurationMs), style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace, color = palette.secondaryText)
            }
            val zoomControls: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { zoom = (zoom / 2f).coerceAtLeast(1f) },
                        enabled = zoom > 1f, shape = CutShape,
                        modifier = Modifier.size(CutSizes.touchTarget)
                            .semantics { contentDescription = "타임라인 축소" },
                        contentPadding = PaddingValues(0.dp),
                    ) { Text("−", style = MaterialTheme.typography.titleMedium) }
                    Text("확대 " + zoom.toInt() + "배", style = MaterialTheme.typography.labelMedium,
                        color = palette.primaryText)
                    TextButton(
                        onClick = { zoom = (zoom * 2f).coerceAtMost(16f) },
                        enabled = zoom < 16f, shape = CutShape,
                        modifier = Modifier.size(CutSizes.touchTarget)
                            .semantics { contentDescription = "타임라인 확대" },
                        contentPadding = PaddingValues(0.dp),
                    ) { Text("+", style = MaterialTheme.typography.titleMedium) }
                }
            }
            if (scaleWidth < 240.dp) {
                Column(Modifier.fillMaxWidth().padding(top = CutSpacing.sm)) {
                    heading()
                    duration()
                    zoomControls()
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (scaleWidth < 360.dp) {
                        Column(Modifier.weight(1f)) {
                            heading()
                            duration()
                        }
                    } else {
                        heading()
                        Spacer(Modifier.width(CutSpacing.sm))
                        Box(Modifier.weight(1f)) { duration() }
                    }
                    zoomControls()
                }
            }
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(timeline.clips, key = { _, clip -> clip.id }) { index, clip ->
                val isSelected = selectedId == clip.id
                val clipStart = timeline.startOf(index)
                val clipEnd = timeline.startOf(index + 1)
                val isActive = playheadMs >= clipStart &&
                    (playheadMs < clipEnd || index == timeline.clips.lastIndex)
                val baseWidth = if (isSelected) 190f else (clip.durationMs / 200f).coerceIn(120f, 260f)
                val tileWidth = (maxOf(baseWidth, 120f * fontScale) * zoom).coerceAtMost(3_200f).dp
                val tileHeight = maxOf(if (showHint) 80.dp else 68.dp, 54.dp * fontScale)
                val tilePx = with(LocalDensity.current) { tileWidth.toPx() }
                val currentTilePx by rememberUpdatedState(tilePx)
                val currentClip by rememberUpdatedState(clip)
                val currentMove by rememberUpdatedState(onMove)
                val currentTrim by rememberUpdatedState(onTrim)
                var dragOffsetPx by remember(clip.id) { mutableFloatStateOf(0f) }

                BoxWithConstraints(
                    modifier = Modifier
                        .offset { IntOffset(dragOffsetPx.roundToInt(), 0) }
                        .width(tileWidth).height(tileHeight)
                        .clip(CutSmallShape)
                        .border(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) palette.accent else palette.border,
                            shape = CutSmallShape,
                        )
                        .pointerInput(clip.id) {
                            detectDragGesturesAfterLongPress(
                                onDragEnd = {
                                    if (abs(dragOffsetPx) >=
                                        minOf(currentTilePx * 0.3f, 128.dp.toPx())
                                    ) {
                                        currentMove(clip.id, if (dragOffsetPx > 0f) 1 else -1)
                                    }
                                    dragOffsetPx = 0f
                                },
                                onDragCancel = { dragOffsetPx = 0f },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragOffsetPx += dragAmount.x
                                },
                            )
                        }
                        .clickable(onClickLabel = "클립 선택") { onSelect(clip.id) }
                        .semantics {
                            selected = isSelected
                            if (isActive) stateDescription = "현재 재생 위치"
                        },
                ) {
                    // Keep the time labels and the playhead outside the opaque trim grips.
                    val edge = if (isSelected) 12.dp else 2.dp
                    val labelInset = edge + CutSpacing.xs
                    TimelineFrames(clip, tileWidth)
                    if (isActive) {
                        val fraction = ((playheadMs - clipStart).toFloat() / (clipEnd - clipStart).coerceAtLeast(1L))
                            .coerceIn(0f, 1f)
                        val markerWidth = 5.dp
                        val markerX = edge + (maxWidth - edge * 2f - markerWidth) * fraction
                        Box(
                            Modifier.offset(x = markerX).width(markerWidth).fillMaxHeight()
                                .testTag("ui04a-playhead-" + clip.id)
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 1.dp).background(palette.timelineMarker),
                        )
                    }
                    val caption = Modifier.background(Color.Black.copy(alpha = 0.76f), CutSmallShape)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                    Text(
                        "클립 " + (index + 1),
                        color = Color.White, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.TopStart)
                            .padding(start = labelInset, top = 5.dp).then(caption),
                    )
                    Text(
                        formatTime(clip.durationMs), color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.align(Alignment.BottomStart)
                            .padding(start = labelInset, bottom = 5.dp).then(caption),
                    )
                    if (clip.muted) {
                        Text(
                            "무음", color = Color.White, style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.align(Alignment.TopEnd)
                                .padding(end = labelInset, top = 5.dp).then(caption),
                        )
                    }
                    if (isSelected) {
                        TrimHandle(
                            clipId = clip.id,
                            start = true,
                            modifier = Modifier.align(Alignment.CenterStart),
                            onDragStart = onTrimStart,
                            onDragEnd = onTrimEnd,
                            onDragAmount = { dx ->
                                val c = currentClip
                                if (c.endMs < TrimInput.MIN_DURATION_MS) return@TrimHandle
                                val deltaMs = (dx / currentTilePx * c.durationMs).roundToLong()
                                val next = (c.startMs + deltaMs)
                                    .coerceIn(0L, c.endMs - TrimInput.MIN_DURATION_MS)
                                if (next != c.startMs) currentTrim(c.id, next, c.endMs)
                            },
                        )
                        TrimHandle(
                            clipId = clip.id,
                            start = false,
                            modifier = Modifier.align(Alignment.CenterEnd),
                            onDragStart = onTrimStart,
                            onDragEnd = onTrimEnd,
                            onDragAmount = { dx ->
                                val c = currentClip
                                if (c.sourceDurationMs - c.startMs < TrimInput.MIN_DURATION_MS) return@TrimHandle
                                val deltaMs = (dx / currentTilePx * c.durationMs).roundToLong()
                                val next = (c.endMs + deltaMs)
                                    .coerceIn(c.startMs + TrimInput.MIN_DURATION_MS, c.sourceDurationMs)
                                if (next != c.endMs) currentTrim(c.id, c.startMs, next)
                            },
                        )
                    }
                }
            }
        }
        if (showHint) {
            Text(
                if (timeline.clips.size > 1) "양끝을 끌어 자르기 · 길게 눌러 한 칸씩 이동"
                else "양끝을 끌어 남길 구간을 조절하세요.",
                color = palette.secondaryText, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = CutSpacing.md).padding(top = CutSpacing.xs),
            )
        }
    }
}

internal fun timelineFrameTimes(startMs: Long, endMs: Long, width: Dp): List<Long> {
    val duration = endMs - startMs
    val slots = (width / 96.dp).roundToInt().coerceIn(1, 6)
    val count = minOf(slots, (duration / 250L).coerceIn(1L, 6L).toInt())
    return List(count) { index ->
        startMs + (duration * ((index + 0.5) / count)).toLong()
    }
}

@Composable
private fun TimelineFrames(clip: VideoClip, width: Dp) {
    // Keep the last frames visible during a trim. Only request new frames once
    // the range settles, using ClipThumbnail's shared, bounded dispatcher.
    var samples by remember(clip.id, clip.uri) {
        mutableStateOf(timelineFrameTimes(clip.startMs, clip.endMs, width))
    }
    LaunchedEffect(clip.uri, clip.startMs, clip.endMs, width) {
        val next = timelineFrameTimes(clip.startMs, clip.endMs, width)
        if (next != samples) {
            delay(160L)
            samples = next
        }
    }
    Row(Modifier.fillMaxWidth().fillMaxHeight()) {
        samples.forEach { position ->
            ClipThumbnail(clip.uri, position, Modifier.weight(1f).fillMaxHeight(), exact = true)
        }
    }
}

@Composable
private fun TrimHandle(
    clipId: Long,
    start: Boolean,
    modifier: Modifier,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
    onDragAmount: (Float) -> Unit,
) {
    val palette = LocalCutPalette.current
    val updatedCallback by rememberUpdatedState(onDragAmount)
    val updatedStart by rememberUpdatedState(onDragStart)
    val updatedEnd by rememberUpdatedState(onDragEnd)
    Box(
        modifier = modifier
            .width(CutSizes.touchTarget).fillMaxHeight()
            .testTag(if (start) "ui04a-trim-start-$clipId" else "ui04a-trim-end-$clipId")
            .semantics {
                contentDescription = if (start) "시작 자르기 핸들" else "끝 자르기 핸들"
            }
            .pointerInput(clipId, start) {
                detectDragGestures(
                    onDragStart = { updatedStart() },
                    onDragEnd = { updatedEnd() },
                    onDragCancel = { updatedEnd() },
                ) { change, dragAmount ->
                    change.consume()
                    updatedCallback(dragAmount.x)
                }
            },
        contentAlignment = if (start) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        Box(
            modifier = Modifier.width(12.dp).fillMaxHeight()
                .background(palette.accent),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.width(3.dp).height(24.dp)
                .background(palette.onAccent, CutSmallShape))
        }
    }
}

