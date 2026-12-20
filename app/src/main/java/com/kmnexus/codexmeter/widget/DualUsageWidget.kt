package com.kmnexus.codexmeter.widget

import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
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
import androidx.glance.layout.size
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
import com.kmnexus.codexmeter.refresh.OnDemandQuotaRefreshWorker
import com.kmnexus.codexmeter.ui.navigation.CodexMeterLaunchDestination
import com.kmnexus.codexmeter.ui.navigation.CodexMeterRoute
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Combined home-screen widget: Codex and Claude, 5-hour and weekly bars, each with a pace tick.
 * No configuration: it shows the first signed-in Codex account and the first signed-in Claude
 * account. Data comes from the refresh pipeline (see [refreshAll]); this class never fetches.
 *
 * Uses [SizeMode.Exact] and picks a layout from the real size it is given, so it works from a
 * 2x1 strip on a small phone up to a wide widget on a foldable or tablet (see [DualUsageLayout]).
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
            val now = Instant.now()
            val refreshRequestedAt = prefs[DUAL_USAGE_REFRESH_REQUESTED_KEY]
            DualUsageWidgetContent(
                context = context,
                state = DualUsageWidgetState.decode(prefs[DUAL_USAGE_STATE_KEY]),
                size = LocalSize.current,
                now = now,
                refreshing = refreshRequestedAt != null &&
                    now.epochSecond - refreshRequestedAt in 0..REFRESHING_TIMEOUT_SECONDS,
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
                updateAppWidgetState(appContext, id) { prefs ->
                    prefs[DUAL_USAGE_STATE_KEY] = encoded
                    prefs.remove(DUAL_USAGE_REFRESH_REQUESTED_KEY)
                }
            }
            DualUsageWidget().updateAll(appContext)
        }
    }
}

class DualUsageWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DualUsageWidget()
}

/** Refresh button: show "Refreshing…" right away, then refresh every account in the background. */
class DualUsageRefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[DUAL_USAGE_REFRESH_REQUESTED_KEY] = Instant.now().epochSecond
        }
        DualUsageWidget().updateAll(context)
        OnDemandQuotaRefreshWorker.enqueue(context)
    }
}

private val DUAL_USAGE_STATE_KEY = stringPreferencesKey("dual_usage_state_json")
private val DUAL_USAGE_REFRESH_REQUESTED_KEY = longPreferencesKey("dual_usage_refresh_requested_at")
private const val REFRESHING_TIMEOUT_SECONDS = 90L

/**
 * Layout decisions from the widget's actual size in dp. Every size a launcher can give is
 * handled: sections go side by side when the widget is wide (foldables/tablets) or very short
 * (a 1-row strip); captions, the "Updated" time and label widths shrink away as space runs out.
 */
internal data class DualUsageLayout(
    /** Very small (e.g. 2x1 / 3x1): one text line per provider, no bars. */
    val mini: Boolean,
    val sideBySide: Boolean,
    val paddingH: Float,
    val paddingV: Float,
    val gap: Float,
    val labelWidth: Float,
    val percentWidth: Float,
    val barWidth: Float,
    val showCaptions: Boolean,
    val showUpdated: Boolean,
    val showHeaderIcon: Boolean,
    val rowSpacing: Float,
    val nameSize: TextUnit,
    val labelSize: TextUnit,
    val percentSize: TextUnit,
) {
    companion object {
        private const val HEADER_HEIGHT = 16f
        private const val BAR_ROW_HEIGHT = 16f
        private const val CAPTION_HEIGHT = 12f
        private const val MIN_SECTION_HEIGHT = 44f
        private const val MIN_SIDE_BY_SIDE_COLUMN = 130f

        fun from(size: DpSize): DualUsageLayout {
            val width = size.width.value.coerceAtLeast(1f)
            val height = size.height.value.coerceAtLeast(1f)
            val paddingH = if (width < 160f) 8f else 14f
            val paddingV = if (height < 90f) 6f else 10f
            val gap = if (height < 90f || width < 160f) 4f else 10f
            val sideBySide = width >= 440f || height < 100f
            val contentW = width - paddingH * 2
            val contentH = height - paddingV * 2
            val columnW = if (sideBySide) (contentW - gap) / 2f else contentW
            val sectionH = if (sideBySide) contentH else (contentH - gap) / 2f
            // Not enough room for a header + two bar rows per provider: fall back to text lines.
            val mini = sectionH < MIN_SECTION_HEIGHT || (sideBySide && columnW < MIN_SIDE_BY_SIDE_COLUMN)
            val showCaptions = sectionH >= HEADER_HEIGHT + 2 * (BAR_ROW_HEIGHT + CAPTION_HEIGHT) && columnW >= 170f
            val narrow = columnW < 150f
            val labelWidth = if (narrow) 22f else 34f
            val percentWidth = if (narrow) 32f else 44f
            return DualUsageLayout(
                mini = mini,
                sideBySide = sideBySide,
                paddingH = paddingH,
                paddingV = paddingV,
                gap = gap,
                labelWidth = labelWidth,
                percentWidth = percentWidth,
                barWidth = (columnW - labelWidth - percentWidth).coerceAtLeast(16f),
                showCaptions = showCaptions,
                showUpdated = columnW >= 200f,
                showHeaderIcon = columnW >= 120f,
                rowSpacing = if (sectionH < HEADER_HEIGHT + 2 * BAR_ROW_HEIGHT + 6f) 1f else if (showCaptions) 5f else 3f,
                nameSize = if (narrow) 11.sp else 12.sp,
                labelSize = if (narrow) 9.sp else 10.sp,
                percentSize = when {
                    narrow -> 11.sp
                    showCaptions -> 15.sp
                    else -> 13.sp
                },
            )
        }
    }
}

