package com.hebi.quickcut.ui

import com.hebi.quickcut.editor.AudioAdjustment
import com.hebi.quickcut.editor.EditTimeline
import com.hebi.quickcut.editor.VideoClip
import org.junit.Assert.assertEquals
import org.junit.Test

class ExportPreviewTextTest {
    private val clip = VideoClip(1, "content://video/1", 8_000L, 2_000L, 6_500L)

    @Test fun usesSelectedRangesAndHonorsEachClipsSoundSettings() {
        assertEquals("예상 결과 · MP4 · 00:04.5 · 소리 사용", exportPreviewText(EditTimeline(listOf(clip))))
        val mixed = EditTimeline(listOf(clip, clip.copy(id = 2, muted = true)))
        assertEquals("예상 결과 · MP4 · 00:09.0 · 일부 구간만 소리 사용", exportPreviewText(mixed))
    }

    @Test fun distinguishesSilentSourcesFromMutingAndZeroVolume() {
        fun preview(item: VideoClip) = exportPreviewText(EditTimeline(listOf(item)))
        assertEquals("예상 결과 · MP4 · 00:04.5 · 원본 소리 없음", preview(clip.copy(hasAudio = false)))
        assertEquals("예상 결과 · MP4 · 00:04.5 · 음소거", preview(clip.copy(muted = true)))
        assertEquals("예상 결과 · MP4 · 00:04.5 · 음소거", preview(clip.copy(audio = AudioAdjustment(0))))
    }
}
