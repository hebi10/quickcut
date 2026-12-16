package com.hebi.quickcut.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics

@Composable
internal fun ClipToolHeader(
    tool: String,
    title: String,
    detail: String,
    onCancel: () -> Unit,
    onHelp: (String) -> Unit,
) {
    val palette = LocalCutPalette.current
    Row(
        Modifier.fillMaxWidth().background(palette.surface)
            .heightIn(min = CutSizes.appBar).padding(horizontal = CutSpacing.sm, vertical = CutSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onCancel, modifier = Modifier.size(CutSizes.touchTarget)) {
            Icon(CutIcons.Back, contentDescription = "편집 화면으로", tint = palette.primaryText)
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = palette.primaryText, style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() })
            Text(detail, color = palette.secondaryText, style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onClick = { onHelp(tool) },
            modifier = Modifier.size(CutSizes.touchTarget).testTag("$tool-help")) {
            Icon(CutIcons.Info, contentDescription = "$title 사용법", tint = palette.primaryText)
        }
    }
}

@Composable
internal fun ClipToolActions(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().background(LocalCutPalette.current.surface)
            .padding(CutSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CutSpacing.md),
        content = content,
    )
}
