package com.hebi.quickcut.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import com.hebi.quickcut.settings.QuickCutThemeMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.editor.TextLayer
import com.hebi.quickcut.editor.TextLayerColor
import com.hebi.quickcut.editor.VideoClip
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class Stage18TextEditorScreensInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var source: File

    @Before fun prepare() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        source = File(instrument.targetContext.cacheDir, "stage18_text_ui.mp4")
        instrument.context.assets.open("quickcut_fixture.mp4").use { input ->
            source.outputStream().use { output -> input.copyTo(output) }
        }
    }

    @After fun cleanup() { source.delete() }

    @Test fun textEditEmptyEntrySelectedColorAndTimingCapture() {
        val clip = VideoClip(1, Uri.fromFile(source).toString(), 3_000)
        var applied: List<TextLayer>? = null
        var theme by mutableStateOf(QuickCutThemeMode.LIGHT)
        // Gesture tests must use the emulator's real visible window. ForcedSize is
        // reserved for the separate layout/large-font screenshot scenario below.
        compose.setContent {
            QuickCutTheme(modeOverride = theme) {
                Box(Modifier.fillMaxSize().background(LocalCutPalette.current.background).safeDrawingPadding()) {
                    TextEditorScreen(clip, onApply = { applied = it }, onCancel = {})
                }
            }
        }
        // Seek twice while the composition warms up. Check the actual player, not the slider.
        val seek = compose.onNodeWithTag("text-preview-seek")
        seek.performSemanticsAction(SemanticsActions.SetProgress) { it(750f) }
        seek.performSemanticsAction(SemanticsActions.SetProgress) { it(1_500f) }
        compose.waitUntil(15_000L) { compose.runOnUiThread { isAtPreviewTarget(1_500L) } }
        compose.onNodeWithTag("text-video-preview").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("text-layer-add").assertIsEnabled()
        compose.onNodeWithTag("text-apply").assertIsDisplayed()
        capture("stage18_text_empty.png")
        seek.performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        compose.waitUntil(15_000L) { compose.runOnUiThread { isAtPreviewTarget(0L) } }
        // Replay a physical tap after revealing the button; semantics-only click can be
        // acknowledged even when the emulator has not delivered the touch to the UI.
        compose.onNodeWithTag("text-layer-add").performScrollTo().assertIsEnabled()
        compose.waitForIdle()
        // The actual tapped widget must reveal an editable text field. This outcome,
        // and the following nonblank captures, are the release gates rather than
        // a transient "displayed" flag while the video preview surface reattaches.
        compose.onNodeWithTag("text-layer-add").performTouchInput { click() }
        compose.waitUntil(10_000L) {
            compose.onAllNodesWithTag("text-layer-input").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("text-layer-input").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ui05a-selected-text-layer").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("text-invalid").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("text-apply").assertIsNotEnabled()
        compose.onNodeWithTag("text-layer-input").performTextReplacement("가".repeat(33))
        compose.onNodeWithTag("text-apply").assertIsNotEnabled()
        compose.onNodeWithTag("text-selected-frame").assertDoesNotExist()
        compose.onNodeWithTag("text-layer-input").performTextReplacement("하나\n둘\n셋\n넷")
        compose.onNodeWithTag("text-apply").assertIsNotEnabled()
        val atLimit = List(3) { "가".repeat(26) }.joinToString("\n")
        compose.onNodeWithTag("text-layer-input").performTextReplacement(atLimit + "나")
        compose.onNodeWithTag("text-layer-input").assertTextContains(atLimit)
        compose.onNodeWithTag("text-apply").assertIsEnabled()
        compose.onNodeWithTag("text-layer-input").performTextReplacement("")
        compose.onNodeWithTag("text-layer-input").performTextInput("테스트 영상 문구")
        compose.onNodeWithTag("text-apply").assertIsEnabled()
        val short = TextLayer(1L, "가", 0L, 1_000L)
        val small = com.hebi.quickcut.media.TextOverlayEffects.selectionBounds(short)
        val long = com.hebi.quickcut.media.TextOverlayEffects.selectionBounds(
            short.copy(text = "동해안 여름 산책", size = 135),
        )
        val multi = com.hebi.quickcut.media.TextOverlayEffects.selectionBounds(short.copy(text = "가\n나"))
        check(long.width() > 5 * small.width() && long.height() > small.height())
        check(multi.height() > small.height() && multi.width() < 1.5f * small.width())
        hideImeAndWait()
        compose.onNodeWithTag("text-layer-input").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("text-apply").assertIsDisplayed().assertIsEnabled()
        capture("stage18_text_selected.png")
        compose.onNodeWithTag("text-selected-frame").performScrollTo().assertIsDisplayed()
            .performTouchInput { swipe(center, Offset(center.x * 1.7f, center.y)) }
        compose.onNodeWithTag("text-section-style").performScrollTo().performClick()
        compose.onNodeWithTag("text-color-YELLOW").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("text-section-timing").performScrollTo().performClick()
        hideImeAndWait()
        compose.onNodeWithTag("text-layer-timing").performScrollTo()
        compose.waitUntil(10_000L) {
            try {
                compose.onNodeWithTag("text-layer-timing").assertIsDisplayed()
                true
            } catch (_: AssertionError) {
                false
            }
        }
        compose.onNodeWithTag("text-apply").assertIsDisplayed().assertIsEnabled()
        capture("stage18_text_styled.png")
        Ui07aVisualEvidence.capture("ui07a_light_text.png")
        compose.runOnIdle { theme = QuickCutThemeMode.DARK }
        compose.onNodeWithTag("text-apply").assertIsDisplayed().assertIsEnabled()
        Ui07aVisualEvidence.capture("ui07a_dark_text.png")
        compose.onNodeWithTag("text-apply").performClick()
        compose.runOnIdle {
            val layer = checkNotNull(applied).single()
            check(layer.x > 0.5f) { "Dragging right must move the selected layer in the video" }
            assertEquals(TextLayerColor.YELLOW, layer.color)
            assertEquals("테스트 영상 문구", layer.text)
        }
    }

    @Test fun largeFontTabletRendersPinnedApplyAndMultipleLayers() {
        var visible by mutableStateOf(true)
        var applied: List<TextLayer>? = null
        val clip = VideoClip(1, Uri.fromFile(source).toString(), 3_000, textLayers = listOf(
            TextLayer(1L, "QuickCut Test", 0L, 2_800L),
            TextLayer(2L, "두 번째 문구", 200L, 2_800L),
        ))
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(860.dp, 640.dp))) {
                DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(1.6f)) {
                    QuickCutTheme {
                        Box(Modifier.fillMaxSize().background(LocalCutPalette.current.background).safeDrawingPadding()) {
                            val state = rememberSaveableStateHolder()
                            if (visible) state.SaveableStateProvider("text-editor") {
                                TextEditorScreen(clip, onApply = { applied = it }, onCancel = {})
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("text-apply").assertIsDisplayed()
        compose.onNodeWithTag("text-apply").assertIsEnabled()
        capture("stage18_text_largefont.png")
        // Bring the selector into view and confirm both selection and input
        // before changing a draft on the scaled tablet.
        compose.onNodeWithTag("ui05a-selected-text-layer").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("text-layer-2").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick) { click -> check(click()) }
            .assertIsSelected()
        compose.onNodeWithTag("text-layer-input").performScrollTo().assertIsDisplayed()
            .assertTextContains("두 번째 문구").performTextReplacement("수정 중")
        hideImeAndWait()
        compose.onNodeWithTag("text-section-timing").performScrollTo().performClick()
        // Switching sections clears text focus. Wait for the resulting inset change,
        // then scroll to the actual input, since the stacked fields can exceed the viewport.
        hideImeAndWait()
        val timingFields = compose.onNodeWithTag("ui05a-text-timing-fields")
        val endSeconds = compose.onNodeWithTag("text-end-seconds")
        timingFields.performScrollTo()
        // At 1.6x the second field sits below the first. A late inset/layout
        // change can move it out of view after the initial parent scroll.
        compose.waitUntil(10_000L) {
            endSeconds.performScrollTo()
            try {
                endSeconds.assertIsDisplayed()
                timingFields.assertIsDisplayed()
                true
            } catch (_: AssertionError) {
                false
            }
        }
        endSeconds.assertIsDisplayed()
        timingFields.assertIsDisplayed()
        compose.onNodeWithTag("text-apply").assertIsDisplayed()
        endSeconds.performTextReplacement("1.5")
        compose.onNodeWithTag("text-apply").assertIsNotEnabled()
        compose.onNodeWithTag("text-layer-1").assertIsNotEnabled()
        compose.onNodeWithTag("text-layer-add").assertIsNotEnabled()
        compose.onNodeWithTag("text-layer-remove").assertIsNotEnabled()
        compose.runOnIdle { visible = false }
        compose.onNodeWithTag("text-apply").assertDoesNotExist()
        compose.runOnIdle { visible = true }
        compose.onNodeWithTag("text-apply").assertIsNotEnabled()
        compose.onNodeWithTag("text-layer-2").assertIsSelected()
        compose.onNodeWithTag("text-start-seconds").assertTextContains("0.2")
        compose.onNodeWithTag("text-end-seconds").assertTextContains("1.5")
        compose.onNodeWithTag("text-layer-remove").assertIsNotEnabled()
        hideImeAndWait()
        compose.onNodeWithTag("text-time-apply").performScrollTo().performClick()
        compose.onNodeWithTag("text-layer-1").assertIsEnabled()
        compose.onNodeWithTag("text-layer-remove").assertIsEnabled()
        compose.onNodeWithTag("text-apply").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(clip.textLayers.first(), applied?.first())
            assertEquals(clip.textLayers.last().copy(text = "수정 중", endMs = 1_500L), applied?.last())
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun isAtPreviewTarget(targetMs: Long): Boolean {
        fun find(view: android.view.View): androidx.media3.common.Player? {
            if (view is androidx.media3.ui.PlayerView) return view.player
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
                find(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        val player = find(compose.activity.window.decorView) ?: return false
        return player.playbackState == androidx.media3.common.Player.STATE_READY &&
            kotlin.math.abs(player.currentPosition - targetMs) <= 50L
    }

    private fun hideImeAndWait() {
        compose.runOnUiThread {
            val window = compose.activity.window
            WindowInsetsControllerCompat(window, window.decorView)
                .hide(WindowInsetsCompat.Type.ime())
        }
        // A hide request is asynchronous; require actual window insets before
        // proving that the editor and pinned apply action are visible.
        compose.waitUntil(10_000L) {
            var hidden = false
            compose.runOnUiThread {
                val insets = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                hidden = insets != null && !insets.isVisible(WindowInsetsCompat.Type.ime())
            }
            hidden
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        require(name in setOf(
            "stage18_text_empty.png", "stage18_text_selected.png",
            "stage18_text_styled.png", "stage18_text_largefont.png",
        ))
        compose.waitForIdle()
        // A Pixel Launcher/System UI ANR can overlay an otherwise valid Compose screen.
        // Require real activity window focus; never approve a screenshot of that OS dialog.
        compose.waitUntil(20_000L) {
            compose.activity.window.decorView.hasWindowFocus()
        }
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "design-review")
        check(dir.isDirectory || dir.mkdirs())
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        var verified: Bitmap? = null
        val emptyPreview = if (name == "stage18_text_empty.png") {
            compose.onNodeWithTag("text-video-preview").fetchSemanticsNode().boundsInWindow
        } else null
        // SwiftShader sometimes returns a transient white frame while the Compose surface
        // is being updated. Retry a bounded number of real captures; never accept a blank PNG.
        for (attempt in 1..6) {
            compose.waitForIdle()
            val candidate = automation.takeScreenshot()
            if (candidate != null) {
                val step = maxOf(1, candidate.width / 40)
                var scanned = 0
                var dark = 0
                for (y in candidate.height / 12 until candidate.height * 3 / 4 step step) {
                    for (x in 0 until candidate.width step step) {
                        val pixel = candidate.getPixel(x, y)
                        if (Color.red(pixel) < 96 && Color.green(pixel) < 96 &&
                            Color.blue(pixel) < 110
                        ) dark++
                        scanned++
                    }
                }
                val visible = if (emptyPreview != null) {
                    // The fixture is solid blue. A ready frame is not a dark placeholder.
                    var samples = 0
                    var blue = 0
                    val minX = emptyPreview.left.toInt().coerceAtLeast(0)
                    val maxX = emptyPreview.right.toInt().coerceAtMost(candidate.width)
                    val minY = emptyPreview.top.toInt().coerceAtLeast(0)
                    val maxY = emptyPreview.bottom.toInt().coerceAtMost(candidate.height)
                    for (y in minY until maxY step step) for (x in minX until maxX step step) {
                        val p = candidate.getPixel(x, y)
                        samples++
                        if (Color.blue(p) > 160 && Color.red(p) < 80 && Color.green(p) < 80) blue++
                    }
                    samples >= 32 && blue * 3 > samples && hasVisibleEditorChrome(candidate)
                } else if (name == "stage18_text_styled.png" ||
                    name == "stage18_text_selected.png"
                ) {
                    // The keyboard and scrolling editor can hide the black
                    // preview. Validate both real editor chrome regions instead
                    // of relying on the preview's dark pixel area.
                    hasVisibleEditorChrome(candidate)
                } else {
                    dark * 25 > scanned
                }
                if (visible) {
                    verified = candidate
                    break
                }
                if ((emptyPreview != null || name == "stage18_text_styled.png" ||
                    name == "stage18_text_selected.png") && attempt == 6
                ) {
                    val rejected = File(dir, name.removeSuffix(".png") + "_rejected.png")
                    rejected.outputStream().use {
                        check(candidate.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    Log.w("QuickCutStage18Capture",
                        "Text editor screenshot rejected after six real Android captures: $name " +
                            "lastCandidate=${candidate.width}x${candidate.height} " +
                            "darkUpper=$dark/$scanned evidence=${rejected.absolutePath}")
                }
                candidate.recycle()
            }
            if (attempt < 6) Thread.sleep(300L)
        }
        val bitmap = checkNotNull(verified) {
            "Text editor screenshot is blank or hidden after 6 Android captures: $name"
        }
        val target = File(dir, name)
        try {
            target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        check(target.length() > 0L)
    }

    private fun hasVisibleEditorChrome(bitmap: Bitmap): Boolean {
        if (bitmap.width < 200 || bitmap.height < 200) return false
        val stride = maxOf(1, bitmap.width / 40)
        fun countContrast(from: Int, to: Int): Triple<Int, Int, Int> {
            var dark = 0
            var light = 0
            var pixels = 0
            for (y in from until to step stride) {
                for (x in 0 until bitmap.width step stride) {
                    val color = bitmap.getPixel(x, y)
                    if (Color.red(color) < 96 && Color.green(color) < 96 &&
                        Color.blue(color) < 110) dark++
                    if (Color.red(color) > 190 && Color.green(color) > 190 &&
                        Color.blue(color) > 190) light++
                    pixels++
                }
            }
            return Triple(dark, light, pixels)
        }
        // The editor header is at the top of the real Android window, not in
        // the 1/12..1/6 viewport band (which becomes blank when input scrolling
        // moves the black preview offscreen). Check the actual fixed title row,
        // and keep requiring contrasting pixels in the pinned bottom action row.
        val (headerDark, headerLight, headerPixels) =
            countContrast(bitmap.height / 40, bitmap.height / 8)
        val (footerDark, footerLight, footerPixels) =
            countContrast(bitmap.height * 7 / 8, bitmap.height * 39 / 40)
        return headerPixels > 0 && footerPixels > 0 &&
            headerDark * 100 >= headerPixels &&
            footerDark * 20 >= footerPixels &&
            headerLight * 100 >= headerPixels &&
            footerLight * 100 >= footerPixels
    }
}
