package com.hebi.quickcut.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class PlayUpdateResult { AVAILABLE, CURRENT, UNAVAILABLE }

internal fun playUpdateResult(
    online: Boolean,
    fromPlay: Boolean,
    installed: Long,
    availability: Int,
    offered: Int,
    flexible: Boolean,
    immediate: Boolean,
): PlayUpdateResult = when {
    !online || !fromPlay || installed <= 0 -> PlayUpdateResult.UNAVAILABLE
    availability == UpdateAvailability.UPDATE_NOT_AVAILABLE -> PlayUpdateResult.CURRENT
    availability == UpdateAvailability.UPDATE_AVAILABLE && offered > installed &&
        (flexible || immediate) -> PlayUpdateResult.AVAILABLE
    else -> PlayUpdateResult.UNAVAILABLE
}

private fun Context.isOnline(): Boolean {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return false
    val network = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
    return network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

private suspend fun Context.requestUpdateInfo(): AppUpdateInfo? =
    suspendCancellableCoroutine { continuation ->
        AppUpdateManagerFactory.create(this).appUpdateInfo.addOnCompleteListener { task ->
            continuation.resume(if (task.isSuccessful) task.result else null)
        }
    }

@Suppress("DEPRECATION")
internal suspend fun checkPlayUpdate(context: Context): PlayUpdateResult = withContext(Dispatchers.IO) {
    val unavailable = PlayUpdateResult.UNAVAILABLE
    try {
        val packages = context.packageManager
        val id = context.packageName
        val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            packages.getInstallSourceInfo(id).installingPackageName
        } else {
            packages.getInstallerPackageName(id)
        }
        val fromPlay = installer == "com.android.vending"
        if (!fromPlay || !context.isOnline()) return@withContext unavailable
        val info = withTimeoutOrNull(5_000L) { context.requestUpdateInfo() }
            ?: return@withContext unavailable
        if (info.packageName() != id) return@withContext unavailable
        val availability = info.updateAvailability()
        val available = availability == UpdateAvailability.UPDATE_AVAILABLE
        playUpdateResult(
            online = context.isOnline(),
            fromPlay = fromPlay,
            installed = packages.getPackageInfo(id, 0).longVersionCode,
            availability = availability,
            offered = if (available) info.availableVersionCode() else 0,
            flexible = available && info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE),
            immediate = available && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE),
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A missing store, package lookup or binder failure must never block editing.
        unavailable
    }
}
