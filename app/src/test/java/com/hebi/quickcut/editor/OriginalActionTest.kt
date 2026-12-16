package com.hebi.quickcut.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OriginalActionTest {
    @Test fun retryRequiresAllCopiesToStillBePublished() {
        val copies = listOf(
            SingleExportSnapshot("out-a", 2_000L, true),
            SingleExportSnapshot("out-b", 3_000L, false),
        )
        val available = mutableSetOf("out-a", "out-b")
        fun verify() = verifiedOutputUris(copies) {
            if (it.outputUri in available) SingleExportOutputState.VERIFIED else SingleExportOutputState.ABSENT
        }
        assertEquals(setOf("out-a", "out-b"), verify())
        available.remove("out-b")
        assertThrows(IllegalStateException::class.java) { verify() }
    }

    @Test fun missingOrUncertainOutputNeverAuthorizesOriginalHandling() {
        val copy = SingleExportSnapshot("output", 2_000L, true)
        for (state in listOf(SingleExportOutputState.OWNED_PENDING, SingleExportOutputState.UNCERTAIN)) {
            assertThrows(IllegalStateException::class.java) { verifiedOutputUris(listOf(copy)) { state } }
        }
        for (copies in listOf(emptyList(), listOf(copy.copy(outputUri = null)), listOf(copy, copy))) {
            assertThrows(IllegalStateException::class.java) {
                verifiedOutputUris(copies) { SingleExportOutputState.VERIFIED }
            }
        }
    }

    @Test fun exportedSourcesAreUniqueEvenWhenClipIsSplit() {
        val a = VideoClip(id=1, uri="content://media/external/video/media/1", sourceDurationMs=4000)
        val a2 = a.copy(id=2, startMs=2000, endMs=4000)
        val b = a.copy(id=3, uri="content://media/external/video/media/2")
        assertEquals(listOf(a.uri,b.uri), uniqueExportSources(EditTimeline(listOf(a,a2,b))))
    }
    @Test fun deletedClipsAreNotScheduledForOriginalDeletion() {
        val a = VideoClip(id=1, uri="content://media/external/video/media/1", sourceDurationMs=4000)
        val b = a.copy(id=2, uri="content://media/external/video/media/2")
        val edited = EditTimeline(listOf(a,b)).delete(a.id)
        assertEquals(listOf(b.uri), uniqueExportSources(edited))
    }
    @Test fun defaultActionDoesNotDelete() {
        assertEquals(OriginalAction.KEEP, OriginalAction.values().first())
    }
}
