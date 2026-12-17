package com.hebi.quickcut.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.media.SaveDateMode
import com.hebi.quickcut.settings.QuickTrimSettings
import java.io.File
import org.junit.Rule
import org.junit.Test

class HomeAdsLabTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun save(name: String) {
        val root = checkNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir"))
        val bitmap = ui.onRoot().captureToImage().asAndroidBitmap()
        File(root, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun firstLaunchOffAndSettingsOptInNeverLoadsAnAdOnOtherTabs() {
        ui.setContent {
            QuickCutTheme {
                StudioStartScreen(onQuick = {}, onSelect = {}, onBatch = {}, canRestore = false, onRestore = {},
                    quickSettings = QuickTrimSettings(4000L, 1500L, false), dateMode = SaveDateMode.ORIGINAL,
                    onPreferences = {}, onLicenses = {})
            }
        }
        ui.onNodeWithTag("quickcut-home-start").assertIsDisplayed()
        ui.onNodeWithTag("demo-ad-slot").assertDoesNotExist()
        save("home-default")
        ui.onNodeWithText("설정").performClick()
        ui.onNodeWithTag("demo-ad-toggle").performScrollTo().assertIsDisplayed()
        save("settings-consent")
        // Opt in on settings only. The home page remains closed, so UMP and GMA stay idle.
        ui.onNodeWithTag("demo-ad-toggle").performClick()
        ui.onNodeWithText("테스트 광고 끄기").performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("demo-ad-slot").assertDoesNotExist()
        ui.onNodeWithText("도구").performClick()
        ui.onNodeWithTag("demo-ad-slot").assertDoesNotExist()
        ui.onNodeWithText("설정").performClick()
        ui.onNodeWithTag("demo-ad-toggle").performScrollTo().performClick()
        ui.onNodeWithText("홈").performClick()
        ui.onNodeWithTag("demo-ad-slot").assertDoesNotExist()
    }
}
