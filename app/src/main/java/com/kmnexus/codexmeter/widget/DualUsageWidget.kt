package com.kmnexus.codexmeter.widget

import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.color.ColorProvider
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider as UnitColorProvider
import com.kmnexus.codexmeter.CodexMeterApp
import com.kmnexus.codexmeter.MainActivity
import com.kmnexus.codexmeter.R
import com.kmnexus.codexmeter.providers.ProviderRegistry
import com.kmnexus.codexmeter.ui.navigation.CodexMeterLaunchDestination
import com.kmnexus.codexmeter.ui.navigation.CodexMeterRoute
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Combined home-screen widget: Codex and Claude, 5-hour and weekly bars, each with a pace tick.
 * No configuration: it shows the first signed-in Codex account and the first signed-in Claude
 * account. Data comes from the refresh pipeline (see [refreshAll]); this class never fetches.
 */
class DualUsageWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val loader = (context.applicationContext as? CodexMeterApp)?.dualUsageWidgetStateLoader
        val fresh = loader?.let { runCatching { it.loadDualUsageWidgetState() }.getOrNull() }
        if (fresh != null) {
            updateAppWidgetState(context, id) { prefs -> prefs[DUAL_USAGE_STATE_KEY] = fresh.encode() }
        }
        provideContent {
            val prefs = currentState<Preferences>()
            DualUsageWidgetContent(
                context = context,
                state = DualUsageWidgetState.decode(prefs[DUAL_USAGE_STATE_KEY]),
                size = LocalSize.current,
                now = Instant.now(),
            )
        }
    }

    companion object {
        /** Re-load state for every placed instance and redraw. Called after each quota refresh. */
        suspend fun refreshAll(context: Context, loader: DualUsageWidgetStateLoader) {
            val appContext = context.applicationContext
            val manager = GlanceAppWidgetManager(appContext)
            val ids = manager.getGlanceIds(DualUsageWidget::class.java)
            if (ids.isEmpty()) return
            val encoded = loader.loadDualUsageWidgetState().encode()
            ids.forEach { id ->
                updateAppWidgetState(appContext, id) { prefs -> prefs[DUAL_USAGE_STATE_KEY] = encoded }
            }
            DualUsageWidget().updateAll(appContext)
        }
    }
}

class DualUsageWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DualUsageWidget()
}

private val DUAL_USAGE_STATE_KEY = stringPreferencesKey("dual_usage_state_json")

private const val LABEL_COLUMN_DP = 34
private const val PERCENT_COLUMN_DP = 44
private const val HORIZONTAL_PADDING_DP = 14
private const val COMPACT_HEIGHT_DP = 170

@Composable
internal fun DualUsageWidgetContent(
    context: Context,
    state: DualUsageWidgetState,
    size: DpSize,
    now: Instant,
) {
    val compact = size.height.value < COMPACT_HEIGHT_DP
    val barWidthDp = (size.width.value - HORIZONTAL_PADDING_DP * 2 - LABEL_COLUMN_DP - PERCENT_COLUMN_DP)
        .coerceAtLeast(40f)
    Box(
        modifier = GlanceModifier.fillMaxSize()
            .clickable(actionStartActivity(launchIntent(context, CodexMeterLaunchDestination.Home))),
    ) {
        Image(
            provider = ImageProvider(R.drawable.widget_glass_xml),
            contentDescription = null,
            modifier = GlanceModifier.fillMaxSize(),
            contentScale = ContentScale.FillBounds,
        )
        Column(
            modifier = GlanceModifier.fillMaxSize()
                .padding(horizontal = HORIZONTAL_PADDING_DP.dp, vertical = if (compact) 8.dp else 12.dp),
            verticalAlignment = Alignment.Vertical.CenterVertically,
        ) {
            ProviderSection(
                context = context,
                name = context.getString(R.string.dual_widget_codex),
                iconRes = ProviderRegistry.iconFor(ProviderRegistry.CODEX),
                row = state.codex,
                barWidthDp = barWidthDp,
                compact = compact,
                now = now,
            )
            Spacer(GlanceModifier.height(if (compact) 4.dp else 10.dp))
            ProviderSection(
                context = context,
                name = context.getString(R.string.dual_widget_claude),
                iconRes = ProviderRegistry.iconFor(ProviderRegistry.CLAUDE),
                row = state.claude,
                barWidthDp = barWidthDp,
                compact = compact,
                now = now,
            )
        }
    }
}

