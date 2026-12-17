package com.hebi.quickcut.media

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.VideoClip
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
        val name = "$case-$engine-$round"
        val source = File(context.cacheDir, "bench-$case.mp4")
        val temp = File(context.cacheDir, "$name-${System.nanoTime()}.mp4")
        val start = SystemClock.elapsedRealtime()
        return try {
            val method = withTimeout(90_000L) {
                withContext(Dispatchers.IO) {
                    val result = if (engine == "own") {
                        IndependentCut.write(source, timeline.clips.map { it.startUs until it.endUs },
                            case == "mute", temp)
                    } else {
                        val native = checkNotNull(NativeSmartCutTrimmer.tryExport(context, timeline, temp, {}))
                        "native-copy-${native.copiedPackets}-encode-${native.encodedPackets}"
                    }
                    MediaReader.validateExport(temp, timeline.clips.sumOf { it.endMs - it.startMs }, case != "mute")
                    result
                }
            }
            val elapsed = SystemClock.elapsedRealtime() - start
            if (round > 0) temp.copyTo(File(output, "$name.mp4"))
            "$case,$engine,$round,$elapsed,$method,$name.mp4,"
        } catch (error: Exception) {
            val elapsed = SystemClock.elapsedRealtime() - start
            Log.w("QuickCutBench", name, error)
            if (round == 1) {
                File(output, "$name-error.txt").writeText(error.stackTraceToString())
                if (temp.length() > 0) temp.copyTo(File(output, "$name-not-validated.bin"))
            }
            "$case,$engine,$round,$elapsed,,,${error.javaClass.simpleName}"
        } finally {
            temp.delete()
        }
    }

    @Test fun compare() = runBlocking {
        check(output.isDirectory || output.mkdirs())
        val records = File(output, "bench.csv")
        records.writeText("case,engine,round,elapsedMs,method,file,error\n")
        val engines = listOf("current", "own")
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

        // Keep the diagnostic pass outside every paired timer and after the last export.
        val playback = File(output, "android-decode.txt")
        for (case in cases) for (engine in engines) {
            val name = "$case-$engine-1"
            val file = File(output, "$name.mp4")
            if (!file.exists()) continue
            val frames = inputs.getValue(case).clips.sumOf { it.endUs - it.startUs } * 30 / 1_000_000
            val status = try {
                DecoderProbe.read(file, frames.toInt())
            } catch (failure: Exception) {
                "ok=false ${failure.javaClass.simpleName} ${failure.message}"
            }
            playback.appendText("$name $status\n")
        }
    }
}
