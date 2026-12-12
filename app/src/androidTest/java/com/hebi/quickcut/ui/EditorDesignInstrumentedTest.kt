package com.hebi.quickcut.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn as AndroidOptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.batch.BatchClipMode
import com.hebi.quickcut.batch.BatchScreen
import com.hebi.quickcut.batch.BatchSessionStore
import com.hebi.quickcut.batch.BatchViewModel
import com.hebi.quickcut.editor.EditorSessionSnapshot
import com.hebi.quickcut.editor.EditorSessionStore
import com.hebi.quickcut.editor.EditorViewModel
import com.hebi.quickcut.editor.OriginalAction
import com.hebi.quickcut.editor.QuickCutPage
import com.hebi.quickcut.media.MediaReader
import com.hebi.quickcut.settings.BatchDraftSettings
import com.hebi.quickcut.settings.QuickCutSettings
import com.hebi.quickcut.settings.QuickCutThemeMode
import com.hebi.quickcut.settings.QuickTrimSettings
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
@AndroidOptIn(androidx.media3.common.util.UnstableApi::class)
class EditorDesignInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var editor: EditorViewModel
    private lateinit var batch: BatchViewModel
    private lateinit var settings: QuickCutSettings
    private lateinit var session: EditorSessionStore
    private lateinit var previousQuick: QuickTrimSettings
    private lateinit var previousBatch: BatchDraftSettings
    private lateinit var previousOriginal: OriginalAction
    private var previousSession: EditorSessionSnapshot? = null
    private lateinit var source: File
    private lateinit var batchStore: BatchSessionStore

    @Before fun prepareModels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        settings = QuickCutSettings(context)
        previousQuick = settings.loadQuick()
        previousBatch = settings.loadBatch()
        previousOriginal = settings.loadOriginalAction()
        settings.saveQuick(QuickTrimSettings(0L, 0L, false))
        session = EditorSessionStore(context)
        previousSession = session.load()
        source = File(context.cacheDir, "editor_design_fixture.mp4")
        InstrumentationRegistry.getInstrumentation().context.assets.open("quickcut_keyframes.mp4").use { input ->
            source.outputStream().use { output -> input.copyTo(output) }
        }
        batchStore = BatchSessionStore(File(context.cacheDir, "editor_design_batch_session.json"))
        batchStore.clear()
        compose.runOnUiThread {
            val application = context.applicationContext as Application
            editor = EditorViewModel(application)
            batch = BatchViewModel(application, batchStore)
            batch.draftMode = BatchClipMode.REMOVE_EDGES
            batch.draftLeadingSeconds = "1"
            batch.draftTrailingSeconds = "1"
            batch.originalAction = OriginalAction.KEEP
        }
    }

    @After fun restoreModels() {
        if (::editor.isInitialized) compose.runOnUiThread {
            editor.discardEditing()
            ViewModelStore().apply { put("editor", editor); put("batch", batch) }.clear()
        }
        if (::settings.isInitialized) {
            settings.saveQuick(previousQuick)
            settings.saveBatch(previousBatch)
            settings.saveOriginalAction(previousOriginal)
        }
        if (::session.isInitialized) previousSession?.let(session::save) ?: session.clear()
        if (::batchStore.isInitialized) batchStore.clear()
        if (::source.isInitialized) source.delete()
    }

    @Test fun batchEmptySelectedAndDropdownRemainUsable() {
        showBatch(fontScale = 1f)
        compose.onNodeWithTag("batch-add-videos").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("batch-save").assertIsNotEnabled()
        compose.onNodeWithTag("batch-save-disabled-reason").assertIsDisplayed()
        capture("editor_design_batch_empty")
        compose.onNodeWithTag("batch-mode").performScrollTo().performClick()
        compose.onNode(hasText("앞뒤 구간 자르기") and isSelected()).assertIsDisplayed()
        capture("editor_design_batch_menu")
        compose.onNode(hasText("앞뒤 구간 자르기") and isSelected()).performClick()
        val samples = listOf(source) + listOf("여행_02", "여행_03").map {
            source.copyTo(File(source.parentFile, "$it.mp4"), overwrite = true)
        }
        try {
            compose.runOnUiThread {
                batch.saveDateMode = com.hebi.quickcut.media.SaveDateMode.CURRENT
                batch.addVideos(InstrumentationRegistry.getInstrumentation().targetContext,
                    samples.map { Uri.fromFile(it) })
            }
            compose.waitUntil(25_000L) { batch.files.size == 3 && !batch.isImporting }
            compose.onNodeWithTag("batch-save").assertIsEnabled()
            compose.onNodeWithTag("batch-save-summary")
                .assertTextContains("선택 3개 · 예상 저장 3개 · 제외 0개")
            compose.onNodeWithTag("batch-mode").performScrollTo()
            capture("editor_design_batch_selected")
        } finally {
            samples.drop(1).forEach { it.delete() }
        }
        compose.onNodeWithText("템플릿·저장 옵션 펼치기").performScrollTo().performClick()
        compose.onNodeWithTag("batch-date").performScrollTo().assertIsDisplayed()
        capture("editor_design_batch_options")
    }

    @Test fun largeFontBatchKeepsSelectionAndSaveReasonReachable() {
        showBatch(fontScale = 1.6f)
        compose.onNodeWithTag("batch-add-videos").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("batch-mode").performScrollTo().performClick()
        compose.onNodeWithText("처음 + 마지막 구간 연결").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(BatchClipMode.JOIN_EDGES, batch.draftMode) }
        compose.onNodeWithTag("batch-file-list").performScrollToNode(
            hasTestTag("batch-save-disabled-reason"))
        compose.onNodeWithTag("batch-save-disabled-reason").assertIsDisplayed()
        compose.onNodeWithTag("batch-save-summary").assertIsDisplayed()
        capture("editor_design_batch_large_font")
    }

    @Test fun extraLargeFontBatchKeepsInputsAndSaveReasonReachable() {
        showBatch(fontScale = 2f)
        compose.onNodeWithTag("batch-add-videos").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("batch-mode").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("batch-precise-input-toggle").performScrollTo().performClick()
        compose.onNodeWithTag("batch-leading-minutes").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(56.dp)
        compose.onNodeWithTag("batch-leading-seconds").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(56.dp)
        compose.onNodeWithTag("batch-file-list").performScrollToNode(
            hasTestTag("batch-save-disabled-reason"))
        compose.onNodeWithTag("batch-save-disabled-reason").assertIsDisplayed()
        compose.onNodeWithTag("batch-save").assertIsNotEnabled()
        capture("editor_design_batch_extra_large_font")
    }

    @Test fun quickAndDetailedShowResultTimeWithoutChangingTrimBounds() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.runOnUiThread {
            editor.changeQuickMode(true)
            editor.importVideos(context, listOf(Uri.fromFile(source)))
        }
        compose.waitUntil(25_000L) { editor.page == QuickCutPage.EDITOR }
        compose.runOnUiThread { editor.trimSelected(4_000L, 7_400L) }
        checkNotNull(MediaReader.thumbnail(context, Uri.fromFile(source), 4_000L))
        var detailed by mutableStateOf(false)
        var themeMode by mutableStateOf(QuickCutThemeMode.DARK)
        compose.setContent {
            QuickCutTheme(modeOverride = themeMode) {
                val renderedTheme = if (LocalCutPalette.current.background ==
                    CutPalettes.Light.background) "light" else "dark"
                Box(
                    Modifier.fillMaxSize()
                        .background(LocalCutPalette.current.background)
                        .safeDrawingPadding()
                        .testTag("ui07a-editor-theme-host")
                        .semantics { stateDescription = renderedTheme }
                ) {
                    if (detailed) EditorScreen(editor, {}, {})
                    else QuickTrimScreen(editor, settings, {}, {
                        editor.changeQuickMode(false)
                        detailed = true
                    }, {}, {})
                }
            }
        }
        waitForPreview(ExoPlayer::class.java)
        capture("editor_design_quick_trim")
        awaitRenderedPalette(expectLight = false)
        capture("editor_design_quick_trim_dark")
        compose.runOnIdle { themeMode = QuickCutThemeMode.LIGHT }
        awaitRenderedPalette(expectLight = true)
        capture("editor_design_quick_trim_light")
        compose.runOnIdle { themeMode = QuickCutThemeMode.DARK }
        awaitRenderedPalette(expectLight = false)
        compose.onNodeWithTag("ui04a-quick-result-summary").assertExists()
        compose.onNodeWithText("결과 영상").performScrollTo().assertIsDisplayed()
        capture("editor_design_quick_trim_result")
        compose.onNodeWithContentDescription("자르기 구간 조절").assertExists()
        compose.onNodeWithText("영상 저장").assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle {
            assertEquals(4_000L, editor.timeline.clips.single().startMs)
            assertEquals(7_400L, editor.timeline.clips.single().endMs)
        }
        compose.runOnUiThread { editor.changeQuickMode(false); detailed = true }
        waitForPreview(CompositionPlayer::class.java)
        compose.onNodeWithText("상세 편집").assertIsDisplayed()
        compose.onNodeWithText("확대 1배").assertIsDisplayed()
        compose.onNodeWithTag("ui04a-selected-clip").assertExists()
        compose.onNodeWithTag("editor-playback-time").assertExists()
        compose.onNodeWithTag("editor-preview-overlay-play").assertIsDisplayed()
        listOf("trim", "split", "delete", "move", "mute").forEach { action ->
            compose.onNodeWithTag("editor-tool-$action")
                .assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        capture("editor_design_detailed")
        awaitRenderedPalette(expectLight = false)
        capture("editor_design_detailed_dark")
        compose.runOnIdle { themeMode = QuickCutThemeMode.LIGHT }
        awaitRenderedPalette(expectLight = true)
        capture("editor_design_detailed_light")
        compose.runOnIdle { themeMode = QuickCutThemeMode.DARK }
        awaitRenderedPalette(expectLight = false)
        compose.runOnIdle {
            assertEquals(4_000L, editor.timeline.clips.single().startMs)
            assertEquals(7_400L, editor.timeline.clips.single().endMs)
        }
    }

    @Test fun narrowDetailedEditorShowsAllFiveToolsWithoutScrolling() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.runOnUiThread {
            editor.changeQuickMode(false)
            editor.importVideos(context, listOf(Uri.fromFile(source)))
        }
        compose.waitUntil(25_000L) { editor.page == QuickCutPage.EDITOR }
        compose.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 800.dp))
            ) {
                QuickCutTheme {
                    Box(Modifier.fillMaxSize().background(LocalCutPalette.current.background).safeDrawingPadding()) {
                        EditorScreen(editor, {}, {})
                    }
                }
            }
        }
        waitForPreview(CompositionPlayer::class.java)
        compose.onNodeWithText("상세 편집").assertIsDisplayed()
        compose.onNodeWithText("영상 저장").assertIsDisplayed()
        compose.onNodeWithText("타임라인").assertIsDisplayed()
        compose.onNodeWithTag("editor-preview-overlay-play").assertIsDisplayed()
        listOf("trim", "split", "delete", "move", "mute").forEach { action ->
            compose.onNodeWithTag("editor-tool-$action")
                .assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        capture("editor_design_detailed_narrow")
    }

    private fun showBatch(fontScale: Float) {
        compose.setContent {
            QuickCutTheme {
                Box(Modifier.fillMaxSize().background(LocalCutPalette.current.background).safeDrawingPadding()) {
                    DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) {
                        if (fontScale > 1f) {
                            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 800.dp))) {
                                BatchScreen(batch, {}, {}, { _, _, _ -> })
                            }
                        } else BatchScreen(batch, {}, {}, { _, _, _ -> })
                    }
                }
            }
        }
    }

    private fun waitForPreview(expectedPlayerType: Class<out Player>) {
        // A model change is not a recomposition barrier: discard the previous screen's view first.
        compose.waitForIdle()
        lateinit var player: Player
        compose.waitUntil(25_000L) {
            var ready = false
            compose.runOnUiThread {
                val candidate = previewView()?.player
                if (candidate != null && expectedPlayerType.isInstance(candidate) &&
                    candidate.playbackState == Player.STATE_READY) {
                    player = candidate
                    ready = true
                }
            }
            ready
        }
        val frameSeen = AtomicBoolean(false)
        val firstFrameReleaseNs = AtomicLong(C.TIME_UNSET)
        val frameListener = VideoFrameMetadataListener { _, releaseTimeNs, _, _ ->
            if (!frameSeen.get()) {
                firstFrameReleaseNs.set(releaseTimeNs)
                frameSeen.set(true)
            }
        }
        compose.runOnIdle {
            assertSame("Frame listener must observe the visible preview", player, previewView()?.player)
            when (val activePlayer = player) {
                is ExoPlayer -> activePlayer.setVideoFrameMetadataListener(frameListener)
                is CompositionPlayer -> activePlayer.setVideoFrameMetadataListener(frameListener)
                else -> error("Unsupported preview player")
            }
        }
        try {
            compose.onNodeWithContentDescription("재생").performClick()
            compose.waitUntil(5_000L) {
                compose.onAllNodesWithContentDescription("일시정지").fetchSemanticsNodes().size == 1
            }
            // Playing can precede video output. Wait cheaply for the next frame's display time,
            // then pause before expensive pixel copies can outlive this short fixture.
            compose.waitUntil(5_000L) {
                frameSeen.get() && firstFrameReleaseNs.get().let { releaseNs ->
                    releaseNs == C.TIME_UNSET || System.nanoTime() >= releaseNs
                }
            }
            compose.onNodeWithContentDescription("일시정지").performClick()
            compose.waitUntil(15_000L) { previewHasRenderedColor() }
            compose.runOnIdle {
                assertSame("Paused preview must retain the observed player", player, previewView()?.player)
                assertTrue("Pause must retain the prepared preview", player.playbackState == Player.STATE_READY)
                assertTrue("The preview must remain paused", !player.playWhenReady)
            }
            compose.waitForIdle()
        } finally {
            compose.runOnUiThread {
                when (val activePlayer = player) {
                    is ExoPlayer -> activePlayer.clearVideoFrameMetadataListener(frameListener)
                    // CompositionPlayer has no clear API and its setter requires a non-null listener.
                    is CompositionPlayer -> activePlayer.setVideoFrameMetadataListener { _, _, _, _ -> }
                    else -> Unit
                }
            }
        }
    }

    private fun previewView(): PlayerView? {
        fun find(view: View): PlayerView? {
            if (view is PlayerView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                find(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        return find(compose.activity.window.decorView)
    }

    private fun previewHasRenderedColor(): Boolean {
        var bounds: IntArray? = null
        compose.runOnUiThread {
            previewView()?.let { view ->
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                bounds = intArrayOf(location[0], location[1], view.width, view.height)
            }
        }
        val area = bounds ?: return false
        if (area[2] <= 0 || area[3] <= 0) return false
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return false
        return try {
            var colored = 0
            for (x in 3..7) for (y in 3..7) {
                val px = (area[0] + area[2] * x / 10).coerceIn(0, bitmap.width - 1)
                val py = (area[1] + area[3] * y / 10).coerceIn(0, bitmap.height - 1)
                val value = bitmap.getPixel(px, py)
                val channels = listOf(Color.red(value), Color.green(value), Color.blue(value))
                if (channels.max() - channels.min() > 35 && channels.max() > 50) colored++
            }
            colored >= 5
        } finally { bitmap.recycle() }
    }

    private fun awaitRenderedPalette(expectLight: Boolean) {
        // Inspect the actual Compose palette before the Android full-window
        // capture. Avoid repeated UiAutomation screenshots while decoding
        // video on API29: these previously exhausted the emulator connection.
        compose.waitForIdle()
        compose.onNodeWithTag("ui07a-editor-theme-host").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                if (expectLight) "light" else "dark",
            )
        )
    }

    private fun capture(name: String) {
        require(name.matches(Regex("editor_design_[a-z_]+")))
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Popup windows and platform surfaces settle after Compose's own idle state.
        instrumentation.uiAutomation.waitForIdle(300L, 5_000L)
        val directory = File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "design-review")
        check(directory.isDirectory || directory.mkdirs())
        val output = File(directory, "$name.png")
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        fun shell(command: String): String {
            val fd = instrumentation.uiAutomation.executeShellCommand(command)
            return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText().trim() }
        }
        require(output.absolutePath.matches(Regex("[A-Za-z0-9_./-]+")))
        shell("mkdir -p /data/local/tmp/quickcut-design-review")
        val destination = "/data/local/tmp/quickcut-design-review/$name.png"
        shell("cp ${output.absolutePath} $destination")
        val copied = shell("wc -c $destination").substringBefore(' ').toLongOrNull()
        assertTrue("Screenshot must survive instrumentation cleanup", output.length() > 0L && copied == output.length())
    }
}
