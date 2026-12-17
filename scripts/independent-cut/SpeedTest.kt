package com.hebi.quickcut.media

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.quickcut.baseline.IndependentCut as Baseline
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test

class SpeedTest {
    @Test fun pairedSingleCut() = runBlocking(Dispatchers.IO) {
        val app = InstrumentationRegistry.getInstrumentation()
        val out = File(checkNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")))
        val source = File(app.targetContext.cacheDir, "paired-input.mp4")
        app.context.assets.open("single.mp4").use { input -> source.outputStream().use { input.copyTo(it) } }
        val cuts = listOf(700_000L until 8_700_000L)
        val timings = File(out, "speed.csv")
        timings.writeText("engine,round,writeMs,totalMs,bytes,method\n")
        for (round in 0..6) {
            val order = listOf("before", "after")
            for (name in if (round % 2 == 0) order else order.reversed()) {
                val file = File(source.parentFile, "speed-$name-$round.mp4")
                val start = SystemClock.elapsedRealtime()
                val method = if (name == "before") Baseline.write(source, cuts, false, file)
                    else IndependentCut.write(source, cuts, false, file)
                val wrote = SystemClock.elapsedRealtime() - start
                MediaReader.validateExport(file, 8000L, true)
                val total = SystemClock.elapsedRealtime() - start
                check(method == if (name == "before") "own-copy-180-encode-60" else "own-copy-201-encode-39")
                if (round > 0) timings.appendText("$name,$round,$wrote,$total,${file.length()},$method\n")
                if (round == 6) file.copyTo(File(out, "$name.m4v"))
            }
        }
    }
}
