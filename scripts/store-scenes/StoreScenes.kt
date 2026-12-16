package com.hebi.quickcut.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.batch.BatchClipMode
import com.hebi.quickcut.batch.BatchScreen
import com.hebi.quickcut.batch.BatchSessionStore
import com.hebi.quickcut.batch.BatchViewModel
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.EditorSessionSnapshot
import com.hebi.quickcut.editor.EditorViewModel
import com.hebi.quickcut.editor.OriginalAction
import com.hebi.quickcut.editor.ProjectStore
import com.hebi.quickcut.editor.QuickCutPage
import com.hebi.quickcut.editor.TextLayer
import com.hebi.quickcut.editor.TextLayerColor
import com.hebi.quickcut.editor.VideoClip
import com.hebi.quickcut.media.SaveDateMode
import com.hebi.quickcut.segments.ExtractionScreen
import com.hebi.quickcut.segments.ExtractionSessionStore
import com.hebi.quickcut.segments.ExtractionViewModel
import com.hebi.quickcut.settings.QuickCutSettings
import com.hebi.quickcut.settings.QuickCutThemeMode
import com.hebi.quickcut.settings.QuickTrimSettings
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Installed only on the disposable capture emulator. No changes to the release or regression suites. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class StoreScenes {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as Application
    private val owners = ViewModelStore()
    private val settings = QuickCutSettings(app)

    @Before fun prepare() {
        check(InstrumentationRegistry.getArguments().getString("storeScenes") == "005")
        QuickCutGuides.all.forEach { QuickCutGuideState.markSeen(app, it.id) }
        settings.saveQuick(QuickTrimSettings(0L, 0L, false))
        settings.saveOriginalAction(OriginalAction.KEEP)
    }

    @After fun releaseModels() = compose.runOnUiThread { owners.clear() }

    private fun source(seconds: Int): Uri {
        val destination = File(app.cacheDir, "동해안 산책 $seconds.mp4")
        if (!destination.isFile) {
            instrumentation.context.assets.open("coast-$seconds.mp4").use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return Uri.fromFile(destination)
    }

    private fun show(dark: Boolean, content: @Composable () -> Unit) {
        compose.setContent {
            QuickCutTheme(modeOverride = if (dark) QuickCutThemeMode.DARK else QuickCutThemeMode.LIGHT) {
                Ui07aAppSafeSurface { content() }
            }
        }
    }

    private fun frames(count: Int) {
        compose.waitUntil(25_000L) {
            compose.onAllNodesWithTag("clip-thumbnail-frame", useUnmergedTree = true)
                .fetchSemanticsNodes().size >= count
        }
    }

    private fun setSlider(tag: String, position: Float) {
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetProgress) { it(position) }
    }

    private fun editor(quick: Boolean): EditorViewModel {
        val model = compose.runOnIdle { EditorViewModel(app).also { owners.put("editor", it) } }
        val uri = source(8)
        compose.runOnIdle {
            model.changeQuickMode(quick)
            model.importVideos(app, listOf(uri))
        }
        compose.waitUntil(25_000L) { model.page == QuickCutPage.EDITOR }
        return model
    }

    @Test fun quick() {
        val model = editor(quick = true)
        compose.runOnIdle {
            model.trimSelected(2_000L, 6_500L)
            model.seek(2_000L)
            check(model.timeline.totalDurationMs == 4_500L)
        }
        show(true) {
            QuickTrimScreen(model, settings, {}, {}, {}, {}, onSaveProject = {}, onFastSave = {})
        }
        frames(6)
        compose.onNodeWithContentDescription("뒤에서 자를 시간 1초 증가").performScrollTo()
        compose.onNodeWithContentDescription("자르기 구간 조절").assertIsDisplayed()
        compose.onNodeWithText("00:02.0 – 00:06.5").assertIsDisplayed()
        compose.onNodeWithText("00:04.5").assertIsDisplayed()
        compose.onNodeWithText("영상 저장").assertIsEnabled().assertIsDisplayed()
        shot("01", requireVideo = true)
    }

    @Test fun batch() {
        val files = listOf(8, 10, 12, 15).map(::source)
        val model = compose.runOnIdle {
            BatchViewModel(app, BatchSessionStore(File(app.cacheDir, "store-batch.json"))).apply {
                owners.put("batch", this)
                draftMode = BatchClipMode.REMOVE_EDGES
                draftLeadingSeconds = "3"
                draftTrailingSeconds = "3"
                saveDateMode = SaveDateMode.CURRENT
                originalAction = OriginalAction.KEEP
                addVideos(app, files)
            }
        }
        compose.waitUntil(25_000L) { model.files.size == 4 && !model.isImporting }
        show(false) { BatchScreen(model, {}, {}, { _, _, _ -> }) }
        frames(4)
        compose.onNodeWithTag("batch-trailing-summary").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("batch-leading-summary").assertIsDisplayed()
        compose.onNodeWithTag("batch-save-summary").assertIsDisplayed()
            .assertTextContains("선택 4개 · 예상 저장 4개 · 제외 0개")
        compose.onNodeWithTag("batch-save").assertIsEnabled()
        compose.onNodeWithTag("batch-selection-count").assertIsDisplayed()
        shot("02")
    }

    @Test fun segments() {
        val uri = source(8)
        val model = compose.runOnIdle {
            ExtractionViewModel(app, ExtractionSessionStore(app, "store-segments.json")).also {
                owners.put("ranges", it)
                it.importVideo(app, uri)
            }
        }
        compose.waitUntil(25_000L) { model.session != null && !model.busy }
        compose.runOnIdle {
            check(model.updateSegment(1, 0, 2_000))
            model.addSegment(2_500)
            check(model.updateSegment(2, 2_500, 5_500))
            model.addSegment(6_000)
            check(model.session!!.items.sumOf { it.range.durationMs } == 7_000L)
        }
        show(false) { ExtractionScreen(model, onSelectVideo = {}, onBack = {}) }
        frames(3)
        compose.onNodeWithText("개별 저장 · 3개").performScrollTo().assertIsDisplayed().assertIsEnabled()
        // Include the list's real bottom inset instead of a sliver of the previous player.
        compose.onNode(hasScrollAction() and hasAnyDescendant(hasText("개별 저장 · 3개")))
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 64f) }
        compose.waitForIdle()
        compose.onNodeWithText("개별 저장 · 3개").assertIsDisplayed()
        compose.onNodeWithTag("extraction-row-1").assertIsDisplayed()
        compose.onNodeWithTag("extraction-row-3").assertIsSelected()
        shot("03")
    }

    @Test fun detail() {
        val model = editor(quick = false)
        compose.runOnIdle {
            model.trimSelected(0, 6_800)
            model.seek(3_400)
            model.splitSelected()
            model.selectClip(model.timeline.clips.first().id)
            model.seek(1_200)
            check(model.timeline.clips.map { it.durationMs } == listOf(3_400L, 3_400L))
        }
        show(true) { EditorScreen(model, {}, {}, onSaveProject = {}) }
        frames(3)
        compose.onNodeWithTag("ui04a-selected-clip").assertIsDisplayed()
        compose.onNodeWithTag("editor-tool-split").assertIsDisplayed()
        shot("04", requireVideo = true)
    }

    @Test fun crop() {
        val clip = VideoClip(1, source(8).toString(), 8_000)
        show(true) { CropEditorScreen(clip, onApply = {}, onCancel = {}) }
        compose.waitUntil(20_000L) {
            compose.onAllNodesWithTag("crop-preview").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("crop-preset-SQUARE").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("crop-apply").assertIsEnabled().assertIsDisplayed()
        shot("05", requireVideo = true)
    }

    @Test fun audio() {
        val clip = VideoClip(1, source(8).toString(), 8_000, hasAudio = true)
        val entry = androidx.compose.runtime.mutableIntStateOf(1)
        show(false) {
            androidx.compose.runtime.key(entry.intValue) {
                AudioEditorScreen(clip, onApply = { _, _ -> }, onCancel = {})
            }
        }
        fun has(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        compose.waitUntil(25_000L) { has("audio-waveform") || has("audio-waveform-unavailable") }
        if (has("audio-waveform-unavailable")) {
            // Reopen the same screen once on explicit analysis failure, with the original audio.
            compose.runOnIdle { entry.intValue = 2 }
            compose.waitForIdle()
            compose.waitUntil(25_000L) { has("audio-waveform") || has("audio-waveform-unavailable") }
        }
        compose.onNodeWithTag("audio-waveform").assertExists()
        File(app.filesDir, "store-audio-entries.txt").writeText(entry.intValue.toString())
        setSlider("audio-volume", 75f)
        compose.onNodeWithTag("audio-fade-toggle").performScrollTo().performClick()
        setSlider("audio-fade-in", 1f)
        setSlider("audio-fade-out", 1.5f)
        compose.onNodeWithTag("audio-fade-out").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("audio-reset").performScrollTo()
        compose.onNodeWithText("소리 적용 예상 파형").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("원본 음량 · 75%").assertIsDisplayed()
        compose.onNodeWithText("페이드 아웃 · 00:01.5").assertIsDisplayed()
        compose.onNodeWithTag("audio-waveform").assertIsDisplayed()
        shot("06")
    }

    @Test fun caption() {
        val title = TextLayer(1, "동해안 여름 산책", 500, 2_500, size = 75,
            color = TextLayerColor.YELLOW, darkBackground = true)
        val clip = VideoClip(1, source(8).toString(), 8_000, endMs = 3_000, textLayers = listOf(title))
        show(true) { TextEditorScreen(clip, onApply = {}, onCancel = {}) }
        compose.onNodeWithTag("text-section-timing").performScrollTo().performClick()
        compose.onNodeWithTag("text-layer-timing").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("text-video-preview").performScrollTo().assertIsDisplayed()
        seekCaption(1_000L)
        seekCaption(1_500L)
        compose.onNodeWithTag("text-selected-frame").assertIsDisplayed()
        val captionWidth = compose.onNodeWithTag("text-selected-frame").fetchSemanticsNode().size.width
        val videoWidth = compose.onNodeWithTag("text-video-preview").fetchSemanticsNode().size.width
        check(captionWidth.toFloat() / videoWidth in 0.44f..0.78f)
        compose.onNodeWithTag("ui05a-text-timing-fields").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("text-selected-frame").assertIsDisplayed()
        compose.onNodeWithTag("text-layer-timing").assertIsDisplayed()
        compose.onNodeWithTag("text-apply").assertIsEnabled()
        shot("07", requireVideo = true, requireCaption = true)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun seekCaption(at: Long) {
        fun find(view: android.view.View): androidx.media3.common.Player? {
            if (view is androidx.media3.ui.PlayerView) return view.player
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
                find(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        setSlider("text-preview-seek", at.toFloat())
        compose.waitUntil(18_000L) {
            compose.runOnUiThread {
                val player = find(compose.activity.window.decorView)
                player != null && player.playbackState == androidx.media3.common.Player.STATE_READY &&
                    !player.isPlaying && kotlin.math.abs(player.currentPosition - at) <= 50L
            }
        }
        compose.waitForIdle()
        SystemClock.sleep(500L)
    }

    @Test fun home() {
        val projects = ProjectStore(app, "store-scenes-005")
        fun keep(seconds: Int, title: String) {
            val clip = VideoClip(1, source(seconds).toString(), seconds * 1_000L)
            projects.save(EditorSessionSnapshot(EditTimeline(listOf(clip)), 1, 0, true), title)
        }
        keep(15, "주말 해변 산책")
        keep(8, "강릉 바다 브이로그")
        val saved = projects.list()
        check(saved.size == 2 && saved.all { it.durationMs != null })
        show(false) {
            StudioStartScreen(onQuick = {}, onSelect = {}, onBatch = {}, canRestore = false,
                onRestore = {}, quickSettings = QuickTrimSettings(), dateMode = SaveDateMode.ORIGINAL,
                onPreferences = {}, onLicenses = {}, projects = saved)
        }
        frames(2)
        saved.forEach { compose.onNodeWithText(it.title).assertIsDisplayed() }
        shot("08")
    }

    // Validate and save the SAME screenshot. Compose idleness alone doesn't imply a rendered video.
    private fun shot(name: String, requireVideo: Boolean = false, requireCaption: Boolean = false) {
        val dir = File(app.filesDir, "store-005")
        check(dir.isDirectory || dir.mkdirs())
        compose.waitForIdle()
        instrumentation.uiAutomation.waitForIdle(300L, 6_000L)
        var diagnostic = "no focused preview"
        repeat(18) { attempt ->
            if (requireCaption && attempt in listOf(6, 12)) {
                seekCaption(if (attempt == 6) 1_250L else 1_750L)
                seekCaption(1_500L)
            }
            SystemClock.sleep(400L)
            if (!compose.activity.window.decorView.hasWindowFocus()) return@repeat
            val bounds = if (requireCaption) compose.onNodeWithTag("text-selected-frame")
                .fetchSemanticsNode().boundsInWindow else null
            val image = instrumentation.uiAutomation.takeScreenshot() ?: return@repeat
            try {
                check(image.width == 1080 && image.height == 1920)
                if (attempt == 17) File(dir, "inspect-$name.png").outputStream().use {
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                if (requireVideo) {
                    var chromatic = 0
                    for (y in 200..660 step 6) for (x in 120..960 step 6) {
                        val p = image.getPixel(x, y)
                        if (Color.blue(p) - Color.red(p) > 25 || Color.green(p) - Color.red(p) > 25) chromatic++
                    }
                    diagnostic = "video pixels=$chromatic"
                    if (chromatic < 450) return@repeat
                }
                if (bounds != null) {
                    var glyphs = 0
                    for (y in bounds.top.toInt().coerceAtLeast(0) until bounds.bottom.toInt().coerceAtMost(image.height))
                        for (x in bounds.left.toInt().coerceAtLeast(0) until bounds.right.toInt().coerceAtMost(image.width)) {
                            val p = image.getPixel(x, y)
                            if (Color.red(p) > 230 && Color.green(p) in 180..243 &&
                                Color.blue(p) in 55..150 && Color.red(p) - Color.blue(p) > 106) glyphs++
                        }
                    diagnostic += " caption pixels=$glyphs selection=$bounds"
                    if (glyphs < 320) return@repeat
                }
                File(dir, "$name.png").outputStream().use {
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                return
            } finally {
                image.recycle()
            }
        }
        error("Scene $name never produced a visible, valid frame ($diagnostic)")
    }
}
