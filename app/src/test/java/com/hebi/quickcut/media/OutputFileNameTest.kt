package com.hebi.quickcut.media

import com.hebi.quickcut.segments.ExtractionPlanner
import org.junit.Assert.assertEquals
import org.junit.Test

class OutputFileNameTest {
    @Test fun eachSegmentKeepsItsNumberWhenTheSourceContainsPeriods() {
        for (number in 1..ExtractionPlanner.MAX_SEGMENTS) {
            val planned = ExtractionPlanner.outputName("trip.2026.mp4", number)
            assertEquals("trip.2026_구간" + number.toString().padStart(2, '0'), videoNameStem(planned))
        }
    }

    @Test fun extensionlessDatesAndKoreanNamesStayIntact() {
        assertEquals("여행.2026.12_구간02", videoNameStem(ExtractionPlanner.outputName("여행.2026.12", 2)))
        assertEquals("겨울_여행.편집_구간01", videoNameStem(ExtractionPlanner.outputName("겨울 여행.편집.MOV", 1)))
    }

    @Test fun batchNameDropsJustTheFinalVideoExtensionAndSanitizesSeparators() {
        assertEquals("trip.2026", videoNameStem("trip.2026.MP4"))
        assertEquals("a.b", videoNameStem("a.b.webm"))
        assertEquals("a_b_c", videoNameStem("../a/b:c.mkv"))
        assertEquals("", videoNameStem("?.mp4"))
        assertEquals("a".repeat(56), videoNameStem("a".repeat(70) + ".mp4"))
    }

    @Test fun truncationHappensBeforeAddingTheSegmentNumber() {
        val name = ExtractionPlanner.outputName("원".repeat(60) + ".mp4", 10)
        assertEquals("원".repeat(30) + "_구간10", videoNameStem(name))
    }
}
