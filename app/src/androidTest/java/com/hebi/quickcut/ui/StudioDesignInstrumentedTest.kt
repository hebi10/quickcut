package com.hebi.quickcut.ui

import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.media.SaveDateMode
import com.hebi.quickcut.settings.QuickCutThemeMode
import com.hebi.quickcut.settings.QuickTrimSettings
import com.hebi.quickcut.update.ProductionUpdate
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class StudioDesignInstrumentedTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test fun smallPhoneHomeAndTabsStayAccessible() {
        val events = mutableListOf<String>()
        val delayed = CompletableDeferred<ProductionUpdate>()
        val lookups = AtomicInteger()
        showHome(320, 640, 1f, canRestore = true, events = events) {
            if (lookups.incrementAndGet() == 1) delayed.await() else ProductionUpdate.Available("0.4.23")
        }
        composeRule.waitUntil(10_000L) { lookups.get() == 1 }
        composeRule.onNodeWithText("빠른 자르기 시작").assertIsDisplayed()
        composeRule.onNodeWithText("이전 편집 이어서 진행").assertIsDisplayed()
        composeRule.onNodeWithText("전체 보기 >").assertIsDisplayed()
        composeRule.onNodeWithText("도구").performClick()
        delayed.complete(ProductionUpdate.Available("0.4.23"))
        composeRule.onNodeWithText("나중에").assertDoesNotExist()
        composeRule.onNodeWithText("편집 도구").assertIsDisplayed()
        listOf("빠른 자르기", "상세 편집", "일괄 편집", "여러 구간 추출").forEach { label ->
            composeRule.onNode(hasText(label) and hasClickAction())
                .performScrollTo().assertIsDisplayed().performClick()
        }
        composeRule.onNodeWithText("영상 갤러리")
            .performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText("설정").performClick()
        composeRule.onNodeWithText("마지막 사용 설정").assertExists()
        composeRule.onNodeWithText("설정 변경")
            .performScrollTo().assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals(
                listOf("quick", "detailed", "batch", "segments", "gallery", "preferences"),
                events,
            )
        }
        composeRule.onNodeWithText("홈").performClick()
        composeRule.waitUntil(10_000L) { lookups.get() >= 2 }
        composeRule.waitUntil(10_000L) {
            composeRule.onAllNodesWithText("새 버전이 있습니다").fetchSemanticsNodes().size == 1
        }
        composeRule.onNodeWithText("새 버전이 있습니다").assertIsDisplayed()
        composeRule.onNodeWithText("0.4.23", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Google Play에서 확인").assertIsDisplayed().assertIsEnabled()
        captureIfRequested("update-notice.png")
        composeRule.onNodeWithText("나중에").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("도구").performClick()
        composeRule.onNodeWithText("홈").performClick()
        composeRule.onNodeWithText("새 버전이 있습니다").assertDoesNotExist()
        composeRule.onNodeWithText("빠른 자르기 시작").assertIsEnabled()
        composeRule.runOnIdle { assertEquals(2, lookups.get()) }
    }

    @Test fun largeFontOnSmallPhoneCanReachSettings() {
        val checks = AtomicInteger()
        val launches = mutableListOf<Intent>()
        showHome(320, 720, 2f, canRestore = false, launches = launches) {
            when (checks.incrementAndGet()) {
                1, 2 -> ProductionUpdate.Current
                3 -> ProductionUpdate.Unavailable
                else -> ProductionUpdate.Available("0.4.23")
            }
        }
        composeRule.waitUntil(10_000L) { checks.get() == 1 }
        composeRule.onNodeWithText("새 버전이 있습니다").assertDoesNotExist()
        composeRule.onNodeWithText("설정").performClick()
        composeRule.onNodeWithText("마지막 사용 설정").assertExists()
        composeRule.onNodeWithText("설정 변경")
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
        val auto = composeRule.onNodeWithText("새 버전 자동 확인")
        auto.performScrollTo().assertIsDisplayed().assertIsEnabled().assertIsOn().performClick()
        try {
            auto.assertIsOff()
            composeRule.onNodeWithText("홈").performClick()
            composeRule.onNodeWithText("설정").performClick()
            auto.performScrollTo().assertIsOff()
            captureIfRequested("update-settings-large.png")
            val app = composeRule.activity
            @Suppress("DEPRECATION")
            val build = app.packageManager.getPackageInfo(app.packageName, 0)
            composeRule.onNodeWithText("현재 버전 ${build.versionName} (${build.longVersionCode})")
                .performScrollTo().assertIsDisplayed()
            val manual = composeRule.onNodeWithText("정식 버전 확인")
            manual.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            composeRule.onNodeWithText("더 높은 정식 버전이 없습니다.").performScrollTo().assertIsDisplayed()
            manual.performScrollTo().performClick()
            composeRule.onNodeWithText("정식 버전을 확인할 수 없어요.").performScrollTo().assertIsDisplayed()
            manual.performScrollTo().performClick()
            composeRule.onNodeWithText("새 정식 버전은 0.4.23입니다.").performScrollTo().assertIsDisplayed()
            captureIfRequested("update-manual-large.png")
            composeRule.onNodeWithText("Google Play에서 업데이트 확인")
                .performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            composeRule.runOnIdle {
                assertEquals(4, checks.get())
                assertEquals("market://details?id=com.hebi.quickcut", launches.single().dataString)
            }
        } finally {
            auto.performScrollTo().performClick().assertIsOn()
        }
    }

    @Test fun expandedFoldCanOpenEveryEditorMode() {
        val events = mutableListOf<String>()
        val launches = mutableListOf<Intent>()
        showHome(840, 720, 1f, canRestore = false, events = events, launches = launches) {
            ProductionUpdate.Available("0.4.23")
        }
        composeRule.waitUntil(10_000L) {
            composeRule.onAllNodesWithText("Google Play에서 확인").fetchSemanticsNodes().size == 1
        }
        composeRule.onNodeWithText("Google Play에서 확인").performClick()
        composeRule.runOnIdle {
            val launch = launches.single()
            assertEquals(Intent.ACTION_VIEW, launch.action)
            assertEquals("com.android.vending", launch.`package`)
            assertEquals("market://details?id=com.hebi.quickcut", launch.dataString)
        }
        composeRule.onNodeWithText("도구").performClick()
        composeRule.onNodeWithText("홈").performClick()
        composeRule.onNodeWithText("새 버전이 있습니다").assertDoesNotExist()
        composeRule.onNodeWithText("도구").performClick()
        listOf("빠른 자르기", "일괄 편집", "상세 편집").forEach { label ->
            composeRule.onNode(hasText(label) and hasClickAction())
                .performScrollTo().assertIsDisplayed().performClick()
        }
        composeRule.runOnIdle {
            assertEquals(listOf("quick", "batch", "detailed"), events)
        }
    }

    private fun captureIfRequested(name: String) {
        val arguments = InstrumentationRegistry.getArguments()
        if (arguments.getString("captureUpdateNotice") != "true") return
        val output = File(checkNotNull(arguments.getString("additionalTestOutputDir")))
        check(output.isDirectory || output.mkdirs())
        composeRule.waitForIdle()
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            File(output, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun showHome(
        width: Int, height: Int, fontScale: Float, canRestore: Boolean,
        events: MutableList<String> = mutableListOf(),
        launches: MutableList<Intent>? = null,
        checkForUpdate: (suspend () -> ProductionUpdate)? = null,
    ) {
        composeRule.setContent {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(width.dp, height.dp))) {
                    DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) {
                        QuickCutTheme(modeOverride = QuickCutThemeMode.LIGHT) {
                            Box(Modifier.fillMaxSize().background(LocalCutPalette.current.background)) {
                                val host = LocalContext.current
                                val context = androidx.compose.runtime.remember(host, launches) {
                                    if (launches == null) host else object : ContextWrapper(host) {
                                        override fun startActivity(intent: Intent) { launches.add(intent) }
                                    }
                                }
                                CompositionLocalProvider(LocalContext provides context) {
                                    StudioStartScreen(
                                        onQuick = { events += "quick" },
                                        onSelect = { events += "detailed" },
                                        onBatch = { events += "batch" },
                                        onExtraction = { events += "segments" },
                                        onGallery = { events += "gallery" },
                                        canRestore = canRestore,
                                        onRestore = { events += "restore" },
                                        quickSettings = QuickTrimSettings(4_000L, 1_500L, true),
                                        dateMode = SaveDateMode.ORIGINAL,
                                        onPreferences = { events += "preferences" },
                                        onLicenses = { events += "licenses" },
                                        checkForUpdate = checkForUpdate,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
