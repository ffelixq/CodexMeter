package com.kmnexus.codexmeter.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualUsageLayoutTest {
    private fun layout(w: Int, h: Int) = DualUsageLayout.from(DpSize(w.dp, h.dp))

    private fun DualUsageLayout.columnWidth() = labelWidth + barWidth + percentWidth

    @Test
    fun `typical 4x2 phone widget stacks sections with captions hidden or shown by height`() {
        val l = layout(320, 180)
        assertFalse(l.sideBySide)
        assertTrue(l.barWidth > 100f)
    }

    @Test
    fun `4x3 widget shows captions`() {
        assertTrue(layout(320, 260).showCaptions)
    }

    @Test
    fun `one row strip goes side by side and drops captions`() {
        val l = layout(360, 70)
        assertTrue(l.sideBySide)
        assertFalse(l.showCaptions)
    }

    @Test
    fun `wide tablet or foldable widget goes side by side`() {
        assertTrue(layout(600, 200).sideBySide)
    }

    @Test
    fun `tiny 2x1 and 3x1 widgets use the text-only mini layout`() {
        assertTrue(layout(110, 50).mini)
        assertTrue(layout(250, 70).mini)
        assertFalse(layout(320, 180).mini)
    }

    @Test
    fun `columns never overflow the widget for any common size`() {
        for (w in 110..900 step 10) for (h in 50..600 step 10) {
            val l = layout(w, h)
            if (l.mini) continue
            val columns = if (l.sideBySide) 2 else 1
            val used = l.columnWidth() * columns + (if (l.sideBySide) l.gap else 0f) + l.paddingH * 2
            assertTrue("overflow at ${w}x$h: $used", used <= w + 0.5f)
        }
    }
}
