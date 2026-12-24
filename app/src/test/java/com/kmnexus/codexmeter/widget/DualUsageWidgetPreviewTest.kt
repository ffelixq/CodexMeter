package com.kmnexus.codexmeter.widget

import android.widget.FrameLayout
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the real "AI usage" widget through Glance RemoteViews at real launcher sizes, so the
 * layout can be checked as images before installing. Run with -Proborazzi.test.record=true;
 * images land in app/build/dual-previews/. Not a golden comparison.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1200dp-xhdpi")
class DualUsageWidgetPreviewTest {
    private val now: Instant = Instant.parse("2026-12-21T04:00:00Z")

    // Codex: 2h into 5h window, 70% used -> burning ~1.8x pace (amber/red).
    private val codexFast = DualUsageRow(
        status = DualUsageRowStatus.Ok,
        fiveHour = DualUsageBar(70, now.epochSecond + 3 * 3600, 5 * 3600),
        weekly = DualUsageBar(35, now.epochSecond + 4 * 86_400, 7 * 86_400),
        fetchedAtEpochSeconds = now.epochSecond - 300,
    )

    // Claude: 3h into 5h window, 55% used -> roughly on pace; week has spare room.
    private val claudeEven = DualUsageRow(
        status = DualUsageRowStatus.Ok,
        fiveHour = DualUsageBar(55, now.epochSecond + 2 * 3600, 5 * 3600),
        weekly = DualUsageBar(20, now.epochSecond + 3 * 86_400, 7 * 86_400),
        fetchedAtEpochSeconds = now.epochSecond - 300,
    )

    private val both = DualUsageWidgetState(codex = codexFast, claude = claudeEven)

    // Claude's latest refresh failed: no stale bars, show the reason.
    private val claudeSignInExpired = DualUsageWidgetState(
        codex = codexFast,
        claude = DualUsageRow(
            status = DualUsageRowStatus.Error,
            fetchedAtEpochSeconds = now.epochSecond - 60,
            errorReason = DualUsageErrorReason.SignInAgain,
            errorDetail = "HTTP 401",
        ),
    )
    private val claudeServerError = DualUsageWidgetState(
        codex = codexFast,
        claude = DualUsageRow(
            status = DualUsageRowStatus.Error,
            errorReason = DualUsageErrorReason.ServerError,
            errorDetail = "HTTP 503",
        ),
    )
    private val codexOnly = DualUsageWidgetState(codex = codexFast)

    private fun render(name: String, w: Int, h: Int, state: DualUsageWidgetState, style: DualUsageStyle = DualUsageStyle.Bars, refreshing: Boolean = false) {
        val size = DpSize(w.dp, h.dp)
        captureRoboImage(filePath = "build/dual-previews/$name.png") {
            Surface(color = Color(0xFF8FA3B8)) {
                AndroidView(
                    factory = { ctx ->
                        runBlocking {
                            val rv = GlanceRemoteViews().compose(ctx, size) {
                                DualUsageWidgetContent(
                                    context = ctx,
                                    state = state,
                                    size = size,
                                    now = now,
                                    style = style,
                                    refreshing = refreshing,
                                )
                            }.remoteViews
                            rv.apply(ctx, FrameLayout(ctx))
                        }
                    },
                    modifier = Modifier.size(w.dp, h.dp),
                )
            }
        }
    }

    @Test fun bars_4x1_codexOnly() = render("02_bars_4x1_codex_only", 330, 80, codexOnly)
    @Test fun bars_4x2_both() = render("03_bars_4x2_both", 330, 180, both)
    @Test fun bars_4x3_both() = render("04_bars_4x3_both", 330, 270, both)
    @Test fun numbers_4x1_both() = render("05_numbers_4x1_both", 330, 80, both, DualUsageStyle.Numbers)
    @Test fun numbers_4x2_both() = render("06_numbers_4x2_both", 330, 180, both, DualUsageStyle.Numbers)
    @Test fun bars_2x1_both() = render("07_bars_2x1_both", 150, 70, both)
    @Test fun bars_wide_both() = render("08_bars_wide_foldable", 620, 150, both)
    @Test fun bars_4x1_refreshing() = render("09_bars_4x1_refreshing", 330, 80, both, refreshing = true)
    @Test fun numbers_4x1_codexOnly() = render("13_numbers_4x1_codex_only", 330, 80, codexOnly, DualUsageStyle.Numbers)
    @Test fun bars_3x1_both() = render("14_bars_3x1_both", 240, 75, both)
    @Test fun bars_4x1_both() = render("01_bars_4x1_both", 330, 80, both)
    @Test fun error_4x1_signin() = render("15_error_4x1_claude_signin", 330, 80, claudeSignInExpired)
    @Test fun error_4x2_signin() = render("16_error_4x2_claude_signin", 330, 180, claudeSignInExpired)
    @Test fun error_4x2_server_numbers() = render("17_error_4x2_server_numbers", 330, 180, claudeServerError, DualUsageStyle.Numbers)
    @Test fun bars_4x1_notConnected() = render("10_bars_4x1_not_connected", 330, 80, DualUsageWidgetState())

    @Config(qualifiers = "w720dp-h1200dp-night-xhdpi")
    @Test fun bars_4x2_both_dark() = render("11_bars_4x2_both_dark", 330, 180, both)

    @Config(qualifiers = "w720dp-h1200dp-night-xhdpi")
    @Test fun bars_4x1_both_dark() = render("12_bars_4x1_both_dark", 330, 80, both)
}
