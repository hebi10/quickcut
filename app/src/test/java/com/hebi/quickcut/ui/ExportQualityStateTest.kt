package com.hebi.quickcut.ui

import com.hebi.quickcut.media.ExportFrameRate
import com.hebi.quickcut.media.ExportQualityLevel
import com.hebi.quickcut.media.ExportQualitySettings
import com.hebi.quickcut.media.ExportResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExportQualityStateTest {
    @Test fun everyCombinationRestoresByName() {
        for (resolution in ExportResolution.entries) {
            for (fps in ExportFrameRate.entries) {
                for (level in ExportQualityLevel.entries) {
                    val options = ExportQualitySettings(resolution, fps, level)
                    assertEquals(options, restoreQuality(options.savedNames()))
                }
            }
        }
    }

    @Test fun staleOrIncompleteValuesDoNotMixWithNewDefaults() {
        assertNull(restoreQuality(listOf("AUTO", "FPS_30")))
        assertNull(restoreQuality(listOf("HD_720", "FPS_30", "DEPRECATED")))
        assertNull(restoreQuality(listOf("HD_720", "AUTO", "HIGH", "extra")))
    }
}
