package com.hebi.quickcut.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickCutPlayStoreTest {
    @Test
    fun opensTheOfficialPlayAppWithoutTryingTheBrowserOnSuccess() {
        val attempts = mutableListOf<Pair<String, String?>>()

        val opened = openQuickCutPlayListing { url, targetPackage ->
            attempts += url to targetPackage
            true
        }

        assertTrue(opened)
        assertEquals(listOf("market://details?id=com.hebi.quickcut" to "com.android.vending"), attempts)
    }

    @Test
    fun fallsBackToTheSameOfficialPlayListingOverHttps() {
        val attempts = mutableListOf<Pair<String, String?>>()

        val opened = openQuickCutPlayListing { url, targetPackage ->
            attempts += url to targetPackage
            targetPackage == null
        }

        assertTrue(opened)
        assertEquals(
            listOf(
                "market://details?id=com.hebi.quickcut" to "com.android.vending",
                "https://play.google.com/store/apps/details?id=com.hebi.quickcut" to null,
            ),
            attempts,
        )
    }

    @Test
    fun surfacesFailureWhenNeitherHandlerCanOpenTheListing() {
        var attempts = 0

        val opened = openQuickCutPlayListing { _, _ ->
            attempts++
            false
        }

        assertFalse(opened)
        assertEquals(2, attempts)
    }
}
