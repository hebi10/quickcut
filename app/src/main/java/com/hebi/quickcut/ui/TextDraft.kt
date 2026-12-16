package com.hebi.quickcut.ui

import com.hebi.quickcut.editor.TextLayer
import com.hebi.quickcut.editor.TextLayerAlignment
import com.hebi.quickcut.editor.TextLayerColor
import com.hebi.quickcut.editor.TextLayerPolicy
import com.hebi.quickcut.editor.TrimInput
import com.hebi.quickcut.editor.VideoClip

internal fun TextLayer.matchesTimingInput(start: String, end: String): Boolean =
    TrimInput.millisValue(start) == startMs && TrimInput.millisValue(end) == endMs

// Compose saved state uses primitive values. Keep a non-empty header even after removing all layers.
internal fun VideoClip.saveTextDraft(layers: List<TextLayer>): List<Any> = buildList {
    addAll(listOf(id, uri, startUs, endUs, layers.size))
    layers.forEach { layer ->
        addAll(listOf(layer.id, layer.text, layer.startMs, layer.endMs, layer.x, layer.y,
            layer.size, layer.color.name, layer.alignment.name, layer.darkBackground))
    }
}

internal fun VideoClip.restoreTextDraft(values: List<Any>): List<TextLayer>? {
    if (values.take(4) != listOf(id, uri, startUs, endUs)) return null
    val count = values.getOrNull(4) as? Int ?: return null
    if (count !in 0..TextLayerPolicy.MAX_LAYERS || values.size != 5 + 10 * count) return null
    // In-progress layers may intentionally have empty text. Validate them at Apply as usual.
    return runCatching {
        values.drop(5).chunked(10).map { row ->
            TextLayer(
                id = row[0] as Long, text = row[1] as String,
                startMs = row[2] as Long, endMs = row[3] as Long,
                x = row[4] as Float, y = row[5] as Float, size = row[6] as Int,
                color = TextLayerColor.valueOf(row[7] as String),
                alignment = TextLayerAlignment.valueOf(row[8] as String),
                darkBackground = row[9] as Boolean,
            )
        }
    }.getOrNull()
}
