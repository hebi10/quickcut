package com.hebi.quickcut.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.segments.ExtractionSessionStore
import com.hebi.quickcut.segments.ExtractionScreen
import com.hebi.quickcut.segments.ExtractionViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class Stage14ExtractionScreensInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var video: File
    private lateinit var otherVideo: File
    private lateinit var store: ExtractionSessionStore
    private lateinit var model: ExtractionViewModel

    @Before fun prepareFixture() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        video = File(app.cacheDir, "quickcut_stage14_fixture.mp4")
        otherVideo = File(app.cacheDir, "quickcut_stage14_other_fixture.mp4")
        InstrumentationRegistry.getInstrumentation().context.assets.open("quickcut_keyframes.mp4").use { input ->
            video.outputStream().use { output -> input.copyTo(output) }
        }
        store = ExtractionSessionStore(app, "quickcut_stage14_test_only.json")
        store.clear()
        model = ExtractionViewModel(app, store)
        model.importVideo(app, Uri.fromFile(video))
    }

    @After fun cleanupFixture() {
        video.delete()
        otherVideo.delete()
        store.clear()
    }

    @Test fun singleAndTripleSegmentScreensAreCaptured() {
        var theme by mutableStateOf(QuickCutThemeMode.LIGHT)
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 640.dp))) {
                QuickCutTheme(modeOverride = theme) {
                    Ui07aAppSafeSurface {
                        ExtractionScreen(model, onSelectVideo = {}, onBack = {})
                    }
                }
            }
        }
        waitForImport()
        compose.onNodeWithText("여러 구간 추출").assertIsDisplayed()
        assertNarrowVerticalOrder()
        compose.onNodeWithText("선택 구간 미리보기").performScrollTo().assertIsDisplayed()
        capture("stage14_extraction_one.png")
        compose.onNodeWithContentDescription("구간 1 제거").assertDoesNotExist()
        compose.onNodeWithTag("extraction-save-summary").assertTextContains("남은 1개", substring = true)
        compose.runOnIdle {
            val duration = requireNotNull(model.session).durationMs
            model.addSegment(duration / 3)
            model.addSegment(duration * 2 / 3)
        }
        assertNarrowVerticalOrder()
        compose.onNodeWithTag("ui04b-extraction-range-summary").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("extraction-manual-time-toggle").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("구간 추가").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("개별 저장 · 3개").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("추출할 구간 (3개)").performScrollTo().assertIsDisplayed()
        capture("stage14_extraction_three.png")
        capture("ui04b_extraction_three.png")
        Ui07aVisualEvidence.capture("ui07a_light_extraction.png")
        compose.runOnIdle { theme = QuickCutThemeMode.DARK }
        compose.onNodeWithText("추출할 구간 (3개)").performScrollTo().assertIsDisplayed()
        Ui07aVisualEvidence.capture("ui07a_dark_extraction.png")
        compose.waitUntil(15_000L) {
            compose.onAllNodesWithTag("clip-thumbnail-frame", useUnmergedTree = true)
                .fetchSemanticsNodes().size == 3
        }
        compose.onNodeWithTag("extraction-save-summary").assertTextContains("남은 3개", substring = true)
        compose.onNodeWithTag("extraction-row-3").assertIsSelected()
        compose.onNodeWithContentDescription("구간 1 제거").assertIsEnabled()
        compose.onNodeWithTag("extraction-row-1").performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
        compose.onNodeWithTag("extraction-row-1").assertIsSelected()
        compose.runOnIdle { assertEquals(1L, model.selected?.range?.id) }

        // An unapplied time must not silently disappear when starting another range or import.
        compose.onNodeWithTag("extraction-manual-time-toggle")
            .performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
        compose.onAllNodes(hasSetTextAction())[1]
            .performSemanticsAction(SemanticsActions.SetText) { set -> assertTrue(set(AnnotatedString("0.5"))) }
        compose.onNodeWithTag("extraction-row-2").assertIsNotEnabled()
        compose.onNodeWithText("구간 추가").assertIsNotEnabled()
        compose.onNodeWithText("영상 선택").assertIsNotEnabled()
        compose.onNodeWithText("개별 저장 · 3개").assertIsNotEnabled()
        compose.onNodeWithText("입력 되돌리기")
            .performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
        compose.onNodeWithTag("extraction-row-2").assertIsEnabled()
        compose.onNodeWithText("개별 저장 · 3개").assertIsEnabled()

        val before = checkNotNull(store.load())
        compose.runOnIdle { model.importVideo(compose.activity, Uri.fromFile(video)) }
        waitForImport()
        assertEquals(before, store.load())
        compose.runOnIdle {
            assertEquals(1L, model.selectedId)
            model.dismissNotice()
        }
        video.copyTo(otherVideo, overwrite = true)
        compose.runOnIdle { model.importVideo(compose.activity, Uri.fromFile(otherVideo)) }
        waitForImport()
        compose.onNodeWithText("기존 구간 유지")
            .performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
        assertEquals(before, store.load())
        compose.runOnIdle { model.importVideo(compose.activity, Uri.fromFile(otherVideo)) }
        waitForImport()
        compose.onNodeWithText("새 영상 열기")
            .performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
        waitForImport()
        val replaced = checkNotNull(store.load())
        assertEquals(Uri.fromFile(otherVideo).toString(), replaced.sourceUri)
        assertEquals(1, replaced.items.size)
        assertTrue(video.length() > 0L)
    }

    @Test fun tabletAndLargeFontStillShowSegmentControls() {
        lateinit var focus: FocusManager
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(860.dp, 640.dp))) {
                DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(1.6f)) {
                    focus = LocalFocusManager.current
                    QuickCutTheme {
                        Ui07aAppSafeSurface {
                            ExtractionScreen(model, onSelectVideo = {}, onBack = {})
                        }
                    }
                }
            }
        }
        waitForImport()
        compose.onNodeWithTag("extraction-manual-time-toggle").performScrollTo().performClick()
        compose.onNodeWithText("구간 적용").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ui04b-extraction-range-summary").performScrollTo().assertIsDisplayed()
        capture("stage14_extraction_tablet_largefont.png")
        capture("ui04b_extraction_largefont.png")

        val end = compose.onAllNodes(hasSetTextAction())[1]
        val save = compose.onNodeWithText("개별 저장 · 1개")
        end.performScrollTo().assertIsDisplayed().performTextReplacement("0.05")
        compose.onNodeWithText("구간 적용").assertIsNotEnabled()
        save.assertIsNotEnabled()
        end.performTextReplacement("0.5")
        save.assertIsNotEnabled()
        // Validation changes the height of the form. Let the IME release the
        // viewport before scrolling from the end field back to the apply button.
        compose.runOnIdle {
            focus.clearFocus(force = true)
            val window = compose.activity.window
            WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
        compose.waitUntil(10_000L) {
            var hidden = false
            compose.runOnUiThread {
                hidden = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == false
            }
            hidden
        }
        compose.waitForIdle()
        // ForcedSize scales the tablet into a phone window. Invoke the displayed button's
        // click action, then distinguish a rejected write from an incorrect save-button state.
        compose.onNodeWithText("구간 적용").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
        compose.runOnIdle {
            assertNull(model.notice)
            val applied = requireNotNull(model.selected).range
            assertEquals(500L, applied.endMs)
            assertEquals(applied, store.load()?.items?.single()?.range)
        }
        save.assertIsEnabled()
        compose.runOnIdle {
            val applied = requireNotNull(model.selected).range
            assertFalse(model.updateSegment(applied.id, 0L, 50L))
            assertEquals(applied, model.selected?.range)
            assertEquals(applied, store.load()?.items?.single()?.range)
            assertNotNull(model.notice)
        }
    }

    private fun assertNarrowVerticalOrder() {
        compose.waitForIdle()
        val preview = compose.onNodeWithTag("extraction-preview", useUnmergedTree = true).fetchSemanticsNode()
        val editor = compose.onNodeWithTag("extraction-range-editor", useUnmergedTree = true).fetchSemanticsNode()
        val rows = compose.onNodeWithTag("extraction-rows", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("Preview and range editor must not overlap",
            preview.positionInRoot.y + preview.size.height <= editor.positionInRoot.y + 1f)
        assertTrue("Range editor and segment list must not overlap",
            editor.positionInRoot.y + editor.size.height <= rows.positionInRoot.y + 1f)
    }

    private fun waitForImport() {
        compose.waitUntil(15_000L) { model.session != null && !model.importing && !model.recovering }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        check(name in setOf(
            "stage14_extraction_one.png",
            "stage14_extraction_three.png",
            "stage14_extraction_tablet_largefont.png",
            "ui04b_extraction_three.png",
            "ui04b_extraction_largefont.png",
        ))
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.filesDir, "design-review")
        check(folder.isDirectory || folder.mkdirs())
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            ?: error("Android 화면 캡처에 실패했습니다.")
        val file = File(folder, name)
        try {
            file.outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
        check(file.length() > 0L)
    }
}
