package com.hebi.quickcut.update

internal enum class UpdatePhase { UNAVAILABLE, FLEXIBLE, STORE_ONLY, DOWNLOADING, DOWNLOADED }

internal enum class UpdatePrompt { DOWNLOAD, STORE, INSTALL }

internal fun updatePrompt(
    phase: UpdatePhase,
    canInterrupt: Boolean,
    deferredOffer: Boolean,
    deferredInstall: Boolean,
): UpdatePrompt? {
    if (!canInterrupt) return null
    return when (phase) {
        UpdatePhase.UNAVAILABLE, UpdatePhase.DOWNLOADING -> null
        UpdatePhase.FLEXIBLE -> UpdatePrompt.DOWNLOAD.takeUnless { deferredOffer }
        UpdatePhase.STORE_ONLY -> UpdatePrompt.STORE.takeUnless { deferredOffer }
        UpdatePhase.DOWNLOADED -> UpdatePrompt.INSTALL.takeUnless { deferredInstall }
    }
}
