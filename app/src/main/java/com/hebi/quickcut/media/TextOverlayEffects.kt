package com.hebi.quickcut.media

import android.graphics.RectF
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AlignmentSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TimestampWrapper
import com.hebi.quickcut.editor.TextLayer
import com.hebi.quickcut.editor.TextLayerAlignment
import kotlin.math.ceil

/** The same clip-local effect is consumed by CompositionPlayer and Transformer. */
@OptIn(UnstableApi::class)
object TextOverlayEffects {
    fun videoEffects(layers: List<TextLayer>): List<Effect> {
        val active = layers.filter { it.text.isNotBlank() }
        if (active.isEmpty()) return emptyList()
        return active.map { layer ->
            TimestampWrapper(
                OverlayEffect(listOf(effect(layer))),
                layer.startMs * 1_000L,
                layer.endMs * 1_000L,
            )
        }
    }

    fun visibleText(layer: TextLayer, presentationTimeUs: Long): String =
        if (presentationTimeUs >= 0 && layer.visibleAt(presentationTimeUs / 1_000L)) {
            layer.text
        } else ""

    /** Bounds relative to the center anchor of the Media3 overlay, in output video pixels.
     * Use the same spans as export, without allocating a second full-resolution texture.
     */
    internal fun selectionBounds(layer: TextLayer): RectF {
        val text = styledText(layer)
        val paint = TextPaint().apply { textSize = TextOverlay.TEXT_SIZE_PIXELS.toFloat() }
        fun layout(width: Int) =
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1)).build()
        // The Media3 1.11 text texture includes all lines. Only select the region they occupy.
        val measured = layout(paint.measureText(text, 0, text.length).toInt())
        var width = 0f
        for (line in 0 until measured.lineCount) width += measured.getLineWidth(line)
        val result = layout(ceil(width).toInt())
        val halfWidth = result.width / 2f
        val halfHeight = result.height / 2f
        val lines = 0 until result.lineCount
        return RectF(
            lines.minOf { result.getLineLeft(it) } - halfWidth, -halfHeight,
            lines.maxOf { result.getLineRight(it) } - halfWidth, halfHeight,
        )
    }

    private fun styledText(layer: TextLayer): SpannableString =
        SpannableString(layer.text).apply {
            setSpan(ForegroundColorSpan(layer.color.argb), 0, length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(RelativeSizeSpan(layer.size / 100f), 0, length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            val align = when (layer.alignment) {
                TextLayerAlignment.START -> android.text.Layout.Alignment.ALIGN_NORMAL
                TextLayerAlignment.CENTER -> android.text.Layout.Alignment.ALIGN_CENTER
                TextLayerAlignment.END -> android.text.Layout.Alignment.ALIGN_OPPOSITE
            }
            setSpan(AlignmentSpan.Standard(align), 0, length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (layer.darkBackground) {
                setSpan(BackgroundColorSpan(0xCC101014.toInt()), 0, length,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

    private fun effect(layer: TextLayer): TextOverlay {
        val settings = StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(2f * layer.x - 1f, 1f - 2f * layer.y)
            .setOverlayFrameAnchor(0f, 0f)
            .build()
        return TextOverlay.createStaticTextOverlay(styledText(layer), settings)
    }
}
