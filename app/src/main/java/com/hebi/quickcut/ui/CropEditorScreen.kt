package com.hebi.quickcut.ui

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.hebi.quickcut.editor.CropGeometry
import com.hebi.quickcut.editor.CropRatio
import com.hebi.quickcut.editor.CropRegion
import com.hebi.quickcut.editor.VideoClip
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class CropPreviewSource(
    val width: Int,
    val height: Int,
    val image: android.graphics.Bitmap?,
)

@Composable
fun CropEditorScreen(
    clip: VideoClip,
    onApply: (CropRegion?) -> Unit,
    onCancel: () -> Unit,
    onHelp: (String) -> Unit = {},
) {
    val palette = LocalCutPalette.current
    BackHandler(onBack = onCancel)
    val context = LocalContext.current
    val source by produceState<CropPreviewSource?>(null, clip.uri, clip.startMs) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context.applicationContext, Uri.parse(clip.uri))
                    val originalW = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val originalH = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val rotation = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    val (width, height) = if (rotation % 180 != 0) originalH to originalW
                        else originalW to originalH
                    require(width > 0 && height > 0)
                    // A single detail frame for the full preview. Keep it out of the strip cache.
                    val frame = runCatching {
                        retriever.getScaledFrameAtTime(
                            clip.startMs.coerceAtLeast(0L) * 1_000L,
                            MediaMetadataRetriever.OPTION_CLOSEST, 1080, 1080,
                        )
                    }.getOrNull()
                    CropPreviewSource(width, height, frame)
                } finally {
                    retriever.release()
                }
            }.getOrElse { CropPreviewSource(0, 0, null) }
        }
    }
    val regionSaver = listSaver<CropRegion, Float>(
        save = { listOf(it.left, it.top, it.right, it.bottom) },
        restore = { CropRegion(it[0], it[1], it[2], it[3]) },
    )
    var region by rememberSaveable(clip.id, stateSaver = regionSaver) {
        mutableStateOf(clip.crop ?: CropRegion.FULL)
    }
    val latestRegion by rememberUpdatedState(region)
    var preset by rememberSaveable(clip.id) {
        mutableStateOf(if (clip.crop == null) CropRatio.ORIGINAL else CropRatio.FREE)
    }
    var showFineControls by rememberSaveable(clip.id) { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(palette.background)) {
      ClipToolHeader("crop", "화면 비율·크롭", "선택한 클립에만 적용", onCancel, onHelp)
      Column(Modifier.weight(1f).verticalScroll(rememberScrollState())
        .padding(CutSpacing.lg), verticalArrangement = Arrangement.spacedBy(CutSpacing.md)) {
        FirstVisitGuideBanner("crop", onHelp)

        if (source == null) {
            Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            Text("원본 프레임 정보를 확인하고 있습니다.", color = palette.secondaryText)
        } else if (source?.width == 0 || source?.height == 0) {
            Text("영상 프레임 정보를 읽지 못했습니다. 원본 파일을 확인해 주세요.",
                color = palette.error)
            OutlinedButton(onClick = onCancel) { Text("편집 화면으로") }
        } else {
            val active = requireNotNull(source)
            val ratioLabel = active.aspectLabel(region)
            val rangeLabel = "가로 ${(region.width * 100f).roundToInt()}% · 세로 ${(region.height * 100f).roundToInt()}%"
            BoxWithConstraints(Modifier.fillMaxWidth().background(Color.Black),
                contentAlignment = Alignment.Center) {
                val aspect = active.width.toFloat() / active.height
                val frameHeight = minOf(320.dp, maxWidth / aspect)
                val frameWidth = frameHeight * aspect
                Box(
                    Modifier.size(frameWidth, frameHeight)
                        .background(Color.Black)
                        .testTag("crop-preview")
                        .semantics { stateDescription = "선택 영역 $ratioLabel, $rangeLabel" }
                        .pointerInput(frameWidth, frameHeight) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val updated = latestRegion.zoom(zoom)
                                region = updated.move(
                                    pan.x / size.width.coerceAtLeast(1).toFloat(),
                                    pan.y / size.height.coerceAtLeast(1).toFloat(),
                                )
                            }
                        }
                        .drawWithContent {
                            drawContent()
                            val left = region.left * size.width
                            val top = region.top * size.height
                            val right = region.right * size.width
                            val bottom = region.bottom * size.height
                            val shade = Color.Black.copy(alpha = 0.56f)
                            drawRect(shade, size = Size(size.width, top))
                            drawRect(shade, Offset(0f, top), Size(left, bottom - top))
                            drawRect(shade, Offset(right, top), Size(size.width - right, bottom - top))
                            drawRect(shade, Offset(0f, bottom), Size(size.width, size.height - bottom))
                            // Keep a clear edge on both light and dark frames without implying corner handles.
                            val bounds = Size(right - left, bottom - top)
                            drawRect(Color.Black.copy(alpha = 0.52f), Offset(left, top), bounds,
                                style = Stroke(width = 4.dp.toPx()))
                            drawRect(Color.White, Offset(left, top), bounds,
                                style = Stroke(width = 2.dp.toPx()))
                            for (i in 1..2) {
                                val x = left + (right - left) * i / 3f
                                val y = top + (bottom - top) * i / 3f
                                val grid = Color.White.copy(alpha = 0.72f)
                                drawLine(grid, Offset(x, top), Offset(x, bottom), strokeWidth = 1.dp.toPx())
                                drawLine(grid, Offset(left, y), Offset(right, y), strokeWidth = 1.dp.toPx())
                            }
                        }
                ) {
                    if (active.image != null) {
                        Image(
                            bitmap = requireNotNull(active.image).asImageBitmap(),
                            contentDescription = "원본 영상 크롭 미리보기",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            if (active.image == null) {
                Text("첫 화면을 불러오지 못했습니다. 원본 크기를 기준으로 범위를 표시합니다.",
                    color = palette.warning, style = MaterialTheme.typography.bodySmall)
            }
            Text("한 손가락으로 범위를 옮기고 두 손가락으로 확대하거나 축소하세요.",
                color = palette.secondaryText, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("선택한 비율 · ${preset.label}", color = palette.primaryText,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).testTag("ui07a-crop-current-ratio"))
                TextButton(onClick = {
                    preset = CropRatio.ORIGINAL
                    region = CropRegion.FULL
                }, modifier = Modifier.heightIn(min = CutSizes.touchTarget).testTag("crop-reset")) {
                    Text("초기화")
                }
            }
            val chooseRatio: (CropRatio) -> Unit = { ratio ->
                if (ratio == CropRatio.ORIGINAL) region = CropRegion.FULL
                else if (ratio != CropRatio.FREE) {
                    region = CropGeometry.centerForRatio(active.width, active.height, ratio)
                }
                preset = ratio
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compact = maxWidth < 480.dp || LocalDensity.current.fontScale >= 1.5f
                val columns = if (compact) 3 else CropRatio.entries.size
                Column(verticalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
                    CropRatio.entries.chunked(columns).forEach { ratios ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CutSpacing.sm)) {
                            ratios.forEach { ratio ->
                                CropRatioOption(ratio, preset == ratio, Modifier.weight(1f)) {
                                    chooseRatio(ratio)
                                }
                            }
                        }
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(CutSpacing.xs)) {
                Text("선택 영역 · $ratioLabel", color = palette.primaryText,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.testTag("crop-selected-aspect"))
                Text("원본 대비 $rangeLabel", color = palette.secondaryText,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("ui05a-crop-selection"))
            }
            TextButton(
                onClick = { showFineControls = !showFineControls },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .testTag("crop-advanced-transform-toggle"),
            ) { Text(if (showFineControls) "세부 위치 조절 접기" else "세부 위치 조절 펼치기") }
            if (showFineControls) {
            BoxWithConstraints(Modifier.fillMaxWidth().testTag("ui05a-crop-controls")) {
                if (maxWidth < 400.dp || LocalDensity.current.fontScale >= 1.5f) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CropNudgeButton("축소", Modifier.weight(1f)) {
                                region = region.zoom(1f / 1.15f)
                            }
                            CropNudgeButton("확대", Modifier.weight(1f)) {
                                region = region.zoom(1.15f)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CropNudgeButton("왼쪽", Modifier.weight(1f)) {
                                region = region.move(-0.05f, 0f)
                            }
                            CropNudgeButton("오른쪽", Modifier.weight(1f)) {
                                region = region.move(0.05f, 0f)
                            }
                        }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CropNudgeButton("축소", Modifier.weight(1f)) {
                            region = region.zoom(1f / 1.15f)
                        }
                        CropNudgeButton("왼쪽", Modifier.weight(1f)) {
                            region = region.move(-0.05f, 0f)
                        }
                        CropNudgeButton("오른쪽", Modifier.weight(1f)) {
                            region = region.move(0.05f, 0f)
                        }
                        CropNudgeButton("확대", Modifier.weight(1f)) {
                            region = region.zoom(1.15f)
                        }
                    }
                }
            }
            }
            if (preset == CropRatio.FREE) {
                Text("자유 비율 크기", color = palette.primaryText,
                    style = MaterialTheme.typography.titleSmall)
                Text("가로 ${(region.width * 100f).roundToInt()}%",
                    color = palette.secondaryText)
                Slider(value = region.width, onValueChange = {
                    region = region.resize(it, region.height)
                }, valueRange = 0.05f..1f, modifier = Modifier.testTag("crop-free-width"))
                Text("세로 ${(region.height * 100f).roundToInt()}%",
                    color = palette.secondaryText)
                Slider(value = region.height, onValueChange = {
                    region = region.resize(region.width, it)
                }, valueRange = 0.05f..1f, modifier = Modifier.testTag("crop-free-height"))
            }
            Text("크롭한 영상은 저장 전에 재인코딩 여부를 확인합니다.",
                color = palette.secondaryText,
                style = MaterialTheme.typography.bodySmall)
        }
      }
      ClipToolActions {
          OutlinedButton(onClick = onCancel,
              modifier = Modifier.weight(1f).heightIn(min = 52.dp),
              shape = CutShape) { Text("취소") }
          Button(onClick = { onApply(region.takeUnless { it.isWholeFrame }) },
              enabled = source?.width?.let { it > 0 } == true,
              modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("crop-apply"),
              shape = CutShape) { Text("크롭 적용") }
      }
    }
}

// The free preset keeps the last region. Report the actual visible aspect, including rotation.
private fun CropPreviewSource.aspectLabel(region: CropRegion): String {
    val aspect = (width * region.width) / (height * region.height)
    return CropRatio.entries.firstOrNull { ratio ->
        ratio.aspect?.let { abs(aspect - it) < 0.001f } == true
    }?.label ?: String.format(Locale.getDefault(), "%.2f:1", aspect)
}

@Composable
private fun CropRatioOption(
    ratio: CropRatio,
    isSelected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalCutPalette.current
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = CutSizes.touchTarget)
            .testTag("crop-preset-${ratio.name}").semantics { selected = isSelected },
        contentPadding = PaddingValues(horizontal = CutSpacing.xs, vertical = CutSpacing.sm),
        border = BorderStroke(1.dp, if (isSelected) palette.accent else palette.border),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (isSelected) palette.accent else palette.surface,
            contentColor = if (isSelected) palette.onAccent else palette.primaryText,
        ),
        shape = CutShape,
    ) { Text(ratio.label, style = MaterialTheme.typography.labelLarge) }
}

@Composable
private fun CropNudgeButton(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = CutShape,
    ) {
        Text(label)
    }
}
