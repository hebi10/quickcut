package com.hebi.quickcut.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hebi.quickcut.settings.QuickCutSettings
import com.hebi.quickcut.update.PlayUpdateResult
import com.hebi.quickcut.update.openQuickCutPlayListing
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private fun Context.openPlayListing(): Boolean = openQuickCutPlayListing { url, targetPackage ->
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(targetPackage))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

@Composable
private fun PlayOpenError(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { QuickCutDialogHeading("업데이트 확인 페이지를 열 수 없어요") },
        text = { Text("기기의 Google Play 또는 웹 브라우저를 확인해 주세요.") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("확인") } },
    )
}

@Composable
internal fun PlayUpdateSettingsButton(check: (suspend () -> PlayUpdateResult)?) {
    val context = LocalContext.current
    val settings = remember(context) { QuickCutSettings(context) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var enabled by remember(settings) { mutableStateOf(settings.automaticUpdatesEnabled()) }
    var showOpenError by rememberSaveable { mutableStateOf(false) }
    val version = remember(context) {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "현재 버전 ${info.versionName} (${info.longVersionCode})"
    }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<PlayUpdateResult?>(null) }

    Text(version, style = MaterialTheme.typography.bodyMedium)
    Row(
        Modifier.fillMaxWidth().heightIn(min = CutSizes.touchTarget)
            .toggleable(value = enabled, role = Role.Switch) {
                settings.setAutomaticUpdatesEnabled(it)
                enabled = it
            }
            .padding(start = CutSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CutSpacing.xs),
    ) {
        Text("새 버전 자동 확인", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = enabled, onCheckedChange = null)
    }
    TextButton(
        enabled = check != null && !checking,
        onClick = {
            if (check != null && !checking && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                checking = true
                result = null
                scope.launch {
                    try {
                        result = check()
                    } finally {
                        checking = false
                    }
                }
            }
        },
        modifier = Modifier.heightIn(min = CutSizes.touchTarget).testTag("quickcut-play-update-check"),
    ) { Text(if (checking) "업데이트 확인 중…" else "Google Play에서 업데이트 확인") }
    result?.let { status ->
        Text(
            when (status) {
                PlayUpdateResult.CURRENT -> "최신 버전입니다."
                PlayUpdateResult.AVAILABLE -> "새 버전이 있습니다."
                PlayUpdateResult.UNAVAILABLE -> "업데이트를 확인할 수 없어요."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(onClick = {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                result = null
                showOpenError = !context.openPlayListing()
            }
        }) { Text("Google Play 열기") }
    }
    if (showOpenError) PlayOpenError { showOpenError = false }
}

/** Lives with the launcher Activity, including rotations and navigation away from Home. */
internal class UpdateNoticeSession : ViewModel() {
    var checked = false
}

/** Composed only on the unobstructed Home tab. Leaving it cancels the pending lookup. */
@Composable
internal fun HomeUpdateNotice(check: suspend () -> PlayUpdateResult) {
    val context = LocalContext.current
    val session = viewModel<UpdateNoticeSession>()
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    val latestCheck by rememberUpdatedState(check)
    var visible by rememberSaveable { mutableStateOf(false) }
    var showOpenError by rememberSaveable { mutableStateOf(false) }
    if (!state.isAtLeast(Lifecycle.State.RESUMED)) return

    LaunchedEffect(Unit) {
        if (visible || showOpenError || session.checked ||
            !QuickCutSettings(context).automaticUpdatesEnabled()) return@LaunchedEffect
        snapshotFlow { window.isWindowFocused }.collectLatest { focused ->
            if (!focused || session.checked) return@collectLatest
            val found = latestCheck()
            if (window.isWindowFocused && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                if (found == PlayUpdateResult.AVAILABLE) visible = true
                else session.checked = true
            }
        }
    }
    if (showOpenError) PlayOpenError { showOpenError = false }
    if (!visible) return
    // A tab click can invalidate Home before its pending lookup is cancelled.
    // Count an available update only when the dialog actually enters composition.
    SideEffect { session.checked = true }
    AlertDialog(
        onDismissRequest = { visible = false },
        title = { Text("새 버전이 있습니다", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Text(
                "Google Play에서 QuickCut을 최신 버전으로 업데이트할 수 있어요.",
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        visible = false
                        showOpenError = !context.openPlayListing()
                    }
                },
                modifier = Modifier.heightIn(min = CutSizes.touchTarget),
                shape = CutShape,
            ) { Text("업데이트") }
        },
        dismissButton = {
            TextButton(
                onClick = { visible = false },
                modifier = Modifier.heightIn(min = CutSizes.touchTarget),
            ) { Text("나중에") }
        },
        containerColor = LocalCutPalette.current.panel,
        shape = CutDialogShape,
    )
}
