package com.kmnexus.codexmeter.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualUsageLayoutTest {
    private fun layout(w: Int, h: Int, sections: Int = 2) = DualUsageLayout.from(DpSize(w.dp, h.dp), sections)

    @Test
    fun `4x1 is compact and still has room for both bars and a caption`() {
        val l = layout(320, 80)
        assertEquals(DualUsageMode.Compact, l.mode)
        assertTrue(l.barWidth > 200f)
        assertTrue(l.showCaptions)
    }

    @Test
    fun `4x2 shows both providers in full`() {
        assertEquals(DualUsageMode.Full, layout(320, 180).mode)
    }

    @Test
    fun `4x3 shows full captions`() {
        val l = layout(320, 260)
        assertEquals(DualUsageMode.Full, l.mode)
        assertTrue(l.showCaptions)
    }

    @Test
    fun `one provider gets full layout at a shorter height`() {
        assertEquals(DualUsageMode.Full, layout(320, 110, sections = 1).mode)
        assertEquals(DualUsageMode.Compact, layout(320, 110, sections = 2).mode)
    }

    @Test
    fun `wide widget puts providers side by side`() {
        val l = layout(600, 140)
        assertEquals(DualUsageMode.Full, l.mode)
        assertTrue(l.sideBySide)
    }

    @Test
    fun `tiny 2x1 stays compact without captions`() {
        val l = layout(110, 50)
        assertEquals(DualUsageMode.Compact, l.mode)
        assertFalse(l.showCaptions)
    }

    @Test
    fun `nothing overflows horizontally at any size`() {
        for (w in 110..900 step 10) for (h in 50..600 step 10) for (n in 1..2) {
            val l = layout(w, h, n)
            val used = when (l.mode) {
                DualUsageMode.Compact -> l.leadWidth + l.barWidth + DualUsageLayout.REFRESH_WIDTH + 4f
                DualUsageMode.Full -> (l.leadWidth + l.barWidth) * (if (l.sideBySide) 2 else 1) +
                    (if (l.sideBySide) DualUsageLayout.SECTION_GAP else 0f)
            } + l.paddingH * 2
            assertTrue("overflow at ${w}x$h n=$n: $used", used <= w + 0.5f)
        }
    }
}
