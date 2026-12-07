package com.hebi.quickcut.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.ui.PlayerView
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.media.CompositionFactory
import com.hebi.quickcut.media.FastCutSuggestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Preview owns no editor state: looking, playing or closing cannot approve a cut. */
@Composable
internal fun FastCutPreview(
    suggestion: FastCutSuggestion,
    comparisonLabel: String = "미리보기 · 요청/추천 비교",
    requestedLabel: String = "요청",
    adjustedLabel: String = "추천",
) {
    var expanded by remember(suggestion) { mutableStateOf(false) }
    OutlinedButton(onClick = { expanded = !expanded }, shape = CutShape) {
        Text(if (expanded) "미리보기 닫기" else comparisonLabel)
    }
    if (expanded) FastCutPreviewContent(suggestion, requestedLabel, adjustedLabel)
}

@OptIn(UnstableApi::class, ExperimentalApi::class)
@Composable
private fun FastCutPreviewContent(
    suggestion: FastCutSuggestion,
    requestedLabel: String,
    adjustedLabel: String,
) {
    val palette = LocalCutPalette.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val targets = remember(suggestion) { FastCutPreviewPlan.targets(suggestion) }
    if (targets.isEmpty()) return
    var selectedIndex by remember(suggestion) { mutableStateOf(0) }
    val target = targets[selectedIndex]
    val player = remember(context, suggestion) { CompositionPlayer.Builder(context.applicationContext).build() }
    var playbackError by remember { mutableStateOf(false) }
    var playingLabel by remember { mutableStateOf<String?>(null) }
    var previewTimeline by remember(player) { mutableStateOf(EditTimeline()) }
    var previewPosition by remember(player) { mutableStateOf(0L) }
    val preview = remember(player) {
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
            timeline = { previewTimeline },
            modelPosition = { previewPosition },
            publishPosition = { previewPosition = it },
            initiallyActive = false,
        )
    }
    val previewActive = rememberPreviewActive(preview, onError = { playbackError = true })
    DisposableEffect(player, preview) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { playbackError = true }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) preview.synchronizePosition()
            }
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) { preview.synchronizePosition() }
        }
        player.addListener(listener)
        onDispose {
            preview.setActive(false)
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(target) {
        preview.pause()
        previewTimeline = EditTimeline()
        previewPosition = 0L
        preview.onModelChanged()
        preview.replaceTimeline(previewTimeline)
        playingLabel = null
        playbackError = false
    }
    fun play(timeline: EditTimeline, label: String) {
        if (!previewCanLoadMedia(lifecycleOwner)) return
        playbackError = false
        try {
            preview.pause()
            previewTimeline = FastCutPreviewPlan.window(timeline, target)
            previewPosition = 0L
            preview.onModelChanged()
            preview.setActive(true)
            if (!preview.replaceTimeline(previewTimeline)) return
            // Each comparison click deliberately starts its window at zero.
            preview.seek(0L)
            preview.togglePlayback()
            playingLabel = label
        } catch (_: Exception) { playbackError = true }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            TextButton(onClick = { selectedIndex-- }, enabled = selectedIndex > 0) { Text("이전") }
            Text(target.label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { selectedIndex++ }, enabled = selectedIndex < targets.lastIndex) { Text("다음") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BoundaryFrame(requestedLabel, suggestion.requested, target, previewActive, Modifier.weight(1f))
            BoundaryFrame(adjustedLabel, suggestion.adjusted, target, previewActive, Modifier.weight(1f))
        }
        Text("위 이미지는 경계 시각에 가장 가까운 화면입니다. 아래 재생으로 실제 남길 구간을 확인하세요.",
            style = MaterialTheme.typography.bodySmall, color = palette.secondaryText)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { play(suggestion.requested, requestedLabel) }, modifier = Modifier.weight(1f), shape = CutShape) {
                Text("$requestedLabel 재생")
            }
            OutlinedButton(onClick = { play(suggestion.adjusted, adjustedLabel) }, modifier = Modifier.weight(1f), shape = CutShape) {
                Text("$adjustedLabel 재생")
            }
        }
        if (playingLabel != null) {
            Text("$playingLabel · 최대 3초", style = MaterialTheme.typography.bodySmall)
            AndroidView(
                factory = { viewContext -> PlayerView(viewContext).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    this.player = player
                    useController = true
                } },
                update = { it.player = player },
                modifier = Modifier.fillMaxWidth().height(180.dp),
            )
        }
        if (playbackError) Text("이 기기에서 미리보기를 재생하지 못했습니다. 시간 안내를 확인한 뒤 저장 방식을 직접 선택할 수 있습니다.",
            color = palette.secondaryText, style = MaterialTheme.typography.bodySmall)
        Text("미리보기만으로 자르기 위치가 변경되지는 않습니다.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun BoundaryFrame(label: String, timeline: EditTimeline, target: FastCutPreviewTarget,
    active: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val frame = FastCutPreviewPlan.frame(timeline, target)
    var bitmap by remember(frame) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(frame) { mutableStateOf(true) }
    LaunchedEffect(frame, active) {
        if (!active || bitmap != null || !previewCanLoadMedia(lifecycleOwner)) return@LaunchedEffect
        loading = true
        bitmap = withContext(Dispatchers.IO) {
            ensureActive()
            val retriever = MediaMetadataRetriever()
            try {
                ensureActive()
                retriever.setDataSource(context, Uri.parse(frame.first.uri))
                ensureActive()
                retriever.getScaledFrameAtTime(frame.second, MediaMetadataRetriever.OPTION_CLOSEST, 320, 180)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            finally { runCatching { retriever.release() } }
        }
        loading = false
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        val ready = bitmap
        if (ready != null) Image(ready.asImageBitmap(), "$label ${target.label}", Modifier.fillMaxWidth().height(90.dp))
        else Text(if (loading) "화면 불러오는 중" else "화면을 읽을 수 없음", style = MaterialTheme.typography.bodySmall)
        Text(preciseTime(frame.second), style = MaterialTheme.typography.bodySmall)
    }
}
