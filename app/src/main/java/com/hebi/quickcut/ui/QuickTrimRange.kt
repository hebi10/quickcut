package com.hebi.quickcut.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.hebi.quickcut.editor.TrimInput
import com.hebi.quickcut.editor.VideoClip
import com.hebi.quickcut.editor.formatTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickTrimRange(clip: VideoClip, onRangeChange: (Long, Long) -> Unit) {
    val palette = LocalCutPalette.current
    val duration = clip.sourceDurationMs
    val start = formatTime(clip.startMs)
    val end = formatTime(clip.endMs)
    Text("자르기 범위", style = MaterialTheme.typography.titleMedium, color = palette.primaryText)
    if (duration >= TrimInput.MIN_DURATION_MS) {
        RangeSlider(
            value = clip.startMs.toFloat()..clip.endMs.toFloat(),
            valueRange = 0f..duration.toFloat(),
            onValueChange = { range ->
                // A Float slider may round the untouched boundary of a long recording.
                val from = if (range.start == clip.startMs.toFloat()) clip.startMs
                    else range.start.toLong().coerceAtLeast(0L)
                val to = if (range.endInclusive == clip.endMs.toFloat()) clip.endMs
                    else if (range.endInclusive == duration.toFloat()) duration
                    else range.endInclusive.toLong().coerceAtMost(duration)
                if (TrimInput.range(from, to, duration) != null) onRangeChange(from, to)
            },
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = "자르기 구간 조절"
                stateDescription = "원본에서 $start 부터 $end 까지"
            },
            startInteractionSource = remember { MutableInteractionSource() },
            endInteractionSource = remember { MutableInteractionSource() },
            startThumb = { TrimHandle() },
            endThumb = { TrimHandle() },
            track = {
                // Sample the source, not the changing selection. Dragging never re-decodes the strip.
                Row(Modifier.fillMaxWidth().height(56.dp).clip(CutSmallShape).drawWithContent {
                    drawContent()
                    val a = clip.startMs.toFloat() / duration
                    val b = clip.endMs.toFloat() / duration
                    val rtl = layoutDirection == LayoutDirection.Rtl
                    val left = size.width * (if (rtl) 1f - b else a)
                    val right = size.width * (if (rtl) 1f - a else b)
                    val dim = Color.Black.copy(alpha = 0.64f)
                    drawRect(dim, size = Size(left, size.height))
                    drawRect(dim, Offset(right, 0f), Size(size.width - right, size.height))
                    val edge = 3.dp.toPx()
                    drawRect(Color.White, Offset(left, 0f), Size(right - left, edge))
                    drawRect(Color.White, Offset(left, size.height - edge), Size(right - left, edge))
                }) {
                    repeat(6) { i ->
                        ClipThumbnail(clip.uri, duration * (2 * i + 1) / 12,
                            Modifier.weight(1f).height(56.dp), exact = true)
                    }
                }
            },
        )
    }
    val range = "$start – $end"
    BoxWithConstraints(
        Modifier.fillMaxWidth().background(palette.surface, CutShape)
            .border(1.dp, palette.border, CutShape)
            .testTag("ui04a-quick-result-summary").padding(CutSpacing.md),
    ) {
        if (maxWidth / LocalDensity.current.fontScale < 300.dp || duration >= 3_600_000L) {
            Column(verticalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
                SummaryField("남길 구간", range, Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SummaryField("원본 길이", formatTime(duration), Modifier.weight(1f))
                    SummaryField("결과 영상", formatTime(clip.durationMs), Modifier.weight(1f), true)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CutSpacing.xs),
                verticalAlignment = Alignment.CenterVertically) {
                SummaryField("원본 길이", formatTime(duration), Modifier.weight(1f))
                SummaryField("남길 구간", range, Modifier.weight(1.95f))
                SummaryField("결과 영상", formatTime(clip.durationMs), Modifier.weight(1.2f), true)
            }
        }
    }
}

@Composable
private fun TrimHandle() {
    Box(
        Modifier.size(18.dp, 60.dp).background(Color.White, CutSmallShape)
            .border(1.dp, Color.Black.copy(alpha = 0.35f), CutSmallShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(3.dp, 21.dp).background(Color.DarkGray, CutSmallShape))
    }
}

@Composable
private fun SummaryField(title: String, value: String, modifier: Modifier, result: Boolean = false) {
    val palette = LocalCutPalette.current
    val emphasis = if (result) Modifier.background(palette.accentMuted, CutSmallShape)
        .padding(CutSpacing.xs) else Modifier
    Column(modifier.then(emphasis), verticalArrangement = Arrangement.spacedBy(CutSpacing.xs)) {
        Text(title, color = palette.secondaryText, style = MaterialTheme.typography.bodySmall)
        Text(value, color = palette.primaryText, style = MaterialTheme.typography.labelLarge,
            fontWeight = if (result) FontWeight.Bold else FontWeight.Medium)
    }
}
