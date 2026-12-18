package com.hebi.quickcut.batch

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.media.SaveDateMode
import com.hebi.quickcut.ui.QuickCutTheme
import java.io.File
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test

class BatchRecoveryUiInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var model: BatchViewModel? = null
    private lateinit var oldDraft: com.hebi.quickcut.settings.BatchDraftSettings
    private lateinit var oldDate: SaveDateMode

    @Before fun captureSettings() {
        com.hebi.quickcut.settings.QuickCutSettings(context).let {
            oldDraft = it.loadBatch(); oldDate = it.loadSaveDate()
        }
    }

    @After fun clear() {
        compose.runOnIdle { model?.let { ViewModelStore().apply { put("test", it) }.clear() } }
        BatchSessionStore(context).clear()
        com.hebi.quickcut.settings.QuickCutSettings(context).apply {
            saveBatch(oldDraft); saveSaveDate(oldDate)
        }
    }

    @Test fun emptyCorruptJournalShowsPersistentRecoveryActionAndBlocksStart() {
        BatchSessionStore(context).clear()
        val file = File(context.filesDir, "quickcut_batch_session_v1.json").apply { writeText("{truncated") }
        val vm = compose.runOnIdle { BatchViewModel(context.applicationContext as Application) }.also { model = it }
        compose.runOnIdle { vm.clearNotification() }
        show(vm)
        compose.onNodeWithTag("batch-recovery-retry").assertExists().performClick()
        compose.waitUntil(10_000L) { !vm.isRecovering }
        compose.runOnIdle {
            check(vm.hasUnresolvedRecovery)
            check(file.readText() == "{truncated")
            vm.clearNotification()
        }
        compose.onNodeWithText("일괄 저장").assertIsNotEnabled()
        compose.onNodeWithTag("journal-archive-request").performScrollTo().performClick()
        compose.onNodeWithTag("journal-archive-cancel").performClick()
        compose.runOnIdle {
            check(vm.hasUnresolvedRecovery)
            check(file.readText() == "{truncated")
        }
        val before = context.filesDir.list().orEmpty().toSet()
        compose.onNodeWithTag("journal-archive-request").performScrollTo().performClick()
        compose.onNodeWithTag("journal-archive-confirm").performClick()
        compose.waitUntil(10_000L) { !vm.isRecovering && !vm.hasUnresolvedRecovery }
        val archive = context.filesDir.listFiles().orEmpty().single {
            it.name !in before && it.name.startsWith(file.name + ".damaged-")
        }
        try {
            check(archive.readText() == "{truncated")
            check(vm.files.isEmpty() && vm.originalCandidates.isEmpty())
            check(!file.exists())
        } finally { archive.delete() }
        compose.runOnIdle { vm.clearNotification() }
        compose.onNodeWithTag("batch-recovery-retry").assertDoesNotExist()
        checkUnavailableSourceAfterImport(vm)
    }

    private fun checkUnavailableSourceAfterImport(vm: BatchViewModel) {
        val source = File.createTempFile("batch_review_input_", ".mp4", context.cacheDir)
        val moved = File(source.parentFile, source.name + ".moved")
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("quickcut_fixture.mp4").use { input ->
                source.outputStream().use { output -> input.copyTo(output) }
            }
            compose.runOnIdle {
                vm.draftName = "원본 다시 확인"
                vm.draftMode = BatchClipMode.KEEP_FIRST
                vm.draftLeadingSeconds = "1"
                vm.saveDateMode = SaveDateMode.CURRENT
                vm.addVideos(context, listOf(Uri.fromFile(source)))
            }
            compose.waitUntil(30_000L) { !vm.isImporting && vm.files.size == 1 }
            compose.runOnIdle { check(vm.files.single().durationMs > 0) }
            compose.onNodeWithTag("batch-thumbnail-0").performScrollTo().assertIsDisplayed()
            compose.waitUntil(10_000L) {
                compose.onAllNodesWithTag("clip-thumbnail-frame", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("batch-thumbnail-overflow").assertDoesNotExist()
            compose.onNodeWithTag("batch-open-list").performScrollTo().performClick()
            compose.onNodeWithTag("ui04b-batch-file-header").assertIsDisplayed()
            compose.onNodeWithText(vm.files.single().displayName).assertIsDisplayed()
            compose.runOnIdle { vm.draftLeadingSeconds = "7200" }
            compose.onNodeWithTag("batch-save-summary").assertTextContains("예상 저장 0개", substring = true)
            compose.onNodeWithTag("batch-save").assertTextContains("제외 사유 확인")
            compose.onNodeWithTag("batch-save-summary").assertTextContains("제외 1개", substring = true)
            compose.runOnIdle { vm.draftLeadingSeconds = "1" }
            check(source.renameTo(moved))
            compose.onNodeWithText("일괄 저장").performScrollTo().performClick()
            compose.waitUntil(30_000L) {
                compose.onAllNodesWithTag("batch-review-dialog").fetchSemanticsNodes().isNotEmpty()
            }
            val uri = vm.files.single().uri
            val list = compose.onNodeWithTag("batch-review-list")
            compose.onNodeWithText("저장 전 확인").assertIsDisplayed()
            compose.onNodeWithTag("batch-review-$uri-details").assertDoesNotExist()
            compose.onNodeWithTag("batch-review-submit").assertTextContains("모두 제외하고 마치기")
            compose.onNodeWithText("지금 저장할 수 있는 영상이 없어요.").assertIsDisplayed()
            val reason = "설정으로 돌아가 목록에서 해당 항목을 뺀 뒤 같은 원본을 다시 선택해 주세요."
            compose.onNodeWithText(reason, substring = true).assertIsDisplayed()
            list.performScrollToNode(hasTestTag("batch-review-methods"))
            compose.onNodeWithTag("batch-review-methods").performClick()
            list.performScrollToNode(hasTestTag("batch-review-method-exact"))
            compose.onNodeWithTag("batch-review-method-exact").assertIsNotEnabled()
            compose.runOnIdle { check(vm.files.single().savedOutputUri == null) }
            check(moved.exists())
        } finally {
            source.delete()
            moved.delete()
        }
    }

    @Test fun fileDiagnosticLinkRetainsOperationTargetWhenRecentHistoryIsMissing() {
        val id = java.util.UUID.randomUUID().toString()
        BatchSessionStore(context).save(BatchSessionSnapshot(listOf(BatchFile(
            "content://missing/source/1", "진단 연결 검사", status = BatchFileStatus.FAILED,
            diagnosticId = id)), null, SaveDateMode.CURRENT, BatchRunState.FINISHED))
        val vm = compose.runOnIdle { BatchViewModel(context.applicationContext as Application) }.also { model = it }
        compose.waitUntil(10_000L) { !vm.isRecovering }
        compose.runOnIdle { vm.clearNotification() }
        show(vm)
        compose.onNodeWithTag("batch-file-list").performScrollToNode(hasText("저장 진단"))
        compose.onNodeWithText("저장 진단").performClick()
        compose.onNodeWithText("진단 기록 없음").assertExists()
        compose.onNodeWithText(
            "이 작업의 진단은 보관 개수를 넘었거나 기록을 읽을 수 없어 표시할 수 없습니다.",
            substring = true,
            useUnmergedTree = true,
        ).assertExists()
    }

    private fun show(vm: BatchViewModel) {
        compose.setContent { QuickCutTheme { BatchScreen(vm, {}, {}, { _, _, _ -> }) } }
    }
}
