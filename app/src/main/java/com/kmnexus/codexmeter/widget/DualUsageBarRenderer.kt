package com.kmnexus.codexmeter.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Draws one usage bar as a bitmap. The bar starts full and drains as quota is used:
 *  - track: the whole window's quota
 *  - fill: share of quota left (shrinks from the right)
 *  - pace line: where the fill would be at an even burn rate; fill left of the line = over pace
 *  - "62%" printed inside the fill (or just after it when the fill is too short)
 * Glance has no custom drawing, so the bar is rendered here and shown with an Image.
 */
internal object DualUsageBarRenderer {
    const val BAR_HEIGHT_DP = 14f
    private const val TICK_OVERHANG_DP = 2f
    private const val TICK_WIDTH_DP = 2f
    private const val TEXT_SP = 9f
    private const val TEXT_PAD_DP = 5f
    private const val MAX_WIDTH_PX = 1600

    val totalHeightDp: Float = BAR_HEIGHT_DP + TICK_OVERHANG_DP * 2

    fun render(
        context: Context,
        widthDp: Float,
        remainingPercent: Int,
        expectedRemainingPercent: Int?,
        tone: WidgetQuotaTone,
        showPercentText: Boolean = true,
    ): Bitmap {
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val widthPx = (widthDp * density).roundToInt().coerceIn(1, MAX_WIDTH_PX)
        val heightPx = max(1, (totalHeightDp * density).roundToInt())
        val barTop = TICK_OVERHANG_DP * density
        val barBottom = barTop + BAR_HEIGHT_DP * density
        val radius = BAR_HEIGHT_DP * density / 2f
        val tickHalf = TICK_WIDTH_DP * density / 2f

        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Track
        paint.color = if (night) 0x33FFFFFF else 0x1F151821
        canvas.drawRoundRect(RectF(0f, barTop, widthPx.toFloat(), barBottom), radius, radius, paint)

        // Fill (quota left)
        val fillWidth = widthPx * remainingPercent.coerceIn(0, 100) / 100f
        if (fillWidth > 0f) {
            paint.color = tone.barArgb(night)
            canvas.drawRoundRect(RectF(0f, barTop, max(fillWidth, radius * 2), barBottom), radius, radius, paint)
        }

        // "62%" inside the fill if it fits, otherwise right after it on the track
        if (showPercentText) {
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SP, metrics)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val label = "$remainingPercent%"
            val textWidth = textPaint.measureText(label)
            val pad = TEXT_PAD_DP * density
            val baseline = (barTop + barBottom) / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            if (fillWidth >= textWidth + pad * 2) {
                textPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawText(label, fillWidth - pad - textWidth, baseline, textPaint)
            } else if (widthPx - fillWidth >= textWidth + pad * 2) {
                textPaint.color = if (night) 0xE6FFFFFF.toInt() else 0xCC151821.toInt()
                canvas.drawText(label, fillWidth + pad, baseline, textPaint)
            }
        }

        // Pace line
        if (expectedRemainingPercent != null) {
            val x = (widthPx * expectedRemainingPercent.coerceIn(0, 100) / 100f)
                .coerceIn(tickHalf, widthPx - tickHalf)
            paint.color = if (night) 0xFFFFFFFF.toInt() else 0xFF151821.toInt()
            canvas.drawRoundRect(RectF(x - tickHalf, 0f, x + tickHalf, heightPx.toFloat()), tickHalf, tickHalf, paint)
        }
        return bitmap
    }

    private fun WidgetQuotaTone.barArgb(night: Boolean): Int = when (this) {
        WidgetQuotaTone.Neutral -> if (night) 0xFF5AA9F0.toInt() else 0xFF0071E3.toInt()
        WidgetQuotaTone.Success -> if (night) 0xFF2FBF7A.toInt() else 0xFF18A058.toInt()
        WidgetQuotaTone.Warning -> if (night) 0xFFE0A12E.toInt() else 0xFFD97706.toInt()
        WidgetQuotaTone.Danger -> if (night) 0xFFE5485D.toInt() else 0xFFDC2626.toInt()
    }
}
