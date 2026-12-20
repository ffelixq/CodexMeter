package com.kmnexus.codexmeter.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Draws one usage bar as a bitmap: rounded track, fill for the share of quota left, and a
 * vertical pace tick at the share you'd have left at an even burn rate. Glance has no custom
 * drawing, so the bar is rendered here and shown with an Image.
 */
internal object DualUsageBarRenderer {
    private const val BAR_HEIGHT_DP = 6f
    private const val TICK_OVERHANG_DP = 3f
    private const val TICK_WIDTH_DP = 2f
    private const val MAX_WIDTH_PX = 1200

    val totalHeightDp: Float = BAR_HEIGHT_DP + TICK_OVERHANG_DP * 2

    fun render(
        context: Context,
        widthDp: Float,
        remainingPercent: Int,
        expectedRemainingPercent: Int?,
        tone: WidgetQuotaTone,
    ): Bitmap {
        val density = context.resources.displayMetrics.density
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

        paint.color = if (night) 0x33FFFFFF else 0x22151821
        canvas.drawRoundRect(RectF(0f, barTop, widthPx.toFloat(), barBottom), radius, radius, paint)

        val fillWidth = widthPx * remainingPercent.coerceIn(0, 100) / 100f
        if (fillWidth > 0f) {
            paint.color = tone.barArgb(night)
            canvas.drawRoundRect(RectF(0f, barTop, max(fillWidth, radius * 2), barBottom), radius, radius, paint)
        }

        if (expectedRemainingPercent != null) {
            val x = (widthPx * expectedRemainingPercent.coerceIn(0, 100) / 100f)
                .coerceIn(tickHalf, widthPx - tickHalf)
            paint.color = if (night) 0xFFFFFFFF.toInt() else 0xFF151821.toInt()
            canvas.drawRoundRect(
                RectF(x - tickHalf, 0f, x + tickHalf, heightPx.toFloat()),
                tickHalf,
                tickHalf,
                paint,
            )
        }
        return bitmap
    }

    private fun WidgetQuotaTone.barArgb(night: Boolean): Int = when (this) {
        WidgetQuotaTone.Neutral -> if (night) 0xFF86C5FF.toInt() else 0xFF0071E3.toInt()
        WidgetQuotaTone.Success -> if (night) 0xFF5CF2A6.toInt() else 0xFF18A058.toInt()
        WidgetQuotaTone.Warning -> if (night) 0xFFFFC85A.toInt() else 0xFFD97706.toInt()
        WidgetQuotaTone.Danger -> if (night) 0xFFFF6B7A.toInt() else 0xFFDC2626.toInt()
    }
}
