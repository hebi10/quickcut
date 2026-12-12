package com.hebi.quickcut.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.hebi.quickcut.update.LocalQuickCutPlayUpdates
import com.hebi.quickcut.update.UpdatePrompt
import com.hebi.quickcut.update.updatePrompt

@Composable
internal fun QuickCutUpdateNotice(canInterrupt: Boolean, modifier: Modifier = Modifier) {
    val updates = LocalQuickCutPlayUpdates.current ?: return
    var deferredOffer by rememberSaveable { mutableStateOf(false) }
    var deferredInstall by rememberSaveable { mutableStateOf(false) }
    var dismissedError by rememberSaveable { mutableStateOf(false) }
    val safeNow by rememberUpdatedState(canInterrupt)
    val showFailure = updates.actionFailed && !dismissedError
    val prompt = updatePrompt(updates.phase, canInterrupt, deferredOffer && !showFailure, deferredInstall) ?: return

    fun defer() {
        if (prompt == UpdatePrompt.INSTALL) deferredInstall = true else deferredOffer = true
        if (updates.actionFailed) dismissedError = true
    }

    val dismiss = {
        updates.cancelPendingInteraction()
        defer()
    }

    val confirm = {
        dismissedError = false
        updates.perform(prompt, canAct = {
            safeNow && if (prompt == UpdatePrompt.INSTALL) !deferredInstall
            else !deferredOffer || showFailure
        }, onStarted = ::defer)
    }
    if (prompt == UpdatePrompt.INSTALL) {
        Surface(
            modifier = modifier.widthIn(max = 390.dp),
            shape = CutDialogShape,
            color = LocalCutPalette.current.panel,
            border = BorderStroke(1.dp, LocalCutPalette.current.border),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("업데이트 준비 완료", style = MaterialTheme.typography.titleSmall)
                if (showFailure) Text("설치하지 못했어요. 다시 시도해 주세요.", color = LocalCutPalette.current.error)
                TextButton(onClick = confirm, enabled = !updates.busy, shape = CutShape,
                    modifier = Modifier.heightIn(min = 48.dp)) { Text("재시작 후 설치") }
                TextButton(onClick = dismiss, enabled = !updates.busy, shape = CutShape,
                    modifier = Modifier.heightIn(min = 48.dp)) { Text("나중에") }
            }
        }
    } else {
        QuickCutUpdateDialog(prompt == UpdatePrompt.STORE, updates.busy, showFailure, confirm, dismiss)
    }
}

@Composable
internal fun QuickCutUpdateDialog(
    storeOnly: Boolean,
    busy: Boolean,
    actionFailed: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalCutPalette.current
    val stacked = LocalDensity.current.fontScale > 1.25f || storeOnly
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth(),
            color = palette.surface,
            shape = CutDialogShape,
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("업데이트가 있어요", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                Text("Google Play에서 새 버전을 받을 수 있어요.", color = palette.secondaryText,
                    style = MaterialTheme.typography.bodyMedium)
                if (actionFailed) {
                    Text("업데이트를 시작하지 못했어요. 다시 시도해 주세요.", color = palette.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                val label = if (storeOnly) "Google Play에서 열기" else "업데이트"
                if (stacked) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        UpdateAction("나중에", Modifier.fillMaxWidth(), true, onDismiss)
                        UpdateAction(label, Modifier.fillMaxWidth(), !busy, onConfirm, primary = true)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        UpdateAction("나중에", Modifier.weight(1f), true, onDismiss)
                        UpdateAction(label, Modifier.weight(1f), !busy, onConfirm, primary = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateAction(text: String, modifier: Modifier, enabled: Boolean, onClick: () -> Unit, primary: Boolean = false) {
    val target = modifier.heightIn(min = 48.dp)
    if (primary) {
        Button(onClick, target, enabled = enabled, shape = CutShape) { Text(text) }
    } else {
        OutlinedButton(onClick, target, enabled = enabled, shape = CutShape,
            border = BorderStroke(1.dp, LocalCutPalette.current.border)) { Text(text) }
    }
}
