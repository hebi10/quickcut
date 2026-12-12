package com.hebi.quickcut.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.ActivityResult.RESULT_IN_APP_UPDATE_FAILED
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability

internal val LocalQuickCutPlayUpdates = staticCompositionLocalOf<QuickCutPlayUpdates?> { null }

internal class QuickCutPlayUpdates(
    private val activity: ComponentActivity,
    private val manager: AppUpdateManager = AppUpdateManagerFactory.create(activity),
) : DefaultLifecycleObserver {
    var phase by mutableStateOf(UpdatePhase.UNAVAILABLE)
        private set
    var busy by mutableStateOf(false)
        private set
    var actionFailed by mutableStateOf(false)
        private set

    private var revision = 0
    private var actionGeneration = 0
    private val restored = activity.savedStateRegistry.consumeRestoredStateForKey(SAVED_UPDATE)
    private var downloadRequested = restored?.getBoolean("requested") == true
    private var sawDownload = restored?.getBoolean("downloading") == true
    private val updateResult = activity.activityResultRegistry.register(
        "quickcut-play-update", activity,
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        downloadRequested = result.resultCode == Activity.RESULT_OK
        if (!downloadRequested) sawDownload = false
        actionFailed = result.resultCode == RESULT_IN_APP_UPDATE_FAILED
        refresh()
    }

    private val listener = InstallStateUpdatedListener { state ->
        revision++
        val status = state.installStatus()
        when (status) {
            InstallStatus.FAILED, InstallStatus.CANCELED -> {
                finishDownload(failed = status == InstallStatus.FAILED)
                refresh()
            }
            InstallStatus.INSTALLED -> {
                finishDownload(failed = false)
                phase = UpdatePhase.UNAVAILABLE
            }
            else -> installationPhase(status)?.let { transition(it, status) }
        }
    }

    init {
        activity.savedStateRegistry.registerSavedStateProvider(SAVED_UPDATE) {
            Bundle().apply {
                putBoolean("requested", downloadRequested)
                putBoolean("downloading", sawDownload)
            }
        }
    }

    override fun onCreate(owner: LifecycleOwner) {
        manager.registerListener(listener)
    }

    override fun onResume(owner: LifecycleOwner) {
        if (!busy) refresh()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        manager.unregisterListener(listener)
        revision++
        actionGeneration++
    }

    private fun refresh() {
        val request = ++revision
        manager.appUpdateInfo
            .addOnSuccessListener { if (revision == request) transition(it.phase(), it.installStatus()) }
            .addOnFailureListener {
                if (revision == request && phase != UpdatePhase.DOWNLOADED) phase = UpdatePhase.UNAVAILABLE
            }
    }

    fun perform(prompt: UpdatePrompt, canAct: () -> Boolean, onStarted: () -> Unit) {
        if (busy || !canAct()) return
        busy = true
        actionFailed = false
        revision++
        val request = ++actionGeneration
        manager.appUpdateInfo
            .addOnSuccessListener { info ->
                if (request != actionGeneration) return@addOnSuccessListener
                busy = false
                transition(info.phase(), info.installStatus())
                if (!canAct() || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    return@addOnSuccessListener
                }
                when {
                    prompt == UpdatePrompt.INSTALL && phase == UpdatePhase.DOWNLOADED -> install()
                    prompt == UpdatePrompt.STORE && phase == UpdatePhase.STORE_ONLY -> {
                        if (openPlayPage()) onStarted() else actionFailed = true
                    }
                    prompt == UpdatePrompt.DOWNLOAD && phase == UpdatePhase.FLEXIBLE -> {
                        try {
                            val started = manager.startUpdateFlowForResult(
                                info, updateResult, AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build(),
                            )
                            if (started) onStarted() else actionFailed = true
                        } catch (_: android.content.IntentSender.SendIntentException) {
                            actionFailed = true
                        }
                    }
                }
            }
            .addOnFailureListener {
                if (request != actionGeneration) return@addOnFailureListener
                busy = false
                actionFailed = true
            }
    }

    fun cancelPendingInteraction() {
        actionGeneration++
        busy = false
    }

    private fun install() {
        busy = true
        val request = actionGeneration
        manager.completeUpdate().addOnCompleteListener { result ->
            if (request != actionGeneration) return@addOnCompleteListener
            busy = false
            actionFailed = !result.isSuccessful
        }
    }

    private fun transition(next: UpdatePhase, status: Int) {
        if (next == UpdatePhase.DOWNLOADING) sawDownload = true
        when {
            status == InstallStatus.FAILED -> finishDownload(failed = true)
            status == InstallStatus.CANCELED || status == InstallStatus.INSTALLED -> finishDownload(failed = false)
            next == UpdatePhase.DOWNLOADED -> finishDownload(failed = false)
            sawDownload && (next == UpdatePhase.FLEXIBLE || next == UpdatePhase.STORE_ONLY) ->
                finishDownload(failed = true)
        }
        phase = next
    }

    private fun finishDownload(failed: Boolean) {
        if (downloadRequested) actionFailed = failed
        downloadRequested = false
        sawDownload = false
    }

    private fun openPlayPage(): Boolean {
        val id = activity.packageName
        return try {
            activity.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$id")).setPackage("com.android.vending"),
            )
            true
        } catch (_: ActivityNotFoundException) {
            try {
                activity.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$id")),
                )
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
    }

    private fun AppUpdateInfo.phase(): UpdatePhase = installationPhase(installStatus()) ?: when {
        updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE -> UpdatePhase.UNAVAILABLE
        isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> UpdatePhase.FLEXIBLE
        else -> UpdatePhase.STORE_ONLY
    }

    private fun installationPhase(status: Int): UpdatePhase? = when (status) {
        InstallStatus.DOWNLOADED -> UpdatePhase.DOWNLOADED
        InstallStatus.PENDING, InstallStatus.DOWNLOADING, InstallStatus.INSTALLING -> UpdatePhase.DOWNLOADING
        else -> null
    }

    private companion object {
        const val SAVED_UPDATE = "quickcut-play-update"
    }
}
