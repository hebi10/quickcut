package com.hebi.quickcut.editor

import android.app.Application
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.batch.BatchSessionStore
import com.hebi.quickcut.batch.BatchViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/** Disposable API 36 debug emulator only. Tests model persistence, not encoding. */
@RunWith(AndroidJUnit4::class)
class ReleaseObservationTest {
    @Test fun measureOnCleanInstall() = runBlocking {
        val registry = InstrumentationRegistry.getInstrumentation()
        val ctx = registry.targetContext
        val app = ctx.applicationContext as Application
        val manager = ViewModelStore()
        check(ProjectStore(ctx).list().isEmpty() && EditorSessionStore(ctx).load() == null)
        check(!BatchSessionStore(ctx).hasRecord())
        val dir = File(ctx.cacheDir, "qc-measure")
        check(dir.mkdir())
        val first = File(dir, "0.mp4")
        registry.context.assets.open("quickcut_fixture.mp4").use { s -> first.outputStream().use { s.copyTo(it) } }
        val files = (0..249).map { i ->
            val f = File(dir, "$i.mp4")
            if (i > 0) android.system.Os.link(first.path, f.path)
            Uri.fromFile(f)
        }
        val result = File(ctx.filesDir, "qc_observations.txt")
        val editor = withContext(Dispatchers.Main) {
            EditorViewModel(app).also { manager.put("editor", it) }
        }
        for (n in listOf(1, 30)) {
            withContext(Dispatchers.Main) { editor.importVideos(ctx, files.take(n)) }
            withTimeout(120000L) {
                while (withContext(Dispatchers.Main) { editor.page == QuickCutPage.IMPORTING }) delay(20)
            }
            check(editor.page == QuickCutPage.EDITOR && editor.timeline.clips.size == n)
            val samples = (1..21).map { count ->
                delay(100)
                withContext(Dispatchers.Main) {
                    val name = "Local fixture $n - $count"
                    val from = SystemClock.elapsedRealtimeNanos()
                    check(editor.saveCurrentProject(name) == null)
                    val elapsed = SystemClock.elapsedRealtimeNanos() - from
                    elapsed / 1000
                }
            }
            val actual = ProjectStore(ctx).load(checkNotNull(editor.activeProjectId))
            check(actual?.timeline?.clips?.size == n)
            result.appendText("project clips=$n main_us=" + samples.joinToString(",") + "\n")
        }
        val batch = withContext(Dispatchers.Main) {
            BatchViewModel(app).also { manager.put("batch", it) }
        }
        for (n in listOf(30, 250)) {
            val start = Debug.getPss()
            val at = SystemClock.elapsedRealtime()
            var peak = start
            var count = 0
            withContext(Dispatchers.Main) { batch.addVideos(ctx, files.take(n)) }
            withTimeout(180000L) {
                while (true) {
                    peak = maxOf(peak, Debug.getPss())
                    count++
                    if (withContext(Dispatchers.Main) { !batch.isImporting }) break
                    delay(50)
                }
            }
            val duration = SystemClock.elapsedRealtime() - at
            check(batch.files.size == n && batch.files.all { it.durationMs > 0 })
            check(BatchSessionStore(ctx).load()?.files?.size == n)
            result.appendText("batch total=$n samples=$count before_kib=$start sampled_max_kib=$peak time_ms=$duration\n")
        }
        withContext(Dispatchers.Main) { manager.clear() }
        Unit
    }
}
