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
import com.hebi.quickcut.update.ProductionUpdate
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
internal fun PlayUpdateSettingsButton(check: (suspend () -> ProductionUpdate)?) {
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
    var result by remember { mutableStateOf<ProductionUpdate?>(null) }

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
        modifier = Modifier.heightIn(min = CutSizes.touchTarget).testTag("quickcut-production-update-check"),
    ) { Text(if (checking) "정식 버전 확인 중…" else "정식 버전 확인") }
    result?.let { status ->
        Text(
            when (status) {
                ProductionUpdate.Current -> "더 높은 정식 버전이 없습니다."
                is ProductionUpdate.Available -> "새 정식 버전은 ${status.version}입니다."
                ProductionUpdate.Unavailable -> "정식 버전을 확인할 수 없어요."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    TextButton(
        onClick = {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                showOpenError = !context.openPlayListing()
            }
        },
        modifier = Modifier.heightIn(min = CutSizes.touchTarget).testTag("quickcut-play-update-check"),
    ) { Text("Google Play에서 업데이트 확인") }
    if (showOpenError) PlayOpenError { showOpenError = false }
}

/** Lives with the launcher Activity, including rotations and navigation away from Home. */
internal class UpdateNoticeSession : ViewModel() {
    var checked = false
}

/** Composed only on the unobstructed Home tab. Leaving it cancels the pending lookup. */
@Composable
internal fun HomeUpdateNotice(check: suspend () -> ProductionUpdate) {
    val context = LocalContext.current
    val session = viewModel<UpdateNoticeSession>()
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    val latestCheck by rememberUpdatedState(check)
    var version by rememberSaveable { mutableStateOf<String?>(null) }
    var showOpenError by rememberSaveable { mutableStateOf(false) }
    if (!state.isAtLeast(Lifecycle.State.RESUMED)) return

    LaunchedEffect(Unit) {
        if (version != null || showOpenError || session.checked ||
            !QuickCutSettings(context).automaticUpdatesEnabled()) return@LaunchedEffect
        snapshotFlow { window.isWindowFocused }.collectLatest { focused ->
            if (!focused || session.checked) return@collectLatest
            val found = latestCheck()
            if (window.isWindowFocused && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                if (found is ProductionUpdate.Available) version = found.version
                else session.checked = true
            }
        }
    }
    if (showOpenError) PlayOpenError { showOpenError = false }
    val label = version ?: return
    // A tab click can invalidate Home before its pending lookup is cancelled.
    // Count an available update only when the dialog actually enters composition.
    SideEffect { session.checked = true }
    AlertDialog(
        onDismissRequest = { version = null },
        title = { Text("새 버전이 있습니다", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Text(
                "QuickCut $label 정식 버전이 출시됐어요.\n이 기기에서 업데이트할 수 있는지 Google Play에서 확인해 주세요.",
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        version = null
                        showOpenError = !context.openPlayListing()
                    }
                },
                modifier = Modifier.heightIn(min = CutSizes.touchTarget),
                shape = CutShape,
            ) { Text("Google Play에서 확인") }
        },
        dismissButton = {
            TextButton(
                onClick = { version = null },
                modifier = Modifier.heightIn(min = CutSizes.touchTarget),
            ) { Text("나중에") }
        },
        containerColor = LocalCutPalette.current.panel,
        shape = CutDialogShape,
    )
}
