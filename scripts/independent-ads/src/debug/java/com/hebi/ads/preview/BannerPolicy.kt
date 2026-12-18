package com.hebi.ads.preview

/** idleHome excludes playback, editing, exporting, recovery and any modal or external flow. */
data class BannerContext(
    val enabledByTester: Boolean = false,
    val adultConfirmed: Boolean = false,
    val idleHome: Boolean = false,
    val verifiedAdFree: Boolean = false,
)

internal enum class Consent { NEW, FORM_PENDING, BUSY, ALLOWED, BLOCKED }
internal enum class Step { HIDE, UPDATE, FORM, INITIALIZE, LOAD }

internal fun BannerContext.next(
    debugHost: Boolean,
    foreground: Boolean,
    consent: Consent,
    canRequest: Boolean,
    initialized: Boolean,
    widthDp: Int,
): Step {
    if (!debugHost || !enabledByTester || !adultConfirmed || !idleHome || verifiedAdFree ||
        !foreground || widthDp < 320
    ) return Step.HIDE
    return when (consent) {
        Consent.NEW -> Step.UPDATE
        Consent.FORM_PENDING -> Step.FORM
        Consent.BUSY, Consent.BLOCKED -> Step.HIDE
        Consent.ALLOWED -> when {
            !canRequest -> Step.HIDE
            !initialized -> Step.INITIALIZE
            else -> Step.LOAD
        }
    }
}
