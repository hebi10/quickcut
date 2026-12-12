package com.hebi.quickcut.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.OriginalAction
import com.hebi.quickcut.editor.OriginalActionStatus
import com.hebi.quickcut.editor.VideoClip
import com.hebi.quickcut.media.ExportQualitySettings
import com.hebi.quickcut.media.ExportResolution
import com.hebi.quickcut.media.ExportQualityLevel
import com.hebi.quickcut.media.MediaReader
import com.hebi.quickcut.media.SaveDateMode
import com.hebi.quickcut.settings.QuickCutThemeMode
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class Stage15ExportQualityScreensInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var source: File

    @Before fun prepareVideo() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        source = File(context.cacheDir, "stage15_quality_fixture.mp4")
        InstrumentationRegistry.getInstrumentation().context.assets.open("quickcut_keyframes.mp4")
            .use { input -> source.outputStream().use { output -> input.copyTo(output) } }
    }

    @After fun cleanUp() {
        source.delete()
    }

    @Test fun actualSaveSettingsAllowAutomaticAndExplicitQualitySelection() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uri = Uri.fromFile(source)
        val metadata = MediaReader.metadata(context, uri)
        val timeline = EditTimeline(listOf(VideoClip(
            id = 1L, uri = uri.toString(), sourceDurationMs = metadata.durationMs,
            hasAudio = metadata.hasAudio,
        )))
        var selected by mutableStateOf(ExportQualitySettings())
        var showCompleted by mutableStateOf(false)
        var theme by mutableStateOf(QuickCutThemeMode.LIGHT)
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 640.dp))) {
                QuickCutTheme(modeOverride = theme) {
                    if (showCompleted) {
                        Ui07aAppSafeSurface {
                        CompletedScreen(
                            videoUri = uri.toString(),
                            onOpen = {},
                            onNew = {},
                            onShare = {},
                            originalAction = OriginalAction.KEEP,
                            savedDateMode = SaveDateMode.CURRENT,
                            exportReport = null,
                            originalStatus = OriginalActionStatus.NONE,
                            originalCount = 1,
                            onRetryOriginalAction = {},
                        )
                        }
                    } else {
                        SaveOptionsDialog(
                            originalAction = OriginalAction.KEEP,
                            onOriginalActionChange = {},
                            dateMode = SaveDateMode.CURRENT,
                            onDateModeChange = {},
                            canSave = true, onSave = {}, onDismiss = {},
                            timeline = timeline, outputQuality = selected,
                            onOutputQualityChange = { selected = it },
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("export-quality-toggle").performScrollTo().performClick()
        compose.onNodeWithTag("export-quality-resolution-AUTO").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("ui05b-quality-result").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("export-quality-resolution-ULTRA_HD_2160").assertIsDisplayed()
        capture("stage15_export_auto.png")
        Ui07aVisualEvidence.capture("ui07a_light_save_options.png")
        compose.runOnIdle { theme = QuickCutThemeMode.DARK }
        compose.onNodeWithTag("ui05b-quality-result").performScrollTo().assertIsDisplayed()
        Ui07aVisualEvidence.capture("ui07a_dark_save_options.png")
        compose.runOnIdle { theme = QuickCutThemeMode.LIGHT }
        compose.onNodeWithTag("export-quality-quality-BALANCED").performScrollTo().performClick()
        compose.waitUntil(15_000) {
            selected.quality == ExportQualityLevel.BALANCED &&
                (compose.onAllNodesWithTag("export-quality-estimate").fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodesWithTag("export-quality-unavailable").fetchSemanticsNodes().isNotEmpty())
        }
        compose.onNodeWithTag("export-quality-quality-BALANCED").assertIsDisplayed()
        capture("stage15_export_quality.png")
        compose.onNodeWithTag("export-quality-resolution-ULTRA_HD_2160").performScrollTo().performClick()
        compose.waitUntil(15_000) {
            selected.resolution == ExportResolution.ULTRA_HD_2160 &&
                compose.onAllNodesWithTag("export-quality-unavailable").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("export-quality-resolution-ULTRA_HD_2160").assertIsSelected()
        compose.onNodeWithTag("export-quality-unavailable").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("저장 시작").assertIsNotEnabled()
        capture("stage15_export_unsupported.png")

        // Real Android UI screenshot using an on-device MP4 fixture; this is a
        // layout check, not a claim that the fixture was exported by the app.
        compose.runOnIdle { showCompleted = true }
        compose.onNodeWithText("저장 완료").assertIsDisplayed()
        compose.onNodeWithTag("ui05b-completed-actions").assertExists()
        capture("ui05b_export_completed.png")
        Ui07aVisualEvidence.capture("ui07a_light_completed.png")
        compose.runOnIdle { theme = QuickCutThemeMode.DARK }
        compose.onNodeWithText("저장 완료").assertIsDisplayed()
        Ui07aVisualEvidence.capture("ui07a_dark_completed.png")
        compose.onNodeWithTag("ui05b-completed-facts").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ui05b-original-status").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("갤러리에서 열기").performScrollTo().assertIsDisplayed()
    }

    private fun capture(name: String) {
        check(name in setOf("stage15_export_auto.png", "stage15_export_quality.png",
            "stage15_export_unsupported.png", "ui05b_export_completed.png"))
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.filesDir, "design-review")
        check(dir.isDirectory || dir.mkdirs())
        val image = stableScreenshot(name)
        val output = File(dir, name)
        try {
            output.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            image.recycle()
        }
        check(output.length() > 0L)
    }
    private fun stableScreenshot(name: String): Bitmap {
        val instrument = InstrumentationRegistry.getInstrumentation()
        var colorsSeen = 0
        for (attempt in 0 until 8) {
            compose.waitForIdle()
            Thread.sleep(if (attempt == 0) 350L else 220L)
            val screenshot = instrument.uiAutomation.takeScreenshot() ?: continue
            if (screenshot.width < 200 || screenshot.height < 200) {
                screenshot.recycle()
                continue
            }
            val visibleColors = HashSet<Int>()
            for (row in 9..42) for (column in 4..28) {
                val pixel = screenshot.getPixel(
                    screenshot.width * column / 32,
                    screenshot.height * row / 50,
                ) and 0x00FFFFFF
                visibleColors.add(pixel)
            }
            colorsSeen = visibleColors.size
            if (colorsSeen >= 3) return screenshot
            screenshot.recycle()
        }
        error("Blank Android export UI screenshot: $name (visibleColors=$colorsSeen)")
    }


}
