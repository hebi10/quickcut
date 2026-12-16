package com.hebi.quickcut.update

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.hebi.quickcut.settings.QuickCutSettings
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val RECORD_URL =
    "https://raw.githubusercontent.com/hebi10/quickcut/main/updates/production.txt"
private val checkLock = Mutex()

private fun fetchPublishedVersion(): String? {
    val request = URL(RECORD_URL).openConnection() as HttpsURLConnection
    return try {
        request.instanceFollowRedirects = false
        request.connectTimeout = 4_000
        request.readTimeout = 4_000
        request.useCaches = false
        request.setRequestProperty("User-Agent", "QuickCut")
        request.setRequestProperty("Accept", "text/plain")
        if (request.responseCode != 200) null else request.inputStream.use(::readVersionRecord)
    } finally {
        request.disconnect()
    }
}

@Suppress("DEPRECATION")
internal suspend fun availableProductionUpdate(context: Context, settings: QuickCutSettings): String? =
    withContext(Dispatchers.IO) {
        checkLock.withLock {
            if (!settings.automaticUpdatesEnabled() ||
                context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            ) return@withLock null
            val packages = context.packageManager
            val id = context.packageName
            val result = try {
                val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    packages.getInstallSourceInfo(id).installingPackageName
                } else {
                    packages.getInstallerPackageName(id)
                }
                checkProductionUpdate(
                    installed = packages.getPackageInfo(id, 0).longVersionCode,
                    fromPlay = installer == "com.android.vending",
                    enabled = settings.automaticUpdatesEnabled(),
                    now = System.currentTimeMillis(),
                    nextCheckAt = settings.nextUpdateCheckAt(),
                    fetch = ::fetchPublishedVersion,
                )
            } catch (_: PackageManager.NameNotFoundException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: SecurityException) {
                null
            } ?: return@withLock null
            // A lookup finishing after leaving Home must not consume the next notice.
            ensureActive()
            if (!settings.automaticUpdatesEnabled()) return@withLock null
            settings.scheduleNextUpdateCheck(result.nextCheckAt)
            result.version
        }
    }
