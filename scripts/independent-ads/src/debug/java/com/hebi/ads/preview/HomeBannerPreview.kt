package com.hebi.ads.preview

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform

/** One instance per activity. The host owns a dedicated, full-width bottom slot. */
@MainThread
class HomeBannerPreview(
    private val activity: ComponentActivity,
    private val slot: FrameLayout,
    private val privacyOptionsRequired: (Boolean) -> Unit,
) : DefaultLifecycleObserver, AutoCloseable {
    private val debugHost = (activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
        activity.packageManager.getApplicationInfo(activity.packageName, PackageManager.GET_META_DATA)
            .metaData?.getString("com.google.android.gms.ads.APPLICATION_ID") ==
            "ca-app-pub-3940256099942544~3347511713"
    private val information by lazy { UserMessagingPlatform.getConsentInformation(activity) }
    private var context = BannerContext()
    private var consent = Consent.NEW
    private var foreground = false
    private var closed = false
    private var waiting = false
    private var banner: AdView? = null
    private var widthDp = 0
    private var loadFailed = false
    private val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> render() }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = render()
        override fun onViewDetachedFromWindow(view: View) = removeBanner()
    }
    private val initialized: (Boolean) -> Unit = { success ->
        waiting = false
        if (!success) loadFailed = true
        render()
    }

    init {
        slot.addOnLayoutChangeListener(layout)
        slot.addOnAttachStateChangeListener(attachment)
        activity.lifecycle.addObserver(this)
    }

    fun update(state: BannerContext) {
        if (closed) return
        context = state
        render()
    }

    /** A settings button can open the privacy form even while the home slot is hidden. */
    fun showPrivacyOptions() {
        if (closed || !debugHost || !foreground || !context.enabledByTester ||
            !context.adultConfirmed || consent == Consent.BUSY || !needsOptions()
        ) return
        consent = Consent.BUSY
        removeBanner()
        UserMessagingPlatform.showPrivacyOptionsForm(activity) { finishConsent(it == null) }
    }

    override fun onResume(owner: LifecycleOwner) {
        foreground = true
        render()
        banner?.resume()
    }

    override fun onPause(owner: LifecycleOwner) {
        foreground = false
        banner?.pause()
    }

    override fun onDestroy(owner: LifecycleOwner) = close()

    override fun close() {
        closed = true
        slot.removeOnLayoutChangeListener(layout)
        slot.removeOnAttachStateChangeListener(attachment)
        activity.lifecycle.removeObserver(this)
        AdsStartup.remove(initialized)
        removeBanner()
    }

    private fun needsOptions() = information.privacyOptionsRequirementStatus ==
        ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED

    private fun finishConsent(success: Boolean) {
        if (closed) return
        consent = if (success && information.canRequestAds()) Consent.ALLOWED else Consent.BLOCKED
        privacyOptionsRequired(needsOptions())
        render()
    }

    private fun render() {
        if (closed) return
        val available = slot.width - slot.paddingLeft - slot.paddingRight
        val width = (available / slot.resources.displayMetrics.density).toInt()
        val step = context.next(
            debugHost, foreground && slot.isAttachedToWindow && slot.isShown &&
                !activity.isFinishing && !activity.isDestroyed,
            consent, consent == Consent.ALLOWED && information.canRequestAds(), AdsStartup.ready, width,
        )
        if (step != Step.LOAD || width != widthDp) removeBanner()
        when (step) {
            Step.HIDE -> Unit
            Step.UPDATE -> {
                consent = Consent.BUSY
                information.requestConsentInfoUpdate(
                    activity, ConsentRequestParameters.Builder().build(),
                    {
                        if (!closed) {
                            consent = Consent.FORM_PENDING
                            render()
                        }
                    },
                    { finishConsent(false) },
                )
            }
            Step.FORM -> {
                consent = Consent.BUSY
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) {
                    finishConsent(it == null)
                }
            }
            Step.INITIALIZE -> if (!waiting && !loadFailed) {
                waiting = true
                AdsStartup.begin(activity.applicationContext, initialized)
            }
            Step.LOAD -> if (banner == null && !loadFailed) load(width)
        }
    }

    private fun load(width: Int) {
        val ad = AdView(activity)
        banner = ad
        widthDp = width
        ad.adUnitId = "ca-app-pub-3940256099942544/9214589741"
        ad.setAdSize(AdSize.getLargeAnchoredAdaptiveBannerAdSize(activity, width))
        ad.adListener = object : AdListener() {
            override fun onAdFailedToLoad(error: LoadAdError) {
                if (ad !== banner) return
                loadFailed = true
                removeBanner()
            }
        }
        slot.addView(ad, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        ad.loadAd(AdRequest.Builder().build())
    }

    private fun removeBanner() {
        val ad = banner ?: return
        banner = null
        slot.removeView(ad)
        ad.destroy()
    }
}

/** Process-wide startup. Keep all state and callbacks on the main thread. */
private object AdsStartup {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<(Boolean) -> Unit>()
    private var started = false
    var ready = false
        private set

    fun remove(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }

    fun begin(app: Context, listener: (Boolean) -> Unit) {
        listeners.add(listener)
        if (started) return
        started = true
        MobileAds.setRequestConfiguration(
            MobileAds.getRequestConfiguration().toBuilder()
                .setMaxAdContentRating(RequestConfiguration.MAX_AD_CONTENT_RATING_G)
                .build(),
        )
        Thread {
            try {
                MobileAds.initialize(app) { main.post { complete(true) } }
            } catch (_: RuntimeException) {
                main.post { complete(false) }
            }
        }.start()
    }

    private fun complete(success: Boolean) {
        ready = success
        started = success
        val pending = listeners.toList()
        listeners.clear()
        pending.forEach { it(success) }
    }
}
