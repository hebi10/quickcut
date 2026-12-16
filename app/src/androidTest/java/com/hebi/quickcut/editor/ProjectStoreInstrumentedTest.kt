package com.hebi.quickcut.editor

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import com.hebi.quickcut.media.MediaReader
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProjectStoreInstrumentedTest {
    @Test fun deletingOneSavedProjectPreservesAnotherProjectAndItsTimeline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ProjectStore(context)
        val firstSource = VideoClip(
            id = System.nanoTime(),
            uri = "content://com.hebi.quickcut/first-project-test",
            sourceDurationMs = 6_000L,
        )
        val secondSource = VideoClip(
            id = firstSource.id + 1L,
            uri = "content://com.hebi.quickcut/second-project-test",
            sourceDurationMs = 7_000L,
        )
        val first = store.save(
            EditorSessionSnapshot(EditTimeline(listOf(firstSource)), firstSource.id, 500L, true),
            "첫 번째 프로젝트",
        )
        val second = store.save(
            EditorSessionSnapshot(EditTimeline(listOf(secondSource)), secondSource.id, 750L, false),
            "두 번째 프로젝트",
        )
        try {
            store.delete(first.id)
            assertNull(store.load(first.id))
            val remaining = checkNotNull(store.load(second.id))
            assertEquals(secondSource.uri, remaining.timeline.clips.single().uri)
            assertEquals(750L, remaining.playPositionMs)
            assertNotNull(store.list().firstOrNull { it.id == second.id })
        } finally {
            store.delete(first.id)
            store.delete(second.id)
        }
    }

    @Test fun namedProjectsPersistAndDeleteWithoutTouchingOtherSessions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val projects = ProjectStore(context)
        val source = VideoClip(
            id = System.nanoTime(),
            uri = "content://com.hebi.quickcut/project-test-unique",
            sourceDurationMs = 4_000L,
        )
        val snapshot = EditorSessionSnapshot(
            timeline = EditTimeline(listOf(source)),
            selectedId = source.id,
            playPositionMs = 500L,
            quickMode = true,
        )
        val name = "프로젝트 테스트 ${System.nanoTime()}"
        val created = projects.save(snapshot, name)
        try {
            assertNotNull(projects.list().firstOrNull { it.id == created.id })
            projects.setActiveId(created.id)
            assertEquals(created.id, ProjectStore(context).activeId())
            assertEquals(snapshot, projects.load(created.id))
            assertEquals(snapshot.timeline.totalDurationMs,
                checkNotNull(ProjectStore(context).list().first { it.id == created.id }.durationMs))
            val updated = projects.save(snapshot.copy(playPositionMs = 700L), "수정됨", created.id)
            assertEquals(created.id, updated.id)
            assertEquals(700L, projects.load(created.id)?.playPositionMs)
        } finally {
            projects.delete(created.id)
        }
        assertFalse(projects.list().any { it.id == created.id })
        assertNull(projects.load(created.id))
        assertNull(projects.activeId())
        verifyCorruptIndexCannotHideOrReplaceExistingProject(context)
        verifyCorruptNamedProjectCannotBeOverwritten(context)
        verifyFailedIndexWritePreservesPreviousSnapshot(context)
        verifyFailedProjectRetryIsIsolated(context)
    }

    private fun verifyFailedProjectRetryIsIsolated(context: Context) = runBlocking {
        val projects = ProjectStore(context)
        val sessions = EditorSessionStore(context)
        val exports = SingleExportStore(context)
        val before = sessions.load()
        val active = projects.activeId()
        val beforeExport = exports.load()
        val fixture = File.createTempFile("recovery", ".mp4", context.cacheDir)
        val models = ViewModelStore()
        val created = mutableListOf<String>()
        suspend fun waitForImport(model: EditorViewModel) = withTimeout(25_000L) {
            while (withContext(Dispatchers.Main) { model.page == QuickCutPage.IMPORTING }) delay(40L)
        }
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("quickcut_keyframes.mp4").use { input ->
                fixture.outputStream().use { input.copyTo(it) }
            }
            val uri = Uri.fromFile(fixture)
            val meta = MediaReader.metadata(context, uri)
            val clip = VideoClip(42L, uri.toString(), meta.durationMs, hasAudio = meta.hasAudio)
            val b = EditorSessionSnapshot(EditTimeline(listOf(clip)), 42L, 300L, true)
            val a = b.copy(timeline = EditTimeline(listOf(clip.copy(uri = "content://missing/a", muted = true))))
            exports.clear()
            val id = projects.save(a, "Missing A").id.also { created.add(it) }
            projects.setActiveId(id) // Legacy installs may have a stale selection unrelated to the draft.
            sessions.save(b)
            val app = context.applicationContext as Application
            val model = withContext(Dispatchers.Main) {
                EditorViewModel(app).also {
                    models.put("first", it)
                    val videos = PickerOpenRequest.Videos(listOf(uri))
                    it.requestOpenFromPicker(context, videos)
                    assertEquals(QuickCutPage.PICKER, it.page)
                    assertEquals(videos, it.pendingDraftReplacement)
                    it.dismissDraftReplacement()
                    assertNull(it.pendingDraftReplacement)
                    assertEquals(b, sessions.load())
                    val project = PickerOpenRequest.Project(id)
                    it.requestOpenFromPicker(context, project)
                    assertEquals(project, it.pendingDraftReplacement)
                    it.confirmDraftReplacement(context, videos)
                    assertEquals(QuickCutPage.PICKER, it.page)
                    it.confirmDraftReplacement(context, project)
                    assertNull(it.pendingDraftReplacement)
                }
            }
            waitForImport(model)
            assertTrue(model.hasSourceReconnect)
            assertNull(model.activeProjectId)
            withContext(Dispatchers.Main) { model.retryRestore(context) }
            waitForImport(model)
            assertEquals(QuickCutPage.PICKER, model.page)
            assertTrue(model.hasSourceReconnect)
            assertEquals(b, sessions.load())
            withContext(Dispatchers.Main) {
                model.dismissRestoreNotice()
                model.restoreSavedSession(context)
            }
            waitForImport(model)
            assertEquals(QuickCutPage.EDITOR, model.page)
            assertNull(model.activeProjectId)
            val other = withContext(Dispatchers.Main) {
                assertNull(model.saveCurrentProject("B"))
                model.saveSessionOnStop()
                checkNotNull(model.activeProjectId)
            }
            assertTrue(id != other)
            created.add(other)
            assertEquals(a, projects.load(id))
            assertEquals(other, sessions.load()?.projectId)
            val restarted = withContext(Dispatchers.Main) {
                EditorViewModel(app).also {
                    models.put("restarted", it)
                    // B now has a matching named copy, so opening A needs no replacement prompt.
                    it.requestOpenFromPicker(context, PickerOpenRequest.Project(id))
                    assertNull(it.pendingDraftReplacement)
                }
            }
            waitForImport(restarted)
            withContext(Dispatchers.Main) { restarted.reconnectSavedSource(context, uri) }
            waitForImport(restarted)
            assertEquals(id, restarted.activeProjectId)
            assertTrue(checkNotNull(projects.load(id)).timeline.clips.single().muted)
            assertFalse(checkNotNull(projects.load(other)).timeline.clips.single().muted)
            withContext(Dispatchers.Main) {
                val caption = TextLayer(1L, "자막", 500L, 900L)
                restarted.applyTextLayers(clip.id, listOf(caption))
                val beforeTrim = restarted.timeline
                restarted.beginTrim()
                restarted.trimSelected(0L, 300L)
                assertTrue(restarted.selectedClip!!.textLayers.isEmpty())
                restarted.trimSelected(0L, 1_000L)
                restarted.finishTrim()
                assertEquals(listOf(caption), restarted.selectedClip!!.textLayers)
                assertEquals(1_000L, restarted.selectedClip!!.endMs)
                restarted.undo()
                assertEquals(beforeTrim, restarted.timeline)
            }
        } finally {
            withContext(Dispatchers.Main) { models.clear() }
            created.forEach { projects.delete(it) }
            projects.setActiveId(active)
            before?.let(sessions::save) ?: sessions.clear()
            beforeExport?.let(exports::save) ?: exports.clear()
            fixture.delete()
        }
    }

    private fun verifyCorruptIndexCannotHideOrReplaceExistingProject(context: Context) {
        val preferencesName = "quickcut_index_guard_test_" + System.nanoTime()
        val preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        val store = ProjectStore(context, preferencesName)
        val clip = VideoClip(1L, "content://fixture/index-guard", 3_000L)
        val snapshot = EditorSessionSnapshot(EditTimeline(listOf(clip)), clip.id, 0L, false)
        val project = store.save(snapshot, "기록 보호 확인")
        val originalIndex = checkNotNull(preferences.getString("index", null))
        try {
            assertTrue(preferences.edit().putString("index", "{broken").commit())
            assertThrows(ProjectIndexReadException::class.java) { store.list() }
            assertThrows(ProjectIndexReadException::class.java) { store.save(snapshot, "덮어쓰기 차단") }
            assertThrows(ProjectIndexReadException::class.java) { store.delete(project.id) }
            assertEquals("{broken", preferences.getString("index", null))
            assertTrue(preferences.edit().putString("index", originalIndex).commit())
            assertEquals(snapshot, store.load(project.id))
        } finally {
            preferences.edit().putString("index", originalIndex).commit()
            store.delete(project.id)
            preferences.edit().clear().commit()
        }
    }

    private fun verifyCorruptNamedProjectCannotBeOverwritten(context: Context) {
        val preferencesName = "quickcut_named_guard_test_" + System.nanoTime()
        val preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        val store = ProjectStore(context, preferencesName)
        val clip = VideoClip(2L, "content://fixture/session-guard", 3_000L)
        val snapshot = EditorSessionSnapshot(EditTimeline(listOf(clip)), clip.id, 300L, false)
        val project = store.save(snapshot, "저장 데이터 보호")
        val projectPrefs = context.getSharedPreferences("quickcut_project_" + project.id, Context.MODE_PRIVATE)
        val originalRaw = checkNotNull(projectPrefs.getString("session", null))
        val originalIndex = preferences.getString("index", null)
        try {
            assertTrue(projectPrefs.edit().putString("session", "{broken").commit())
            assertThrows(EditorSessionReadException::class.java) { store.load(project.id) }
            assertThrows(EditorSessionReadException::class.java) {
                store.save(snapshot.copy(playPositionMs = 800L), "저장 데이터 보호", project.id)
            }
            assertThrows(EditorSessionReadException::class.java) { store.delete(project.id) }
            assertEquals("{broken", projectPrefs.getString("session", null))
            assertEquals(originalIndex, preferences.getString("index", null))
        } finally {
            projectPrefs.edit().putString("session", originalRaw).commit()
            store.delete(project.id)
            preferences.edit().clear().commit()
        }
    }
    private fun verifyFailedIndexWritePreservesPreviousSnapshot(context: Context) {
        val preferencesName = "quickcut_copy_on_write_test_" + System.nanoTime()
        val preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        val store = ProjectStore(context, preferencesName)
        val clip = VideoClip(3L, "content://fixture/copy-on-write", 4_000L)
        val original = EditorSessionSnapshot(EditTimeline(listOf(clip)), clip.id, 300L, false)
        val changed = original.copy(playPositionMs = 1_500L)
        val project = store.save(original, "변경 전")
        val originalIndex = preferences.getString("index", null)

        try {
            assertNull(store.list().single().storageVersion)
            val failingStore = ProjectStore(context, preferencesName, beforeIndexCommit = {
                throw IOException("테스트: 프로젝트 목록 기록 실패")
            })
            assertThrows(IOException::class.java) {
                failingStore.save(changed, "변경 후", project.id)
            }
            assertEquals(originalIndex, preferences.getString("index", null))
            assertEquals(original, ProjectStore(context, preferencesName).load(project.id))
            assertThrows(IOException::class.java) { failingStore.delete(project.id) }
            assertEquals(originalIndex, preferences.getString("index", null))
            assertEquals(original, store.load(project.id))

            store.setActiveId(project.id)
            val updated = store.save(changed, "변경 후", project.id)
            assertNotNull(updated.storageVersion)
            assertEquals(changed, ProjectStore(context, preferencesName).load(project.id))
            assertEquals("변경 후", ProjectStore(context, preferencesName).list().single().title)
            assertEquals(project.id, store.activeId())
            assertNull(EditorSessionStore(context, "quickcut_project_" + project.id).load())
            assertEquals(ProjectDeleteStatus.DELETED, store.delete(project.id))
            assertNull(store.activeId())
            assertNull(store.load(project.id))
        } finally {
            store.delete(project.id)
            preferences.edit().clear().commit()
        }
    }

}
