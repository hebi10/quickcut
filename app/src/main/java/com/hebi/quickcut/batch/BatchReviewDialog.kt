package com.hebi.quickcut.batch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hebi.quickcut.editor.OriginalAction
import com.hebi.quickcut.editor.VideoClip
import com.hebi.quickcut.media.ExportMode
import com.hebi.quickcut.media.ExportStorage
import com.hebi.quickcut.ui.CutChoice
import com.hebi.quickcut.ui.CutChoiceDropdown
import com.hebi.quickcut.ui.CutDialogShape
import com.hebi.quickcut.ui.CutShape
import com.hebi.quickcut.ui.FastCutPreview
import com.hebi.quickcut.ui.LocalCutPalette
import com.hebi.quickcut.ui.preciseSeconds
import com.hebi.quickcut.ui.preciseTime

private enum class BatchReviewMethod(val label: String, val tag: String) {
    FILES("영상별 설정 사용", "batch-review-method-files"),
    EXACT("설정한 구간으로 저장", "batch-review-method-exact"),
    FAST("빠른 저장이 가능한 영상만 저장", "batch-review-method-fast"),
}

@Composable
internal fun BatchReviewDialog(
    overview: BatchExportOverview,
    templateSummary: String?,
    onDismiss: () -> Unit,
    onSubmit: (Map<String, BatchExportChoice>) -> Unit,
    onAutomatic: () -> Unit,
    onRecommended: () -> Unit,
    originalAction: OriginalAction = OriginalAction.KEEP,
) {
    val palette = LocalCutPalette.current
    val files = overview.reviewedFiles
    // The screen binds this state to a live review generation. Never put media or URIs in the bundle.
    val choiceSaver = remember(overview) {
        listSaver<Map<String, BatchExportChoice>, String>(
            save = { choices -> files.map { choices.getValue(it.uri).name } },
            restore = { names ->
                if (names.size != files.size) null else files.indices.associate { index ->
                    files[index].uri to BatchExportChoice.valueOf(names[index])
                }
            },
        )
    }
    var fileChoices by rememberSaveable(overview, stateSaver = choiceSaver) {
        mutableStateOf(BatchExportChoicePolicy.defaults(files))
    }
    var method by rememberSaveable(overview) { mutableStateOf(BatchReviewMethod.FILES) }
    var showMethods by remember(overview) { mutableStateOf(false) }
    var showFiles by remember(overview) { mutableStateOf(false) }
    var expandedFile by remember(overview) { mutableStateOf<String?>(null) }
    var changedFirst by remember(overview) { mutableStateOf(emptySet<String>()) }
    val listState = rememberLazyListState()
    val exactChoices = remember(files) { BatchExportChoicePolicy.shortcutChoices(files, ExportMode.ALLOW_REENCODE) }
    val fastChoices = remember(files) {
        BatchExportChoicePolicy.fastChoices(files)
    }
    val choices = when (method) {
        BatchReviewMethod.FILES -> fileChoices
        BatchReviewMethod.EXACT -> exactChoices
        BatchReviewMethod.FAST -> fastChoices
    }
    val saveCount = choices.values.count { it != BatchExportChoice.SKIP }
    val skippedCount = files.size - saveCount
    val includedAfterExcluding = if (method == BatchReviewMethod.FILES) 0 else files.count {
        fileChoices[it.uri] == BatchExportChoice.SKIP && choices[it.uri] != BatchExportChoice.SKIP
    }
    val changedFiles = files.filter { choices[it.uri] == BatchExportChoice.RECOMMENDED }
    val visibleFiles = remember(files, changedFirst) {
        val (first, rest) = files.partition { it.uri in changedFirst }
        first + rest
    }
    val fastOptionAvailable = fastChoices.values.any { it != BatchExportChoice.SKIP }
    val noSaveReason = when {
        files.isEmpty() -> "확인할 영상이 없어요."
        saveCount > 0 -> null
        files.any { it.canSaveExact || it.canRecommend } -> "모든 영상이 저장 대상에서 제외됐어요."
        else -> "지금 저장할 수 있는 영상이 없어요."
    }
    val firstUnavailable = if (saveCount == 0 && files.none { it.canSaveExact || it.canRecommend }) files.firstOrNull {
        it.unavailableReason != null || it.exactUnavailableReason != null
    } else null

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            val footerMaxHeight = maxHeight * 0.49f
            val wideFooter = (minOf(maxWidth, 680.dp) - 32.dp) / LocalDensity.current.fontScale >= 340.dp
            Surface(
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth()
                    .heightIn(max = maxHeight * 0.96f).testTag("batch-review-dialog"),
                color = palette.panel,
                contentColor = palette.primaryText,
                shape = CutDialogShape,
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "저장 전 확인",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false).fillMaxWidth().testTag("batch-review-list"),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "summary") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "영상 ${files.size}개 선택" +
                                        if (skippedCount > 0) " · ${skippedCount}개 제외" else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                                if (method != BatchReviewMethod.FILES) {
                                    BatchReviewNote("‘${method.label}’을 영상별 설정 대신 적용해요.")
                                    if (includedAfterExcluding > 0) {
                                        BatchReviewNote("영상별로 제외했던 영상 ${includedAfterExcluding}개도 저장해요.", caution = true)
                                    }
                                }
                                noSaveReason?.let { BatchReviewNote(it, caution = true) }
                                firstUnavailable?.let { file ->
                                    BatchReviewNote(
                                        "${file.displayName} · ${file.unavailableReason ?: file.exactUnavailableReason}",
                                        caution = true,
                                    )
                                }
                                if (changedFiles.isNotEmpty()) {
                                    BatchReviewNote(
                                        "영상 ${changedFiles.size}개는 빠르게 저장하기 위해 앞이나 뒤가 더 잘려요.",
                                        caution = true,
                                    )
                                    TextButton(
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("batch-review-changed-files"),
                                        onClick = {
                                            changedFirst = changedFiles.map { it.uri }.toSet()
                                            showFiles = true
                                            showMethods = false
                                            expandedFile = changedFiles.first().uri
                                            // The three preceding items are the summary and the two disclosure rows.
                                            listState.requestScrollToItem(3)
                                        },
                                    ) {
                                        Text(if (method == BatchReviewMethod.FILES) "잘리는 구간 확인·변경" else "잘리는 구간 확인")
                                    }
                                }
                                overview.storageWarning?.let {
                                    BatchReviewNote("전체 영상 기준 · $it", caution = true)
                                }
                                when (originalAction) {
                                    OriginalAction.KEEP -> Unit
                                    OriginalAction.TRASH -> BatchReviewNote(
                                        "저장한 영상의 원본은 휴지통으로 옮기기 전에 다시 확인해요.",
                                        caution = true,
                                    )
                                    OriginalAction.DELETE -> BatchReviewNote(
                                        "저장한 영상의 원본은 영구 삭제하기 전에 다시 확인해요.",
                                        caution = true,
                                    )
                                }
                            }
                        }
                        item(key = "methods") {
                            Column {
                                BatchReviewDisclosure(
                                    text = "다른 저장 방법",
                                    expanded = showMethods,
                                    modifier = Modifier.testTag("batch-review-methods"),
                                    onClick = { showMethods = !showMethods },
                                )
                                if (showMethods) {
                                    Column(Modifier.selectableGroup()) {
                                        BatchReviewMethod.entries.forEach { option ->
                                            if (option != BatchReviewMethod.FAST || fastOptionAvailable) {
                                                val enabled = when (option) {
                                                    BatchReviewMethod.FILES -> true
                                                    BatchReviewMethod.EXACT -> exactChoices.containsValue(BatchExportChoice.EXACT)
                                                    BatchReviewMethod.FAST -> fastOptionAvailable
                                                }
                                                Row(
                                                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                                        .testTag(option.tag)
                                                        .selectable(
                                                            selected = method == option,
                                                            enabled = enabled,
                                                            role = Role.RadioButton,
                                                            onClick = {
                                                                method = option
                                                                showMethods = false
                                                                expandedFile = null
                                                                changedFirst = emptySet()
                                                                listState.requestScrollToItem(0)
                                                            },
                                                        )
                                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    RadioButton(selected = method == option, onClick = null, enabled = enabled)
                                                    Text(
                                                        option.label,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = if (enabled) palette.primaryText else palette.secondaryText,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item(key = "files") {
                            Column {
                                HorizontalDivider(color = palette.border)
                                BatchReviewDisclosure(
                                    text = if (method == BatchReviewMethod.FILES) "영상별 설정" else "영상별 저장 결과",
                                    expanded = showFiles,
                                    modifier = Modifier.testTag("batch-review-files"),
                                    onClick = {
                                        showFiles = !showFiles
                                        expandedFile = null
                                        changedFirst = emptySet()
                                    },
                                )
                                if (showFiles) {
                                    templateSummary?.let { BatchReviewNote(it) }
                                    if (overview.datedCopyStorageAdvisory) {
                                        BatchReviewNote(ExportStorage.DATED_COPY_STORAGE_ADVISORY)
                                    }
                                }
                            }
                        }
                        if (showFiles) {
                            items(visibleFiles, key = { "video:${it.uri}" }) { file ->
                                BatchReviewFile(
                                    file = file,
                                    choice = choices.getValue(file.uri),
                                    method = method,
                                    expanded = expandedFile == file.uri,
                                    onToggle = { expandedFile = if (expandedFile == file.uri) null else file.uri },
                                    onChoice = { newChoice -> fileChoices = fileChoices + (file.uri to newChoice) },
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = palette.border)
                    val submit: () -> Unit = {
                        when (method) {
                            BatchReviewMethod.FILES -> onSubmit(fileChoices.toMap())
                            BatchReviewMethod.EXACT -> onAutomatic()
                            BatchReviewMethod.FAST -> onRecommended()
                        }
                    }
                    val footer = Modifier.fillMaxWidth().heightIn(max = footerMaxHeight)
                        .verticalScroll(rememberScrollState()).testTag("batch-review-footer")
                    if (wideFooter) {
                        Row(footer, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            BatchReviewBack(onDismiss, Modifier.weight(1f))
                            BatchReviewSubmit(saveCount, files.isNotEmpty(), Modifier.weight(1f), submit)
                        }
                    } else {
                        Column(footer, horizontalAlignment = Alignment.End) {
                            BatchReviewSubmit(saveCount, files.isNotEmpty(), Modifier.fillMaxWidth(), submit)
                            BatchReviewBack(onDismiss, Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchReviewNote(text: String, caution: Boolean = false) {
    val palette = LocalCutPalette.current
    Text(text, style = MaterialTheme.typography.bodyMedium,
        color = if (caution) palette.warning else palette.secondaryText)
}

@Composable
private fun BatchReviewDisclosure(
    text: String,
    expanded: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    subtitle: String? = null,
) {
    val palette = LocalCutPalette.current
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics { stateDescription = if (expanded) "펼쳐짐" else "접힘" }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text,
                style = MaterialTheme.typography.titleSmall,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
            subtitle?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryText,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
            contentDescription = null,
            tint = palette.secondaryText,
        )
    }
}

@Composable
private fun BatchReviewBack(onDismiss: () -> Unit, modifier: Modifier) {
    TextButton(onClick = onDismiss, modifier = modifier.heightIn(min = 48.dp).testTag("batch-review-back")) {
        Text("설정으로 돌아가기")
    }
}

@Composable
private fun BatchReviewSubmit(saveCount: Int, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp).testTag("batch-review-submit"),
        shape = CutShape,
    ) {
        Text(if (saveCount == 0) "모두 제외하고 마치기" else "영상 ${saveCount}개 저장")
    }
}

@Composable
private fun BatchReviewFile(
    file: BatchReviewedFile,
    choice: BatchExportChoice,
    method: BatchReviewMethod,
    expanded: Boolean,
    onToggle: () -> Unit,
    onChoice: (BatchExportChoice) -> Unit,
) {
    val subtitle = when (choice) {
        BatchExportChoice.EXACT -> "설정한 구간 그대로"
        BatchExportChoice.RECOMMENDED -> "빠르게 저장 · 앞이나 뒤가 더 잘려요"
        BatchExportChoice.SKIP -> when {
            file.unavailableReason != null -> file.unavailableReason
            !file.canSaveExact && (!file.canRecommend || method == BatchReviewMethod.EXACT) ->
                file.exactUnavailableReason ?: "이 영상은 저장할 수 없어요."
            method == BatchReviewMethod.FAST -> "빠른 저장을 사용할 수 없어요."
            else -> "이 영상 저장 안 함"
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BatchReviewDisclosure(
            text = file.displayName,
            subtitle = subtitle,
            expanded = expanded,
            modifier = Modifier.testTag("batch-review-${file.uri}-details"),
            onClick = onToggle,
        )
        if (expanded) {
            Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val suggestion = file.suggestion?.takeIf { file.canRecommend }
                if (suggestion != null) {
                    suggestion.requested.clips.zip(suggestion.adjusted.clips).forEachIndexed { index, (before, after) ->
                        if (suggestion.requested.clips.size > 1) BatchReviewNote("구간 ${index + 1}")
                        BatchReviewNote("설정한 구간 ${reviewRange(before)}")
                        val adjustedLabel = if (choice == BatchExportChoice.RECOMMENDED) "저장할 구간" else "빠른 저장 구간"
                        BatchReviewNote("$adjustedLabel ${reviewRange(after)}")
                        val condition = if (choice == BatchExportChoice.RECOMMENDED) "" else "빠르게 저장하면 "
                        if (after.startUs > before.startUs) {
                            BatchReviewNote("${condition}앞에서 ${preciseSeconds(after.startUs - before.startUs)}초 더 잘려요.")
                        }
                        if (after.endUs < before.endUs) {
                            BatchReviewNote("${condition}뒤에서 ${preciseSeconds(before.endUs - after.endUs)}초 더 잘려요.")
                        }
                    }
                    Box(Modifier.fillMaxWidth().testTag("batch-review-${file.uri}-preview")) {
                        FastCutPreview(
                            suggestion,
                            comparisonLabel = "두 구간 미리보기",
                            requestedLabel = "설정한 구간",
                            adjustedLabel = "빠른 저장 구간",
                        )
                    }
                } else {
                    file.requested?.let { requested ->
                        BatchReviewNote("설정한 구간 " + requested.clips.joinToString(" + ") { reviewRange(it) })
                    }
                }
                file.exactUnavailableReason?.takeIf { it != subtitle }?.let { BatchReviewNote(it, caution = true) }
                if (file.reencodeRequired) {
                    BatchReviewNote("설정한 구간을 저장하려면 영상 변환이 필요해 시간이 더 걸릴 수 있어요.")
                } else if (file.canSaveExact && !file.fastAvailable) {
                    BatchReviewNote("설정한 구간 그대로 저장하면 영상에 따라 시간이 더 걸릴 수 있어요.")
                }
                if (method == BatchReviewMethod.FILES) {
                    CutChoiceDropdown(
                        "저장 방식",
                        choice,
                        listOf(
                            CutChoice(BatchExportChoice.EXACT, "설정한 구간 그대로", file.canSaveExact),
                            CutChoice(BatchExportChoice.RECOMMENDED, "빠르게 저장", file.canRecommend),
                            CutChoice(BatchExportChoice.SKIP, "이 영상 저장 안 함"),
                        ),
                        modifier = Modifier.testTag("batch-review-${file.uri}-choice"),
                        onSelected = onChoice,
                    )
                }
            }
        }
    }
}

private fun reviewRange(clip: VideoClip): String {
    val start = preciseTime(clip.startUs).removePrefix("00:").removeSuffix(".000")
    val end = preciseTime(clip.endUs).removePrefix("00:").removeSuffix(".000")
    return "$start–$end"
}
