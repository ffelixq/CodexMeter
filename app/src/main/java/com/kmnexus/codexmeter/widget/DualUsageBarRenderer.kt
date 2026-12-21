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
    private const val TICK_CLEARANCE_DP = 2f
    private const val MAX_WIDTH_PX = 1600

    val totalHeightDp: Float = BAR_HEIGHT_DP + TICK_OVERHANG_DP * 2

    fun render(
        context: Context,
        widthDp: Float,
        remainingPercent: Int,
        expectedRemainingPercent: Int?,
        tone: WidgetQuotaTone,
        showPercentText: Boolean = true,
        /** Time until this window resets, e.g. "2h 14m"; drawn at the right end of the bar. */
        resetLabel: String? = null,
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

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SP, metrics)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val resetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SP, metrics)
            typeface = Typeface.DEFAULT
        }
        val baseline = (barTop + barBottom) / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        val pad = TEXT_PAD_DP * density
        val tickX = expectedRemainingPercent?.let { widthPx * it.coerceIn(0, 100) / 100f }
        val clearance = tickHalf + TICK_CLEARANCE_DP * density
        val onFill = 0xFFFFFFFF.toInt()
        val onTrack = if (night) 0xE6FFFFFF.toInt() else 0xCC151821.toInt()
        fun clearOfTick(left: Float, right: Float) =
            tickX == null || right < tickX - clearance || left > tickX + clearance

        // Reset countdown: right end of the bar, or just left of the pace line if the line is there.
        val resetWidth = resetLabel?.let { resetPaint.measureText(it) }
        val resetSpot: Float? = resetWidth?.let { w ->
            listOfNotNull(widthPx - pad - w, tickX?.let { it - clearance - pad / 2 - w })
                .firstOrNull { l -> l >= pad && clearOfTick(l, l + w) }
        }

        // "62%": first spot that fits and stays clear of the pace line and the reset countdown:
        // end of the fill, start of the fill, just after the fill, just after the line.
        val label = "$remainingPercent%"
        val textWidth = textPaint.measureText(label)
        data class Spot(val left: Float, val minX: Float, val maxX: Float, val color: Int)
        fun percentSpot(limitRight: Float): Spot? {
            val candidates = buildList {
                add(Spot(fillWidth - pad - textWidth, 0f, fillWidth, onFill))
                add(Spot(pad, 0f, fillWidth, onFill))
                add(Spot(fillWidth + pad, fillWidth, widthPx.toFloat(), onTrack))
                if (tickX != null) add(Spot(tickX + clearance + pad / 2, fillWidth, widthPx.toFloat(), onTrack))
            }
            return candidates.firstOrNull { c ->
                val right = c.left + textWidth
                c.left >= c.minX + pad / 2 && right <= c.maxX - pad / 2 &&
                    clearOfTick(c.left, right) && right < limitRight - pad
            }
        }
        var drawReset = resetSpot != null
        var spot = if (showPercentText) percentSpot(resetSpot ?: Float.MAX_VALUE) else null
        if (showPercentText && spot == null && drawReset) {
            // Not enough room for both on a tiny bar: the percentage matters more.
            drawReset = false
            spot = percentSpot(Float.MAX_VALUE)
        }
        if (drawReset && resetLabel != null && resetSpot != null && resetWidth != null) {
            resetPaint.color = if (resetSpot + resetWidth <= fillWidth) onFill else onTrack
            canvas.drawText(resetLabel, resetSpot, baseline, resetPaint)
        }
        if (spot != null) {
            textPaint.color = spot.color
            canvas.drawText(label, spot.left, baseline, textPaint)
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
