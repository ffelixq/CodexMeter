package com.kmnexus.codexmeter.widget

import java.time.Instant
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * State for the combined "Codex + Claude" widget. Stored as JSON in the widget's Glance
 * preferences so it survives process death; times are epoch seconds so it stays serializable.
 */
@Serializable
data class DualUsageBar(
    val usedPercent: Int,
    val resetAtEpochSeconds: Long? = null,
    val windowSeconds: Long,
)

/**
 * [Error] means the latest refresh failed (or the account needs signing in again). The widget then
 * shows the reason instead of the last snapshot, so old numbers are never passed off as current.
 * [NeedsLogin] is kept only so state saved by older builds still decodes.
 */
@Serializable
enum class DualUsageRowStatus { NotConnected, NeedsLogin, NoData, Ok, Error }

/** Why a refresh failed, which decides the message and what tapping the row does. */
@Serializable
enum class DualUsageErrorReason { SignInAgain, RateLimited, ServerError, Offline, Unknown }

@Serializable
data class DualUsageRow(
    val status: DualUsageRowStatus,
    val fiveHour: DualUsageBar? = null,
    val weekly: DualUsageBar? = null,
    val fetchedAtEpochSeconds: Long? = null,
    val errorReason: DualUsageErrorReason? = null,
    /** Short technical detail for the message, e.g. "HTTP 503" or an error code. */
    val errorDetail: String? = null,
)

@Serializable
data class DualUsageWidgetState(
    val codex: DualUsageRow = DualUsageRow(DualUsageRowStatus.NotConnected),
    val claude: DualUsageRow = DualUsageRow(DualUsageRowStatus.NotConnected),
) {
    fun encode(): String = DualUsageJson.encodeToString(serializer(), this)

    companion object {
        fun decode(raw: String?): DualUsageWidgetState =
            raw?.let { runCatching { DualUsageJson.decodeFromString(serializer(), it) }.getOrNull() }
                ?: DualUsageWidgetState()
    }
}

/** How the widget draws each limit: drain bars, or big numbers split per provider. */
enum class DualUsageStyle { Bars, Numbers }

fun interface DualUsageWidgetStateLoader {
    suspend fun loadDualUsageWidgetState(): DualUsageWidgetState
}

private val DualUsageJson = Json { ignoreUnknownKeys = true }

enum class PaceVerdict { NoReset, OnPace, Spare, OverPace }

/**
 * Pace reading for one bar.
 *
 * At an even burn rate, the share of quota left equals the share of time left in the window,
 * e.g. 1h into a 5h window you "should" still have 80% left. [expectedRemainingPercent] is
 * where the pace tick is drawn; [deltaPercent] is actual minus expected (negative = burning
 * faster than even pace).
 */
data class PaceReading(
    val remainingPercent: Int,
    val expectedRemainingPercent: Int?,
    val secondsUntilReset: Long?,
    /**
     * How many times faster than even pace you're using this window: quota used so far divided
     * by the share of the window that has passed. 2.0 = on track to run out halfway through.
     * Null when there's no reset time or the window has barely started (too noisy to be useful).
     */
    val burnRate: Double? = null,
) {
    val deltaPercent: Int? = expectedRemainingPercent?.let { remainingPercent - it }

    val verdict: PaceVerdict
        get() {
            val delta = deltaPercent ?: return PaceVerdict.NoReset
            return when {
                delta <= -PACE_TOLERANCE_PERCENT -> PaceVerdict.OverPace
                delta >= PACE_TOLERANCE_PERCENT -> PaceVerdict.Spare
                else -> PaceVerdict.OnPace
            }
        }

    val tone: WidgetQuotaTone
        get() {
            val delta = deltaPercent
            return when {
                remainingPercent <= LOW_REMAINING_PERCENT -> WidgetQuotaTone.Danger
                delta != null && delta <= -DANGER_DELTA_PERCENT -> WidgetQuotaTone.Danger
                delta != null && delta <= -PACE_TOLERANCE_PERCENT -> WidgetQuotaTone.Warning
                else -> WidgetQuotaTone.Success
            }
        }

    companion object {
        const val PACE_TOLERANCE_PERCENT = 5
        const val DANGER_DELTA_PERCENT = 15
        const val LOW_REMAINING_PERCENT = 10
    }
}

fun DualUsageBar.paceAt(now: Instant): PaceReading {
    val remaining = 100 - usedPercent.coerceIn(0, 100)
    val resetAt = resetAtEpochSeconds
    if (resetAt == null || windowSeconds <= 0) {
        return PaceReading(remaining, expectedRemainingPercent = null, secondsUntilReset = null)
    }
    val secondsLeft = (resetAt - now.epochSecond).coerceIn(0, windowSeconds)
    val expected = (secondsLeft * 100.0 / windowSeconds).roundToInt().coerceIn(0, 100)
    val elapsedFraction = 1.0 - secondsLeft.toDouble() / windowSeconds
    val burnRate = if (elapsedFraction >= MIN_ELAPSED_FOR_BURN_RATE) {
        (usedPercent.coerceIn(0, 100) / 100.0) / elapsedFraction
    } else {
        null
    }
    return PaceReading(remaining, expected, secondsLeft, burnRate)
}

/** Below 3% of the window elapsed, a burn rate swings wildly, so it isn't shown. */
private const val MIN_ELAPSED_FOR_BURN_RATE = 0.03

/** Short form for narrow bars: "45m", "2h", "3d". */
fun formatResetDurationShort(seconds: Long): String {
    val totalMinutes = (seconds + 59) / 60
    return when {
        totalMinutes >= 60 * 24 -> "${totalMinutes / (60 * 24)}d"
        totalMinutes >= 60 -> "${totalMinutes / 60}h"
        else -> "${totalMinutes}m"
    }
}

/** "45m", "2h 14m", "3d 4h". */
fun formatResetDuration(seconds: Long): String {
    val totalMinutes = (seconds + 59) / 60
    val days = totalMinutes / (60 * 24)
    val hours = (totalMinutes / 60) % 24
    val minutes = totalMinutes % 60
    return when {
        days > 0 -> if (hours > 0) "${days}d ${hours}h" else "${days}d"
        hours > 0 -> if (minutes > 0) "${hours}h ${minutes}m" else "${hours}h"
        else -> "${minutes}m"
    }
}
