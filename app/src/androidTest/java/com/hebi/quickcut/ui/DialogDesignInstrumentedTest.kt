package com.hebi.quickcut.ui

import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.VideoClip
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hebi.quickcut.settings.QuickCutThemeMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.editor.OriginalAction
import com.hebi.quickcut.media.ExportAssessment
import com.hebi.quickcut.media.SaveDateMode
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DialogDesignInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun saveSettingsDialogHasAccessibleActions() {
        compose.setContent {
            QuickCutTheme {
                SaveOptionsDialog(OriginalAction.KEEP, {}, SaveDateMode.CURRENT, {},
                    true, {}, {})
            }
        }
        compose.onNodeWithText("저장 설정").assertIsDisplayed()
        compose.onNodeWithText("저장 정보").assertExists()
        compose.onNodeWithText("프로젝트(편집 내용) 보관과는 다른 작업입니다.", substring = true)
            .assertExists()
        compose.onNodeWithText("기기 갤러리에 저장").assertExists()
        compose.onNodeWithText("저장 시작").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("저장 정보").assertExists()
        compose.onNodeWithText("취소").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        capture("dialog_save_settings")
    }

    @Test
    fun destructiveOriginalActionDialogShowsWarning() {
        var theme by mutableStateOf(QuickCutThemeMode.LIGHT)
        compose.setContent {
            QuickCutTheme(modeOverride = theme) {
                OriginalActionEnableDialog(OriginalAction.DELETE, {}, {})
            }
        }
        compose.onNodeWithText("원본 자동 처리 활성화").assertIsDisplayed()
        compose.onNodeWithText("원본 영구 삭제").assertExists()
        compose.onNodeWithText("이 버튼은 처리 방식만 활성화합니다.", substring = true)
            .assertExists()
        compose.onNodeWithText("활성화").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        capture("dialog_original_delete")
        Ui07aVisualEvidence.capture("ui07a_light_original_delete.png")
        compose.runOnIdle { theme = QuickCutThemeMode.DARK }
        compose.onNodeWithText("원본 영구 삭제").assertExists()
        Ui07aVisualEvidence.capture("ui07a_dark_original_delete.png")
    }

    @Test
    fun exactExportDialogKeepsMainChoiceVisible() {
        compose.setContent {
            QuickCutTheme {
                ExportModeDialog(ExportAssessment(false, "키프레임 위치 확인"),
                    requested = EditTimeline(listOf(VideoClip(1, "content://video/1", 8_000L))),
                    retryingFastExport = false, canSave = true,
                    onAllowReencode = {}, onSuggestedCut = null, onDismiss = {})
            }
        }
        compose.onNodeWithText("선택한 구간 그대로 저장").assertExists()
        compose.onNodeWithText("내가 설정한 시작·끝 시간은 바뀌지 않습니다.", substring = true)
            .assertExists()
        compose.onNodeWithText("정확한 위치로 자동 저장")
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        capture("dialog_export_method")
    }

    @Test
    fun exportCancelDialogDistinguishesFinalizingState() {
        var theme by mutableStateOf(QuickCutThemeMode.LIGHT)
        compose.setContent {
            QuickCutTheme(modeOverride = theme) {
                ExportCancelDialog(canCancel = false, onCancel = {}, onDismiss = {})
            }
        }
        compose.onNodeWithText("계속 저장").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("저장 취소").assertIsNotEnabled()
        capture("dialog_export_finalizing")
        Ui07aVisualEvidence.capture("ui07a_light_export_cancel.png")
        compose.runOnIdle { theme = QuickCutThemeMode.DARK }
        compose.onNodeWithText("저장 취소").assertIsNotEnabled()
        Ui07aVisualEvidence.capture("ui07a_dark_export_cancel.png")
    }

    @Test
    fun diagnosticAndPrivacyDialogsShowScrolledText() {
        var showTaskError by mutableStateOf(false)
        var theme by mutableStateOf(QuickCutThemeMode.LIGHT)
        compose.setContent {
            QuickCutTheme(modeOverride = theme) {
                if (showTaskError) {
                    TaskErrorDialog(
                        message = "원본 영상의 접근 권한을 확인해 주세요.",
                        onDismiss = {},
                    )
                } else {
                    PrivacyPolicyButton()
                }
            }
        }
        compose.onNodeWithText("개인정보처리방침").performClick()
        compose.onNodeWithText("닫기").assertIsDisplayed()
        capture("dialog_privacy_policy")
        compose.runOnIdle { showTaskError = true }
        compose.onNodeWithText("작업 오류").assertIsDisplayed()
        compose.onNodeWithText("오류 내용").assertExists()
        compose.onNodeWithText("확인").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        capture("dialog_task_error")
        Ui07aVisualEvidence.capture("ui07a_light_error_dialog.png")
        compose.runOnIdle { theme = QuickCutThemeMode.DARK }
        compose.onNodeWithText("작업 오류").assertIsDisplayed()
        Ui07aVisualEvidence.capture("ui07a_dark_error_dialog.png")
    }

    @Test
    fun exportCancelDialogCanStopUnfinishedOutput() {
        compose.setContent {
            QuickCutTheme { ExportCancelDialog(canCancel = true, onCancel = {}, onDismiss = {}) }
        }
        compose.onNodeWithText("저장 취소").assertIsDisplayed()
        capture("dialog_export_cancel")
    }

    @Test
    fun previousEditRecoveryDialogOffersReconnect() {
        var showPreviewRecovery by mutableStateOf(false)
        compose.setContent {
            QuickCutTheme {
                if (showPreviewRecovery) {
                    PreviewRecoveryNotice(
                        message = "재생할 수 없는 영상 프레임입니다.",
                        onRetry = {},
                    )
                } else {
                    RestoreRecoveryDialog(
                        notice = "원본 영상 접근을 확인해 주세요.",
                        canReconnect = true, onRetry = {}, onReconnect = {}, onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("원본 영상 다시 연결").assertIsDisplayed()
        compose.onNodeWithText("복원 방법").assertExists()
        capture("dialog_edit_recovery")
        compose.runOnIdle { showPreviewRecovery = true }
        compose.onNodeWithText("미리보기 확인 필요").assertIsDisplayed()
        compose.onNodeWithText("미리보기 다시 시도").assertIsDisplayed()
        capture("ui06a_preview_recovery")
    }

    @Test
    fun diagnosticRecordDialogIsReadable() {
        compose.setContent {
            QuickCutTheme { ExportDiagnosticButton() }
        }
        compose.onNodeWithText("최근 작업 진단").performClick()
        compose.onNodeWithText("편집·저장 진단 기록").assertIsDisplayed()
        capture("dialog_diagnostics")
    }

    @Test
    fun licenseDialogKeepsListAndCloseVisible() {
        compose.setContent {
            QuickCutTheme { OpenSourceLicensesDialog(onDismiss = {}) }
        }
        compose.onNodeWithText("오픈소스 라이선스").assertIsDisplayed()
        compose.onNodeWithText("닫기").assertIsDisplayed()
        capture("dialog_licenses")
    }

    @Test
    fun saveDialogAt200PercentKeepsSaveAndCancelAccessible() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                QuickCutTheme {
                    SaveOptionsDialog(OriginalAction.KEEP, {}, SaveDateMode.CURRENT, {},
                        true, {}, {})
                }
            }
        }
        compose.onNodeWithText("저장 시작").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("취소").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        capture("dialog_save_large_font")
    }

    @Test
    fun exportInspectionAt200PercentKeepsProgressAndCancelVisible() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                QuickCutTheme { ExportInspectionDialog(progress = 37, onCancel = {}) }
            }
        }
        compose.onNodeWithText("원본 분석 37%", substring = true).assertIsDisplayed()
        compose.onNodeWithText("분석 취소").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        capture("dialog_export_analysis_large_font")
    }

    @Test
    fun longDialogHeadingRemainsCompleteWithLargeFont() {
        val title = "영상 저장을 취소할까요?"
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.6f)) {
                QuickCutTheme {
                    Box(Modifier.width(236.dp)) { QuickCutDialogHeading(title) }
                }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(title, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                assertTrue("Title layout should be available", action(layouts))
            }
        assertTrue("Title should have text layout", layouts.isNotEmpty())
        layouts.forEach { layout ->
            assertTrue("Dialog title should not truncate", !layout.multiParagraph.didExceedMaxLines)
            assertEquals("Dialog title should keep all characters", title.length,
                layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        }
    }

    private fun capture(name: String) {
        require(name.matches(Regex("(dialog|ui06a)_[a-z_]+")))
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.waitForIdle(300L, 5_000L)
        val directory = File(
            checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)),
            "design-review",
        )
        check(directory.isDirectory || directory.mkdirs())
        val screenshot = File(directory, "$name.png")
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        screenshot.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()

        val destination = "/data/local/tmp/quickcut-design-review/$name.png"
        fun shell(command: String): String {
            val fd = instrumentation.uiAutomation.executeShellCommand(command)
            return ParcelFileDescriptor.AutoCloseInputStream(fd)
                .bufferedReader().use { it.readText().trim() }
        }
        shell("mkdir -p /data/local/tmp/quickcut-design-review")
        shell("cp ${screenshot.absolutePath} $destination")
        val size = shell("wc -c $destination").substringBefore(' ').toLongOrNull()
        assertTrue("Dialog screenshot must be retained", screenshot.length() > 0L &&
            size == screenshot.length())
    }
}