@Composable
internal fun DualUsageWidgetContent(
    context: Context,
    state: DualUsageWidgetState,
    size: DpSize,
    now: Instant,
    refreshing: Boolean = false,
) {
    val layout = DualUsageLayout.from(size)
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
        val contentModifier = GlanceModifier.fillMaxSize()
            .padding(horizontal = layout.paddingH.dp, vertical = layout.paddingV.dp)
        if (layout.mini) {
            Column(modifier = contentModifier, verticalAlignment = Alignment.Vertical.CenterVertically) {
                MiniProviderLine(context, Provider.Codex, state.codex, now, refreshButton = refreshing)
                Spacer(GlanceModifier.height(2.dp))
                MiniProviderLine(context, Provider.Claude, state.claude, now, refreshButton = null)
            }
        } else if (layout.sideBySide) {
            Row(modifier = contentModifier, verticalAlignment = Alignment.Vertical.CenterVertically) {
                ProviderSection(context, Provider.Codex, state.codex, layout, now, refreshButton = null)
                Spacer(GlanceModifier.width(layout.gap.dp))
                ProviderSection(context, Provider.Claude, state.claude, layout, now, refreshButton = refreshing)
            }
        } else {
            Column(modifier = contentModifier, verticalAlignment = Alignment.Vertical.CenterVertically) {
                ProviderSection(context, Provider.Codex, state.codex, layout, now, refreshButton = refreshing)
                Spacer(GlanceModifier.height(layout.gap.dp))
                ProviderSection(context, Provider.Claude, state.claude, layout, now, refreshButton = null)
            }
        }
    }
}

private enum class Provider(val nameRes: Int) {
    Codex(R.string.dual_widget_codex),
    Claude(R.string.dual_widget_claude);

    val iconRes: Int?
        get() = when (this) {
            Codex -> ProviderRegistry.iconFor(ProviderRegistry.CODEX)
            Claude -> ProviderRegistry.iconFor(ProviderRegistry.CLAUDE)
        }
}

/** [refreshButton]: null = no button in this header; otherwise whether a refresh is in flight. */
@Composable
private fun ProviderSection(
    context: Context,
    provider: Provider,
    row: DualUsageRow,
    layout: DualUsageLayout,
    now: Instant,
    refreshButton: Boolean?,
) {
    val columnWidth = layout.labelWidth + layout.barWidth + layout.percentWidth
    val base = GlanceModifier.width(columnWidth.dp)
    val sectionModifier = if (row.status == DualUsageRowStatus.NotConnected) {
        base.clickable(actionStartActivity(launchIntent(context, CodexMeterLaunchDestination.AddAccount)))
    } else {
        base
    }
    Column(modifier = sectionModifier) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
            val icon = provider.iconRes
            if (icon != null && layout.showHeaderIcon) {
                Image(
                    provider = ImageProvider(icon),
                    contentDescription = null,
                    modifier = GlanceModifier.size(12.dp),
                    colorFilter = ColorFilter.tint(DualTextProvider),
                )
                Spacer(GlanceModifier.width(5.dp))
            }
            Text(
                text = context.getString(provider.nameRes),
                style = TextStyle(color = DualTextProvider, fontSize = layout.nameSize, fontWeight = FontWeight.Bold),
                maxLines = 1,
            )
            Spacer(GlanceModifier.defaultWeight())
            val note = when {
                refreshButton == true -> context.getString(R.string.dual_widget_refreshing)
                row.status == DualUsageRowStatus.NeedsLogin -> context.getString(R.string.dual_widget_needs_login)
                layout.showUpdated -> row.updatedNote(context)
                else -> ""
            }
            if (note.isNotEmpty()) {
                Text(
                    text = note,
                    style = TextStyle(color = DualMutedProvider, fontSize = 9.sp, textAlign = TextAlign.End),
                    maxLines = 1,
                )
            }
            if (refreshButton != null) {
                Box(
                    modifier = GlanceModifier.size(26.dp).clickable(actionRunCallback<DualUsageRefreshAction>()),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_action_refresh),
                        contentDescription = context.getString(R.string.dual_widget_refresh),
                        modifier = GlanceModifier.size(14.dp),
                        colorFilter = ColorFilter.tint(if (refreshButton) DualMutedProvider else DualTextProvider),
                    )
                }
            }
        }
        when (row.status) {
            DualUsageRowStatus.NotConnected -> StatusLine(context.getString(R.string.dual_widget_not_connected))
            DualUsageRowStatus.NoData -> StatusLine(context.getString(R.string.dual_widget_no_data))
            DualUsageRowStatus.NeedsLogin, DualUsageRowStatus.Ok -> {
                row.fiveHour?.let { BarRow(context, context.getString(R.string.dual_widget_5h), it, layout, now) }
                row.weekly?.let { BarRow(context, context.getString(R.string.dual_widget_week), it, layout, now) }
            }
        }
    }
}

