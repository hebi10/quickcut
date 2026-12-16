package com.hebi.quickcut.monetization

import android.app.Activity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform

// Only Google's dedicated, anchored adaptive demo unit. No publisher ID fallback.
private const val SAMPLE_BANNER = "ca-app-pub-3940256099942544/9214589741"

internal class Privacy(private val activity: Activity) {
    private val info = UserMessagingPlatform.getConsentInformation(activity)
    var allowed by mutableStateOf(false)
        private set
    var required by mutableStateOf(false)
        private set
    var presenting by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var started = false
    private var disposed = false
    private var homeActive = false
    private var loading = false
    private var updated = false
    private val alive get() = !disposed && !activity.isDestroyed && !activity.isFinishing

    private fun complete(success: Boolean) {
        if (!alive) return
        presenting = false
        failed = !success
        allowed = success && info.canRequestAds()
        required = info.privacyOptionsRequirementStatus ==
            ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
    }

    // Refresh on launch even when the first visible tab is Settings. Do not present
    // a delayed automatic form over the editor, system picker or payment dialog.
    fun request() {
        if (!alive || started || presenting) return
        started = true
        allowed = false
        info.requestConsentInfoUpdate(activity, ConsentRequestParameters.Builder().build(), {
            if (alive) {
                updated = true
                complete(true)
                offerForm()
            }
        }, { complete(false) })
    }

    fun homeVisibility(active: Boolean) {
        homeActive = active
        if (active) offerForm()
    }

    private fun offerForm() {
        if (!alive || !homeActive || !updated || loading || presenting || failed ||
            info.consentStatus != ConsentInformation.ConsentStatus.REQUIRED) return
        allowed = false
        loading = true
        UserMessagingPlatform.loadConsentForm(activity, { form ->
            loading = false
            if (alive && homeActive && !presenting &&
                info.consentStatus == ConsentInformation.ConsentStatus.REQUIRED) {
                presenting = true
                form.show(activity) { complete(it == null) }
            }
        }, {
            loading = false
            complete(false)
        })
    }

    fun change() {
        if (!alive || presenting || loading) return
        if (failed) {
            started = false
            updated = false
            failed = false
            request()
            return
        }
        if (!required) return
        allowed = false
        presenting = true
        UserMessagingPlatform.showPrivacyOptionsForm(activity) { complete(it == null) }
    }

    fun close() {
        disposed = true
        allowed = false
    }
}

@Composable
internal fun HomeBanner(access: Access, home: Boolean, consent: Boolean) {
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = home && lifecycle == Lifecycle.State.RESUMED
    if (!access.canInitializeAds(visible, consent)) return
    var initialized by remember(context) { mutableStateOf(false) }
    LaunchedEffect(context) {
        MobileAds.initialize(context.applicationContext) { initialized = true }
    }
    if (!access.allowBanner(visible, consent, initialized)) return

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxWidth.value.toInt()
        if (width < 320) return@BoxWithConstraints
        key(context, width) {
            val size = remember { AdSize.getLargeAnchoredAdaptiveBannerAdSize(context, width) }
            val banner = remember { AdView(context) }
            var ready by remember { mutableStateOf(false) }
            DisposableEffect(banner) {
                banner.adUnitId = SAMPLE_BANNER
                banner.setAdSize(size)
                banner.adListener = object : AdListener() {
                    override fun onAdLoaded() { ready = true }
                    override fun onAdFailedToLoad(error: LoadAdError) { ready = false }
                }
                banner.loadAd(AdRequest.Builder().build())
                onDispose {
                    banner.adListener = object : AdListener() {}
                    banner.pause()
                    banner.destroy()
                }
            }
            if (ready) {
                Column {
                    Text("테스트 광고", style = MaterialTheme.typography.labelSmall)
                    AndroidView(factory = { banner }, modifier = Modifier.fillMaxWidth().height(size.height.dp))
                }
            }
        }
    }
}
