package com.hebi.quickcut.media

import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.VideoClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportStorageTest {
    @Test fun spaceForOneSuggestionDoesNotAuthorizeAnotherOrTheFullLengthExport() {
        val timeline = EditTimeline(listOf(
            VideoClip(1, "content://video/1", 20_000, 3_000, 17_000),
        ))
        val shorter = requireNotNull(FastCutSuggestion.create(timeline, listOf(4_000L to 16_000L)))
        val longer = requireNotNull(FastCutSuggestion.createOutwardUs(timeline, 2_000_000L to 18_000_000L))
        val assessment = ExportAssessment(false, "", suggestion = shorter, lessTrimSuggestion = longer,
            spaceShortage = true)
        val available = assessment.withAvailableSuggestions(setOf(shorter))
        assertFalse(available.allows(null))
        assertTrue(available.allows(shorter))
        assertFalse(available.allows(longer))
        assertTrue(available.copy(spaceShortage = false).allows(null))
        assertFalse(assessment.withAvailableSuggestions(emptySet()).allows(shorter))
        assertEquals(timeline, shorter.requested)
    }

    @Test
    fun directCurrentDateExportAllocatesOnlyOneGalleryFile() {
        val required = ExportStoragePolicy.requirements(100_000_000L, directWrite = true, sharedVolume = true)
        assertEquals(0L, required.cacheBytes)
        assertEquals(116_777_216L, required.galleryBytes)
        assertEquals(required.galleryBytes, required.sharedBytes)
    }

    @Test
    fun originalDateOrTransformNeedsTwoFilesOnSharedStorage() {
        val required = ExportStoragePolicy.requirements(100_000_000L, directWrite = false, sharedVolume = true)
        assertEquals(116_777_216L, required.cacheBytes)
        assertEquals(116_777_216L, required.galleryBytes)
        assertEquals(216_777_216L, required.sharedBytes)
    }

    @Test
    fun separatelySufficientCacheAndGallerySpaceCanStillBeInsufficientOnOneVolume() {
        val required = ExportStoragePolicy.requirements(100_000_000L, directWrite = false, sharedVolume = true)
        assertFalse(required.fits(150_000_000L, 150_000_000L))
        assertTrue(required.fits(216_777_216L, 216_777_216L))
    }

    @Test
    fun independentVolumesAreCheckedSeparately() {
        val required = ExportStoragePolicy.requirements(100_000_000L, directWrite = false, sharedVolume = false)
        assertTrue(required.fits(150_000_000L, 150_000_000L))
        assertFalse(required.fits(116_777_215L, 150_000_000L))
        assertFalse(required.fits(150_000_000L, 116_777_215L))
    }

    @Test
    fun estimatesOnlyTheRetainedSourceDurationAndAllowsTranscodeGrowth() {
        val source = ExportSourceSize(100_000_000L, 10_000L, 2_000L)
        assertEquals(22_000_000L, ExportStoragePolicy.estimateOutputBytes(listOf(source), directWrite = true))
        assertEquals(30_000_000L, ExportStoragePolicy.estimateOutputBytes(listOf(source), directWrite = false))
    }

    @Test
    fun repeatedSegmentsAllocateTheirRepeatedMediaBytes() {
        val source = ExportSourceSize(100_000_000L, 10_000L, 2_000L)
        assertEquals(44_000_000L, ExportStoragePolicy.estimateOutputBytes(listOf(source, source), directWrite = true))
    }

    @Test
    fun unknownProviderSizeUsesDurationInsteadOfAssumingZeroBytes() {
        val source = ExportSourceSize(null, 10_000L, 2_000L)
        assertEquals(3_300_000L, ExportStoragePolicy.estimateOutputBytes(listOf(source), directWrite = true))
    }

    @Test
    fun oversizedEstimatesCannotWrapToNegativeOrFitAvailableSpace() {
        val source = ExportSourceSize(Long.MAX_VALUE, 1_000L, 1_000L)
        assertEquals(Long.MAX_VALUE, ExportStoragePolicy.estimateOutputBytes(listOf(source), directWrite = false))
        val required = ExportStoragePolicy.requirements(Long.MAX_VALUE, directWrite = false, sharedVolume = true)
        assertEquals(Long.MAX_VALUE, required.sharedBytes)
        assertFalse(required.fits(1_000_000_000L, 1_000_000_000L))
    }

    @Test
    fun batchSpaceIncludesSavedOutputsAndOnlyTheCurrentStagingFile() {
        val staged = ExportSpaceItem(100_000_000L, directWrite = false)
        val direct = ExportSpaceItem(50_000_000L, directWrite = true)
        val required = ExportStoragePolicy.batchRequirements(listOf(direct, staged), sharedVolume = true)
        assertEquals(116_777_216L, required.cacheBytes)
        assertEquals(166_777_216L, required.galleryBytes)
        assertEquals(266_777_216L, required.sharedBytes)
        assertFalse(required.fits(200_000_000L, 200_000_000L))
        assertEquals(216_777_216L,
            ExportStoragePolicy.batchRequirements(listOf(staged, direct), sharedVolume = true).sharedBytes)
        assertEquals(0L,
            ExportStoragePolicy.batchRequirements(listOf(direct, staged), sharedVolume = false).sharedBytes)
    }

    @Test
    fun queueSpaceSaturatesAndAnEmptySelectionNeedsNoSpace() {
        val largest = ExportSpaceItem(Long.MAX_VALUE, directWrite = false)
        val required = ExportStoragePolicy.batchRequirements(listOf(largest, largest), sharedVolume = true)
        assertEquals(Long.MAX_VALUE, required.sharedBytes)
        assertEquals(Long.MAX_VALUE, required.galleryBytes)
        assertEquals(ExportSpaceRequirements(0, 0, 0),
            ExportStoragePolicy.batchRequirements(emptyList(), sharedVolume = true))
    }
}