/** Tiny-widget line: "Codex   62%  80%" (5h left, week left), colour by pace. */
@Composable
private fun MiniProviderLine(
    context: Context,
    provider: Provider,
    row: DualUsageRow,
    now: Instant,
    refreshButton: Boolean?,
) {
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
        Text(
            text = context.getString(provider.nameRes),
            style = TextStyle(color = DualTextProvider, fontSize = 11.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
        Spacer(GlanceModifier.defaultWeight())
        when (row.status) {
            DualUsageRowStatus.NotConnected, DualUsageRowStatus.NoData -> Text(
                text = "—",
                style = TextStyle(color = DualMutedProvider, fontSize = 11.sp),
            )
            else -> listOfNotNull(row.fiveHour, row.weekly).forEach { bar ->
                val reading = bar.paceAt(now)
                Text(
                    text = context.getString(R.string.widget_percent_format, reading.remainingPercent),
                    modifier = GlanceModifier.padding(start = 6.dp),
                    style = TextStyle(
                        color = reading.tone.percentProvider(),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
        }
        if (refreshButton != null) {
            Box(
                modifier = GlanceModifier.size(22.dp).clickable(actionRunCallback<DualUsageRefreshAction>()),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_action_refresh),
                    contentDescription = context.getString(R.string.dual_widget_refresh),
                    modifier = GlanceModifier.size(12.dp),
                    colorFilter = ColorFilter.tint(if (refreshButton) DualMutedProvider else DualTextProvider),
                )
            }
        }
    }
}

@Composable
private fun StatusLine(text: String) {
    Text(
        text = text,
        modifier = GlanceModifier.padding(top = 2.dp),
        style = TextStyle(color = DualMutedProvider, fontSize = 10.sp),
        maxLines = 2,
    )
}

@Composable
private fun BarRow(
    context: Context,
    label: String,
    bar: DualUsageBar,
    layout: DualUsageLayout,
    now: Instant,
) {
    val reading = bar.paceAt(now)
    val bitmap = DualUsageBarRenderer.render(
        context = context,
        widthDp = layout.barWidth,
        remainingPercent = reading.remainingPercent,
        expectedRemainingPercent = reading.expectedRemainingPercent,
        tone = reading.tone,
    )
    Row(
        modifier = GlanceModifier.fillMaxWidth().padding(top = layout.rowSpacing.dp),
        verticalAlignment = Alignment.Vertical.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = GlanceModifier.width(layout.labelWidth.dp),
            style = TextStyle(color = DualMutedProvider, fontSize = layout.labelSize, fontWeight = FontWeight.Medium),
            maxLines = 1,
        )
        Column(modifier = GlanceModifier.width(layout.barWidth.dp)) {
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = null,
                modifier = GlanceModifier.width(layout.barWidth.dp).height(DualUsageBarRenderer.totalHeightDp.dp),
                contentScale = ContentScale.FillBounds,
            )
            if (layout.showCaptions) {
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
            modifier = GlanceModifier.width(layout.percentWidth.dp),
            style = TextStyle(
                color = reading.tone.percentProvider(),
                fontSize = layout.percentSize,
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

private fun DualUsageRow.updatedNote(context: Context): String =
    fetchedAtEpochSeconds?.let {
        context.getString(R.string.dual_widget_updated_format, Instant.ofEpochSecond(it).formatClock(context))
    }.orEmpty()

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
