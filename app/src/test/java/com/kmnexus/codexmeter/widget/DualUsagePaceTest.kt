package com.kmnexus.codexmeter.widget

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DualUsagePaceTest {
    private val now = Instant.ofEpochSecond(1_000_000)

    @Test
    fun `one hour into five hour window with 20 percent used is on pace`() {
        val reading = DualUsageBar(20, now.epochSecond + 4 * 3600, 5 * 3600).paceAt(now)
        assertEquals(80, reading.remainingPercent)
        assertEquals(80, reading.expectedRemainingPercent)
        assertEquals(PaceVerdict.OnPace, reading.verdict)
        assertEquals(WidgetQuotaTone.Success, reading.tone)
    }

    @Test
    fun `burning faster than even pace is flagged`() {
        val reading = DualUsageBar(50, now.epochSecond + 4 * 3600, 5 * 3600).paceAt(now)
        assertEquals(-30, reading.deltaPercent)
        assertEquals(PaceVerdict.OverPace, reading.verdict)
        assertEquals(WidgetQuotaTone.Danger, reading.tone)
    }

    @Test
    fun `weekly window uses days elapsed`() {
        val reading = DualUsageBar(10, now.epochSecond + 5 * 86_400, 7 * 86_400).paceAt(now)
        assertEquals(71, reading.expectedRemainingPercent)
        assertEquals(PaceVerdict.Spare, reading.verdict)
    }

    @Test
    fun `burn rate says how many times faster than even pace`() {
        // 1h into 5h (20% elapsed), 50% used -> 2.5x
        val fast = DualUsageBar(50, now.epochSecond + 4 * 3600, 5 * 3600).paceAt(now)
        assertEquals(2.5, fast.burnRate!!, 0.001)
        // 1h into 5h, 20% used -> exactly on pace
        val even = DualUsageBar(20, now.epochSecond + 4 * 3600, 5 * 3600).paceAt(now)
        assertEquals(1.0, even.burnRate!!, 0.001)
    }

    @Test
    fun `burn rate is hidden right after a reset`() {
        val justReset = DualUsageBar(5, now.epochSecond + 5 * 3600 - 60, 5 * 3600).paceAt(now)
        assertNull(justReset.burnRate)
    }

    @Test
    fun `missing reset time gives no pace marker`() {
        val reading = DualUsageBar(30, null, 18_000).paceAt(now)
        assertNull(reading.expectedRemainingPercent)
        assertEquals(PaceVerdict.NoReset, reading.verdict)
    }

    @Test
    fun `state survives json round trip`() {
        val state = DualUsageWidgetState(
            codex = DualUsageRow(DualUsageRowStatus.Ok, DualUsageBar(12, 123L, 18_000), null, 99L),
        )
        assertEquals(state, DualUsageWidgetState.decode(state.encode()))
        assertEquals(DualUsageWidgetState(), DualUsageWidgetState.decode("not json"))
    }

    @Test
    fun `reset durations format compactly`() {
        assertEquals("45m", formatResetDuration(2_700))
        assertEquals("2h 14m", formatResetDuration(8_040))
        assertEquals("4d 3h", formatResetDuration(4 * 86_400L + 3 * 3_600 + 5))
    }
}
