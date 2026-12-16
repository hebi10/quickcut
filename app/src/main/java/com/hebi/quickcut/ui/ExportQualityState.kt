package com.hebi.quickcut.ui

import com.hebi.quickcut.media.ExportFrameRate
import com.hebi.quickcut.media.ExportQualityLevel
import com.hebi.quickcut.media.ExportQualitySettings
import com.hebi.quickcut.media.ExportResolution

internal fun ExportQualitySettings.savedNames() = listOf(resolution.name, frameRate.name, quality.name)

internal fun restoreQuality(values: List<String>): ExportQualitySettings? {
    if (values.size != 3) return null
    return ExportQualitySettings(
        ExportResolution.entries.find { it.name == values[0] } ?: return null,
        ExportFrameRate.entries.find { it.name == values[1] } ?: return null,
        ExportQualityLevel.entries.find { it.name == values[2] } ?: return null,
    )
}
