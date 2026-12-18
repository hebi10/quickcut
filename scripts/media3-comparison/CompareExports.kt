package com.hebi.quickcut.media

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.VideoClip
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/** Only copied into androidTest on the disposable comparison runner. */
@RunWith(AndroidJUnit4::class)
class CompareExports {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val output = File(checkNotNull(
        InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
    ))

    private fun timeline(case: String): EditTimeline {
        val source = File(context.cacheDir, "bench-$case.mp4")
        instrumentation.context.assets.open("$case.mp4").use { input ->
            source.outputStream().use { input.copyTo(it) }
        }
        val uri = Uri.fromFile(source)
        val metadata = MediaReader.metadata(context, uri)
        check(metadata.durationMs >= 9_900 && metadata.hasAudio)
        val clip = VideoClip(1L, uri.toString(), metadata.durationMs, muted = case == "mute")
        return EditTimeline(when (case) {
            "aligned" -> listOf(clip.copy(startMs = 2000, endMs = 8000))
            "multi" -> listOf(clip.copy(startMs = 700, endMs = 3700),
                clip.copy(id = 2, startMs = 4700, endMs = 8700))
            else -> listOf(clip.copy(startMs = 700, endMs = 8700))
        })
    }

    private suspend fun measure(case: String, timeline: EditTimeline, engine: String, round: Int): String {
        var report: ExportReport? = null
        val name = "$case-$engine-$round"
        val exporter = VideoExporter(context, allowNative = engine == "current")
        val start = SystemClock.elapsedRealtime()
        return try {
            val saved = withTimeout(90_000L) {
                exporter.export(timeline, {}, {}, outputBaseName = name, onReport = { report = it })
            }
            // The same wall-clock boundary includes preflight, validation and gallery publication.
            val elapsed = SystemClock.elapsedRealtime() - start
            val actual = checkNotNull(report)
            val file = File(output, "$name.mp4")
            if (round > 0) {
                checkNotNull(context.contentResolver.openInputStream(saved)).use { input ->
                    file.outputStream().use { check(input.copyTo(it) > 0) }
                }
            }
            Log.i("QuickCutBench", "$name ${actual.method} optimization=${actual.optimizationResult}")
            "$case,$engine,$round,$elapsed,${actual.method},${file.name},"
        } catch (error: Exception) {
            Log.w("QuickCutBench", name, error)
            val failure = generateSequence<Throwable>(error) { it.cause }.take(4)
                .joinToString("/") { it.javaClass.simpleName }
            "$case,$engine,$round,${SystemClock.elapsedRealtime() - start},,,$failure"
        }
    }

    @Test fun compare() = runBlocking {
        check(output.isDirectory || output.mkdirs())
        val records = File(output, "bench.csv")
        records.writeText("case,engine,round,elapsedMs,method,file,error\n")
        val engines = listOf("current", "media3")
        val cases = listOf("aligned", "single", "multi", "mute", "hevc", "hdr", "fullhd")
        val inputs = cases.associateWith(::timeline)
        for (engine in engines) measure("single", inputs.getValue("single"), engine, 0)
        for (round in 1..3) {
            for ((index, case) in cases.withIndex()) {
                val order = if ((index + round) % 2 == 0) engines else engines.reversed()
                for (engine in order) {
                    records.appendText(measure(case, inputs.getValue(case), engine, round) + "\n")
                }
            }
        }
    }
}
