package com.hebi.quickcut.update

private const val QUICKCUT_PLAY_PACKAGE = "com.hebi.quickcut"

internal fun openQuickCutPlayListing(tryOpen: (url: String, targetPackage: String?) -> Boolean): Boolean =
    tryOpen("market://details?id=$QUICKCUT_PLAY_PACKAGE", "com.android.vending") ||
        tryOpen("https://play.google.com/store/apps/details?id=$QUICKCUT_PLAY_PACKAGE", null)