@Composable
private fun ProviderSection(
    context: Context,
    name: String,
    iconRes: Int?,
    row: DualUsageRow,
    barWidthDp: Float,
    compact: Boolean,
    now: Instant,
) {
    val sectionModifier = if (row.status == DualUsageRowStatus.NotConnected) {
        GlanceModifier.fillMaxWidth()
            .clickable(actionStartActivity(launchIntent(context, CodexMeterLaunchDestination.AddAccount)))
    } else {
        GlanceModifier.fillMaxWidth()
    }
    Column(modifier = sectionModifier) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
            if (iconRes != null) {
                Image(
                    provider = ImageProvider(iconRes),
                    contentDescription = null,
                    modifier = GlanceModifier.width(12.dp).height(12.dp),
                    colorFilter = ColorFilter.tint(DualTextProvider),
                )
                Spacer(GlanceModifier.width(5.dp))
            }
            Text(
                text = name,
                style = TextStyle(color = DualTextProvider, fontSize = 12.sp, fontWeight = FontWeight.Bold),
                maxLines = 1,
            )
            Spacer(GlanceModifier.defaultWeight())
            Text(
                text = row.headerNote(context),
                style = TextStyle(color = DualMutedProvider, fontSize = 9.sp, textAlign = TextAlign.End),
                maxLines = 1,
            )
        }
        when (row.status) {
            DualUsageRowStatus.NotConnected -> StatusLine(context.getString(R.string.dual_widget_not_connected))
            DualUsageRowStatus.NoData -> StatusLine(context.getString(R.string.dual_widget_no_data))
            DualUsageRowStatus.NeedsLogin, DualUsageRowStatus.Ok -> {
                row.fiveHour?.let {
                    BarRow(context, context.getString(R.string.dual_widget_5h), it, barWidthDp, compact, now)
                }
                row.weekly?.let {
                    BarRow(context, context.getString(R.string.dual_widget_week), it, barWidthDp, compact, now)
                }
            }
        }
    }
}

@Composable
private fun StatusLine(text: String) {
    Text(
        text = text,
        modifier = GlanceModifier.padding(top = 4.dp),
        style = TextStyle(color = DualMutedProvider, fontSize = 11.sp),
        maxLines = 1,
    )
}

@Composable
private fun BarRow(
    context: Context,
    label: String,
    bar: DualUsageBar,
    barWidthDp: Float,
    compact: Boolean,
    now: Instant,
) {
    val reading = bar.paceAt(now)
    val bitmap = DualUsageBarRenderer.render(
        context = context,
        widthDp = barWidthDp,
        remainingPercent = reading.remainingPercent,
        expectedRemainingPercent = reading.expectedRemainingPercent,
        tone = reading.tone,
    )
    Row(
        modifier = GlanceModifier.fillMaxWidth().padding(top = if (compact) 2.dp else 5.dp),
        verticalAlignment = Alignment.Vertical.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = GlanceModifier.width(LABEL_COLUMN_DP.dp),
            style = TextStyle(color = DualMutedProvider, fontSize = 10.sp, fontWeight = FontWeight.Medium),
            maxLines = 1,
        )
        Column(modifier = GlanceModifier.defaultWeight()) {
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = null,
                modifier = GlanceModifier.width(barWidthDp.dp).height(DualUsageBarRenderer.totalHeightDp.dp),
                contentScale = ContentScale.FillBounds,
            )
            if (!compact) {
                Text(
                    text = reading.caption(context),
                    modifier = GlanceModifier.padding(top = 1.dp),
                    style = TextStyle(color = DualMutedProvider, fontSize = 9.sp),
                    maxLines = 1,
                )
            }
        }
        Text(
            text = context.getString(R.string.widget_percent_format, reading.remainingPercent),
            modifier = GlanceModifier.width(PERCENT_COLUMN_DP.dp),
            style = TextStyle(
                color = reading.tone.percentProvider(),
                fontSize = if (compact) 13.sp else 15.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.End,
            ),
            maxLines = 1,
        )
    }
}

private fun PaceReading.caption(context: Context): String {
    val reset = secondsUntilReset?.let {
        context.getString(R.string.dual_widget_reset_format, formatResetDuration(it))
    }
    val delta = deltaPercent
    val pace = when (verdict) {
        PaceVerdict.NoReset -> null
        PaceVerdict.OnPace -> context.getString(R.string.dual_widget_pace_on)
        PaceVerdict.Spare -> context.getString(R.string.dual_widget_pace_behind_format, delta ?: 0)
        PaceVerdict.OverPace -> context.getString(R.string.dual_widget_pace_ahead_format, -(delta ?: 0))
    }
    return listOfNotNull(reset, pace).joinToString(" · ")
}

private fun DualUsageRow.headerNote(context: Context): String = when (status) {
    DualUsageRowStatus.NeedsLogin -> context.getString(R.string.dual_widget_needs_login)
    DualUsageRowStatus.NotConnected -> ""
    else -> fetchedAtEpochSeconds?.let {
        context.getString(R.string.dual_widget_updated_format, Instant.ofEpochSecond(it).formatClock(context))
    }.orEmpty()
}

private fun Instant.formatClock(context: Context): String {
    val locale = context.resources.configuration.locales[0]
    val pattern = DateFormat.getBestDateTimePattern(locale, "jm")
    return DateTimeFormatter.ofPattern(pattern, locale).withZone(ZoneId.systemDefault()).format(this)
}

private fun launchIntent(context: Context, destination: CodexMeterLaunchDestination): Intent =
    Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(CodexMeterRoute.EXTRA_LAUNCH_DESTINATION, destination.value)
        // Distinct data so the two PendingIntents (Home vs AddAccount) aren't merged.
        data = android.net.Uri.parse("codexmeter://dual-widget/${destination.value}")
    }

private val DualTextProvider: UnitColorProvider =
    ColorProvider(day = Color(0xFF151821), night = Color(0xFFFFFFFF))
private val DualMutedProvider: UnitColorProvider =
    ColorProvider(day = Color(0x8C151821), night = Color(0xCCFFFFFF))
