package com.hebi.quickcut.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hebi.quickcut.settings.QuickCutThemeMode
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.editor.AudioAdjustment
import com.hebi.quickcut.editor.VideoClip
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class Stage17AudioScreensInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var input: File

    @Before fun setupFixture() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        input = File(instrumentation.targetContext.cacheDir, "stage17_audio_ui_source.mp4")
        instrumentation.context.assets.open("quickcut_keyframes.mp4").use { src ->
            input.outputStream().use { output -> src.copyTo(output) }
        }
    }

    @After fun cleanupFixture() {
        input.delete()
    }

    @Test fun defaultFadeAndMutedAudioStatesProduceActualAndroidScreens() {
        val uri = Uri.fromFile(input).toString()
        // This 8 s AAC tone spans more than 300 decode buffers. Its tail is not silent.
        val measured = kotlinx.coroutines.runBlocking {
            com.hebi.quickcut.media.AudioWaveformReader.read(
                InstrumentationRegistry.getInstrumentation().targetContext, Uri.fromFile(input),
                0L, 8_000L, bars = 96,
            )
        }
        val peaks = requireNotNull(measured).peaks
        check(peaks.size == 96 && peaks.takeLast(6).all { it > 0.01f }) {
            "The final half-second of the reference tone must be represented"
        }
        var clip by mutableStateOf(VideoClip(1, uri, 8_000, hasAudio = true))
        var applied: Pair<AudioAdjustment, Boolean>? = null
        var theme by mutableStateOf(QuickCutThemeMode.LIGHT)
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 640.dp))) {
                QuickCutTheme(modeOverride = theme) {
                    Ui07aAppSafeSurface {
                        AudioEditorScreen(clip = clip, onApply = { settings, muted ->
                            applied = settings to muted
                        }, onCancel = {})
                    }
                }
            }
        }
        compose.waitUntil(15_000L) {
            compose.onAllNodesWithTag("audio-waveform").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("audio-waveform-range").performScrollTo().assertIsDisplayed()
            .assertTextContains("00:08.0", substring = true)
        compose.onNodeWithText("원본 음량 · 100%").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ui05a-audio-summary").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("audio-apply").assertIsDisplayed()
        capture("stage17_audio_default.png")

        compose.runOnIdle {
            clip = clip.copy(id = 2L, audio = AudioAdjustment(45, 1_000, 1_000))
        }
        compose.waitForIdle()
        assertTextVisibleAfterScroll("원본 음량 · 45%")
        compose.onNodeWithTag("ui05a-audio-summary").performScrollTo().assertIsDisplayed()
        assertTextVisibleAfterScroll("페이드 인 · 00:01.0")
        compose.onNodeWithTag("audio-fade-toggle").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("audio-fade-in").assertIsEnabled()
        compose.onNodeWithTag("audio-apply").assertIsDisplayed()
        capture("stage17_audio_fades.png")
        Ui07aVisualEvidence.capture("ui07a_light_audio.png")
        compose.runOnIdle { theme = QuickCutThemeMode.DARK }
        compose.onNodeWithTag("ui05a-audio-summary").performScrollTo().assertIsDisplayed()
        Ui07aVisualEvidence.capture("ui07a_dark_audio.png")

        compose.runOnIdle {
            clip = clip.copy(id = 3L, muted = true)
        }
        compose.waitForIdle()
        assertTextVisibleAfterScroll(
            "현재 클립이 음소거 상태입니다. 스위치를 끄면 소리 조절을 다시 사용할 수 있습니다."
        )
        compose.onNodeWithTag("audio-volume").assertIsNotEnabled()
        compose.onNodeWithTag("audio-mute-toggle").assertIsEnabled()
        compose.onNodeWithTag("audio-current-volume").assertTextContains("음소거", substring = true)
        capture("stage17_audio_muted.png")
        compose.onNodeWithTag("audio-mute-toggle").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("audio-volume").performScrollTo().assertIsEnabled()
        compose.onNodeWithTag("audio-apply").assertIsEnabled()
        compose.onNodeWithTag("audio-previous-volume").assertTextContains("음소거", substring = true)
        compose.onNodeWithTag("audio-current-volume").assertTextContains("45%", substring = true)
        compose.onNodeWithTag("audio-reset").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("audio-current-volume").assertTextContains("100%", substring = true)
        compose.onNodeWithTag("audio-previous-fade-in").assertTextContains("00:01.0", substring = true)
        compose.onNodeWithTag("audio-current-fade-in").assertTextContains("00:00.0", substring = true)
        compose.onNodeWithTag("audio-current-fade-out").assertTextContains("00:00.0", substring = true)
        compose.onNodeWithTag("audio-apply").performClick()
        compose.runOnIdle {
            check(applied == (AudioAdjustment.DEFAULT to false))
            clip = VideoClip(4, uri, 8_000, hasAudio = false)
        }
        compose.onNodeWithTag("audio-no-track").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("audio-mute-toggle").assertIsNotEnabled()
        compose.onNodeWithTag("audio-play-preview").assertIsNotEnabled()
        compose.onNodeWithTag("audio-apply").assertIsNotEnabled()
    }

    @Test fun tabletLargeFontCanStillReachPinnedApplyButton() {
        val uri = Uri.fromFile(input).toString()
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(860.dp, 640.dp))) {
                DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(1.6f)) {
                    QuickCutTheme {
                        Ui07aAppSafeSurface {
                            AudioEditorScreen(
                                VideoClip(1, uri, 8_000, hasAudio = true),
                                onApply = { _, _ -> }, onCancel = {},
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("audio-apply").assertIsDisplayed()
        capture("stage17_audio_largefont.png")
    }

    private fun assertTextVisibleAfterScroll(text: String) {
        // Scroll and check visibility together while the layout is settling.
        compose.waitUntil(10_000L) {
            try {
                compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
                true
            } catch (_: AssertionError) {
                false
            }
        }
    }

    private fun capture(name: String) {
        check(name in setOf(
            "stage17_audio_default.png", "stage17_audio_fades.png",
            "stage17_audio_muted.png", "stage17_audio_largefont.png",
        ))
        compose.waitForIdle()
        val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "design-review")
        check(folder.isDirectory || folder.mkdirs())
        val screen = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            ?: error("Android 화면 캡처 실패")
        try {
            File(folder, name).outputStream().use {
                check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            screen.recycle()
        }
        check(File(folder, name).length() > 0L)
    }
}
