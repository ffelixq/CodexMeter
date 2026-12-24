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
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.background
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
import androidx.glance.layout.fillMaxHeight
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
import java.util.Locale

/**
 * Combined home-screen widget for Codex and Claude.
 *
 * Bars start full and drain as quota is used, with a pace line showing where you'd be at an even
 * burn rate and a caption like "1.8× pace". What's shown depends on size and on which providers
 * are signed in (see [DualUsageLayout]):
 *  - small (e.g. 4x1): both providers' 5h bars, or one provider's 5h + week bars
 *  - large (e.g. 4x2+): every connected provider with 5h + week bars
 * Long-press → widget settings switches between bars and big numbers ([DualUsageStyle]).
 * Data comes from the refresh pipeline (see [refreshAll]); this class never fetches.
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
                style = prefs.dualUsageStyle(),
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

internal val DUAL_USAGE_STATE_KEY = stringPreferencesKey("dual_usage_state_json")
internal val DUAL_USAGE_STYLE_KEY = stringPreferencesKey("dual_usage_style")
private val DUAL_USAGE_REFRESH_REQUESTED_KEY = longPreferencesKey("dual_usage_refresh_requested_at")
private const val REFRESHING_TIMEOUT_SECONDS = 90L

internal fun Preferences.dualUsageStyle(): DualUsageStyle =
    this[DUAL_USAGE_STYLE_KEY]?.let { raw -> DualUsageStyle.entries.firstOrNull { it.name == raw } }
        ?: DualUsageStyle.Bars

// region Layout planning (pure, unit-tested)

internal enum class DualUsageMode {
    /** One line per limit, no headers: 4x1 / 3x1 / 2x1 and other short widgets. */
    Compact,

    /** A header per provider with its 5h and week limits: 4x2 and bigger. */
    Full,
}

/**
 * Every size decision, from the widget's real size in dp and how many providers are shown.
 * Compact: both providers' 5h limits (or one provider's 5h + week), one line each.
 * Full: each provider gets a header plus 5h and week; side by side when the widget is wide.
 */
internal data class DualUsageLayout(
    val mode: DualUsageMode,
    val sideBySide: Boolean,
    val paddingH: Float,
    val paddingV: Float,
    /** Width of the label/icon in front of each bar. */
    val leadWidth: Float,
    /** Width of one bar, or of one number cell in Numbers style. */
    val barWidth: Float,
    val showCaptions: Boolean,
    val showUpdated: Boolean,
    /** Numbers style is shorter than two bar rows, so its captions fit sooner. */
    val showNumberCaptions: Boolean = showCaptions,
    /** Width of the refresh tap area; narrower only on the tiniest widgets. */
    val refreshWidth: Float = REFRESH_WIDTH,
) {
    companion object {
        /** Tap area of the refresh button; the icon itself stays 15dp. */
        const val REFRESH_WIDTH = 44f
        const val SECTION_GAP = 8f
        private const val HEADER_HEIGHT = 26f
        private const val CAPTION_HEIGHT = 12f
        private const val NUMBER_ROW_HEIGHT = 30f
        private val ROW_HEIGHT = DualUsageBarRenderer.totalHeightDp + 4f

        fun from(size: DpSize, sectionCount: Int): DualUsageLayout {
            val sections = sectionCount.coerceIn(1, 2)
            val width = size.width.value.coerceAtLeast(1f)
            val height = size.height.value.coerceAtLeast(1f)
            val paddingH = if (width < 160f) 10f else 14f
            val paddingV = if (height < 90f) 7f else 11f
            val contentW = width - paddingH * 2
            val contentH = height - paddingV * 2

            val sideBySide = sections == 2 && width >= 440f
            val stackedSections = if (sideBySide) 1 else sections
            val fullNoCaptions = stackedSections * (HEADER_HEIGHT + 2 * ROW_HEIGHT) +
                (stackedSections - 1) * SECTION_GAP
            val fullWithCaptions = stackedSections * (HEADER_HEIGHT + 2 * (ROW_HEIGHT + CAPTION_HEIGHT)) +
                (stackedSections - 1) * SECTION_GAP

            return if (contentH >= fullNoCaptions) {
                val columnW = if (sideBySide) (contentW - SECTION_GAP) / 2f else contentW
                val lead = 26f
                DualUsageLayout(
                    mode = DualUsageMode.Full,
                    sideBySide = sideBySide,
                    paddingH = paddingH,
                    paddingV = paddingV,
                    leadWidth = lead,
                    barWidth = (columnW - lead).coerceAtLeast(MIN_BAR),
                    showCaptions = contentH >= fullWithCaptions,
                    showUpdated = columnW >= 210f,
                    showNumberCaptions = contentH >= stackedSections * (HEADER_HEIGHT + NUMBER_ROW_HEIGHT + CAPTION_HEIGHT) +
                        (stackedSections - 1) * SECTION_GAP,
                )
            } else {
                // Two providers: icon in front of each 5h bar. One provider: "5h" / "7d" labels.
                val lead = if (sections == 2) 20f else 30f
                val refresh = if (contentW < NARROW_CONTENT_WIDTH) NARROW_REFRESH_WIDTH else REFRESH_WIDTH
                DualUsageLayout(
                    mode = DualUsageMode.Compact,
                    sideBySide = false,
                    paddingH = paddingH,
                    paddingV = paddingV,
                    leadWidth = lead,
                    barWidth = (contentW - lead - refresh - 4f).coerceAtLeast(MIN_BAR),
                    showCaptions = contentH >= 2 * ROW_HEIGHT + CAPTION_HEIGHT,
                    showUpdated = false,
                    refreshWidth = refresh,
                )
            }
        }

        private const val MIN_BAR = 24f
        private const val NARROW_CONTENT_WIDTH = 140f
        private const val NARROW_REFRESH_WIDTH = 32f
    }
}

// endregion

private enum class Provider(val nameRes: Int) {
    Codex(R.string.dual_widget_codex),
    Claude(R.string.dual_widget_claude);

    val iconRes: Int?
        get() = when (this) {
            Codex -> ProviderRegistry.iconFor(ProviderRegistry.CODEX)
            Claude -> ProviderRegistry.iconFor(ProviderRegistry.CLAUDE)
        }
}

private data class Section(val provider: Provider, val row: DualUsageRow)

/** One limit to draw: which provider, which window, and its data (null = not available). */
private data class Limit(val provider: Provider, val isWeekly: Boolean, val bar: DualUsageBar?, val row: DualUsageRow)

/** Signed-in providers only; if neither is signed in, both are shown as "not connected". */
private fun DualUsageWidgetState.sections(): List<Section> {
    val all = listOf(Section(Provider.Codex, codex), Section(Provider.Claude, claude))
    val connected = all.filter { it.row.status != DualUsageRowStatus.NotConnected }
    return connected.ifEmpty { all }
}

@Composable
internal fun DualUsageWidgetContent(
    context: Context,
    state: DualUsageWidgetState,
    size: DpSize,
    now: Instant,
    style: DualUsageStyle = DualUsageStyle.Bars,
    refreshing: Boolean = false,
) {
    val sections = state.sections()
    val layout = DualUsageLayout.from(size, sections.size)
    val nothingConnected = sections.all { it.row.status == DualUsageRowStatus.NotConnected }
    val tapTarget = if (nothingConnected) CodexMeterLaunchDestination.AddAccount else CodexMeterLaunchDestination.Home
    Box(
        modifier = GlanceModifier.fillMaxSize().clickable(actionStartActivity(launchIntent(context, tapTarget))),
    ) {
        Image(
            provider = ImageProvider(R.drawable.widget_glass_xml),
            contentDescription = null,
            modifier = GlanceModifier.fillMaxSize(),
            contentScale = ContentScale.FillBounds,
        )
        val contentModifier = GlanceModifier.fillMaxSize()
            .padding(horizontal = layout.paddingH.dp, vertical = layout.paddingV.dp)
        when {
            nothingConnected -> NotConnectedContent(context, contentModifier, refreshing)
            layout.mode == DualUsageMode.Compact -> CompactContent(context, sections, layout, style, now, refreshing, contentModifier)
            else -> FullContent(context, sections, layout, style, now, refreshing, contentModifier)
        }
    }
}

@Composable
private fun NotConnectedContent(context: Context, modifier: GlanceModifier, refreshing: Boolean) {
    Row(modifier = modifier, verticalAlignment = Alignment.Vertical.CenterVertically) {
        Text(
            text = context.getString(R.string.dual_widget_not_connected),
            modifier = GlanceModifier.defaultWeight(),
            style = TextStyle(color = DualMutedProvider, fontSize = 11.sp),
            maxLines = 2,
        )
        RefreshButton(context, refreshing, fillHeight = true)
    }
}

// region Compact (4x1 and other short sizes)

@Composable
private fun CompactContent(
    context: Context,
    sections: List<Section>,
    layout: DualUsageLayout,
    style: DualUsageStyle,
    now: Instant,
    refreshing: Boolean,
    modifier: GlanceModifier,
) {
    val limits = if (sections.size == 2) {
        sections.map { Limit(it.provider, isWeekly = false, bar = it.row.fiveHour, row = it.row) }
    } else {
        val only = sections.first()
        listOf(
            Limit(only.provider, isWeekly = false, bar = only.row.fiveHour, row = only.row),
            Limit(only.provider, isWeekly = true, bar = only.row.weekly, row = only.row),
        )
    }
    val labelByIcon = sections.size == 2
    Row(modifier = modifier, verticalAlignment = Alignment.Vertical.CenterVertically) {
        Column(modifier = GlanceModifier.defaultWeight(), verticalAlignment = Alignment.Vertical.CenterVertically) {
            when (style) {
                DualUsageStyle.Bars -> {
                    limits.forEachIndexed { index, limit ->
                        if (index > 0) Spacer(GlanceModifier.height(4.dp))
                        Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
                            LimitLead(context, limit, labelByIcon, layout.leadWidth)
                            LimitBar(context, limit, layout.barWidth, now)
                        }
                    }
                    if (layout.showCaptions) {
                        Text(
                            text = if (refreshing) {
                                context.getString(R.string.dual_widget_refreshing)
                            } else {
                                compactCaption(context, limits, labelByIcon, now, withNames = layout.barWidth >= NAMED_CAPTION_MIN_BAR)
                            },
                            modifier = GlanceModifier.padding(top = 3.dp),
                            style = TextStyle(color = DualMutedProvider, fontSize = 9.sp),
                            maxLines = 1,
                        )
                    }
                }
                DualUsageStyle.Numbers -> {
                    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                        limits.forEachIndexed { index, limit ->
                            if (index > 0) NumberDivider()
                            NumberCell(
                                context = context,
                                limit = limit,
                                labelByIcon = labelByIcon,
                                now = now,
                                showCaption = layout.showCaptions,
                                modifier = GlanceModifier.defaultWeight(),
                            )
                        }
                    }
                }
            }
        }
        Spacer(GlanceModifier.width(4.dp))
        RefreshButton(context, refreshing, widthDp = layout.refreshWidth.toInt(), fillHeight = true)
    }
}

/** Narrow widgets drop the names from the caption: "1.8× pace · on pace" (same order as the bars). */
private const val NAMED_CAPTION_MIN_BAR = 170f

/** "Codex 1.8× pace · Claude on pace", or for one provider "5h 1.8× pace · 7d on pace". */
private fun compactCaption(
    context: Context,
    limits: List<Limit>,
    labelByIcon: Boolean,
    now: Instant,
    withNames: Boolean,
): String =
    limits.joinToString(" · ") { limit ->
        val name = if (!withNames) {
            ""
        } else if (labelByIcon) {
            context.getString(limit.provider.nameRes)
        } else {
            context.getString(if (limit.isWeekly) R.string.dual_widget_week_short else R.string.dual_widget_5h)
        }
        val pace = when {
            limit.row.isError -> limit.row.errorShort(context)
            limit.bar == null -> context.getString(R.string.dual_widget_no_data)
            else -> limit.bar.paceAt(now).paceText(context)
                ?: limit.bar.paceAt(now).resetText(context)
                ?: ""
        }
        "$name $pace".trim()
    }

// endregion

// region Full (4x2 and bigger)

@Composable
private fun FullContent(
    context: Context,
    sections: List<Section>,
    layout: DualUsageLayout,
    style: DualUsageStyle,
    now: Instant,
    refreshing: Boolean,
    modifier: GlanceModifier,
) {
    if (layout.sideBySide) {
        Row(modifier = modifier, verticalAlignment = Alignment.Vertical.CenterVertically) {
            sections.forEachIndexed { index, section ->
                if (index > 0) Spacer(GlanceModifier.width(DualUsageLayout.SECTION_GAP.dp))
                Box(modifier = GlanceModifier.defaultWeight()) {
                    FullSection(context, section, layout, style, now, refreshButton = if (index == sections.lastIndex) refreshing else null)
                }
            }
        }
    } else {
        Column(modifier = modifier, verticalAlignment = Alignment.Vertical.CenterVertically) {
            sections.forEachIndexed { index, section ->
                if (index > 0) Spacer(GlanceModifier.height(DualUsageLayout.SECTION_GAP.dp))
                FullSection(context, section, layout, style, now, refreshButton = if (index == 0) refreshing else null)
            }
        }
    }
}

/** [refreshButton]: null = no button in this header; otherwise whether a refresh is running. */
@Composable
private fun FullSection(
    context: Context,
    section: Section,
    layout: DualUsageLayout,
    style: DualUsageStyle,
    now: Instant,
    refreshButton: Boolean?,
) {
    val row = section.row
    val sectionModifier = when {
        row.status == DualUsageRowStatus.NotConnected -> GlanceModifier.fillMaxWidth()
            .clickable(actionStartActivity(launchIntent(context, CodexMeterLaunchDestination.AddAccount)))
        row.isError -> GlanceModifier.fillMaxWidth()
            .clickable(actionStartActivity(launchIntent(context, row.fixDestination())))
        else -> GlanceModifier.fillMaxWidth()
    }
    Column(modifier = sectionModifier) {
        Row(
            modifier = GlanceModifier.fillMaxWidth().height(26.dp),
            verticalAlignment = Alignment.Vertical.CenterVertically,
        ) {
            ProviderIcon(section.provider, 13)
            Spacer(GlanceModifier.width(5.dp))
            Text(
                text = context.getString(section.provider.nameRes),
                style = TextStyle(color = DualTextProvider, fontSize = 12.sp, fontWeight = FontWeight.Bold),
                maxLines = 1,
            )
            Spacer(GlanceModifier.defaultWeight())
            val note = when {
                refreshButton == true -> context.getString(R.string.dual_widget_refreshing)
                row.isError -> context.getString(R.string.dual_widget_error_header)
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
            if (refreshButton != null) RefreshButton(context, refreshButton, widthDp = 44, heightDp = 26)
        }
        when (row.status) {
            DualUsageRowStatus.NotConnected -> StatusLine(context.getString(R.string.dual_widget_not_connected_one))
            DualUsageRowStatus.NoData -> StatusLine(context.getString(R.string.dual_widget_no_data))
            DualUsageRowStatus.Error, DualUsageRowStatus.NeedsLogin -> ErrorMessage(context, section.provider, row)
            DualUsageRowStatus.Ok -> {
                val limits = listOf(
                    Limit(section.provider, isWeekly = false, bar = row.fiveHour, row = row),
                    Limit(section.provider, isWeekly = true, bar = row.weekly, row = row),
                )
                when (style) {
                    DualUsageStyle.Bars -> limits.forEach { limit ->
                        Row(
                            modifier = GlanceModifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.Vertical.Top,
                        ) {
                            LimitLead(context, limit, labelByIcon = false, widthDp = layout.leadWidth)
                            Column {
                                LimitBar(context, limit, layout.barWidth, now)
                                if (layout.showCaptions) {
                                    Text(
                                        text = limit.bar?.paceAt(now)?.fullCaption(context)
                                            ?: context.getString(R.string.dual_widget_no_data),
                                        style = TextStyle(color = DualMutedProvider, fontSize = 9.sp),
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    DualUsageStyle.Numbers -> Row(
                        modifier = GlanceModifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.Vertical.CenterVertically,
                    ) {
                        limits.forEachIndexed { index, limit ->
                            if (index > 0) NumberDivider()
                            NumberCell(
                                context = context,
                                limit = limit,
                                labelByIcon = false,
                                now = now,
                                showCaption = layout.showNumberCaptions,
                                modifier = GlanceModifier.defaultWeight(),
                            )
                        }
                    }
                }
            }
        }
    }
}

// endregion

// region Shared pieces

@Composable
private fun LimitLead(context: Context, limit: Limit, labelByIcon: Boolean, widthDp: Float) {
    Row(modifier = GlanceModifier.width(widthDp.dp), verticalAlignment = Alignment.Vertical.CenterVertically) {
        if (labelByIcon) {
            ProviderIcon(limit.provider, 14)
        } else {
            Text(
                text = context.getString(if (limit.isWeekly) R.string.dual_widget_week_short else R.string.dual_widget_5h),
                style = TextStyle(color = DualMutedProvider, fontSize = 10.sp, fontWeight = FontWeight.Medium),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LimitBar(context: Context, limit: Limit, widthDp: Float, now: Instant) {
    if (limit.row.isError) {
        // No stale bar: say what's wrong, and tapping it goes to the fix.
        Box(
            modifier = GlanceModifier.width(widthDp.dp).height(DualUsageBarRenderer.totalHeightDp.dp)
                .clickable(actionStartActivity(launchIntent(context, limit.row.fixDestination()))),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = "⚠ " + limit.row.errorShort(context) + " · " + context.getString(limit.row.fixHintRes()),
                style = TextStyle(color = DualErrorProvider, fontSize = 10.sp, fontWeight = FontWeight.Bold),
                maxLines = 1,
            )
        }
        return
    }
    val bar = limit.bar
    if (bar == null) {
        Box(
            modifier = GlanceModifier.width(widthDp.dp).height(DualUsageBarRenderer.totalHeightDp.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = context.getString(R.string.dual_widget_no_data),
                style = TextStyle(color = DualMutedProvider, fontSize = 9.sp),
                maxLines = 1,
            )
        }
        return
    }
    val reading = bar.paceAt(now)
    val bitmap = DualUsageBarRenderer.render(
        context = context,
        widthDp = widthDp,
        remainingPercent = reading.remainingPercent,
        expectedRemainingPercent = reading.expectedRemainingPercent,
        tone = reading.tone,
        resetLabel = reading.secondsUntilReset?.let {
            if (widthDp >= FULL_RESET_LABEL_MIN_BAR) formatResetDuration(it) else formatResetDurationShort(it)
        },
    )
    Image(
        provider = ImageProvider(bitmap),
        contentDescription = context.getString(R.string.dual_widget_left_format, reading.remainingPercent),
        modifier = GlanceModifier.width(widthDp.dp).height(DualUsageBarRenderer.totalHeightDp.dp),
        contentScale = ContentScale.FillBounds,
    )
}

/** Numbers style: label/icon, big "62%" coloured by pace, optional pace caption underneath. */
@Composable
private fun NumberCell(
    context: Context,
    limit: Limit,
    labelByIcon: Boolean,
    now: Instant,
    showCaption: Boolean,
    modifier: GlanceModifier,
) {
    if (limit.row.isError) {
        Column(
            modifier = modifier.clickable(actionStartActivity(launchIntent(context, limit.row.fixDestination()))),
            horizontalAlignment = Alignment.Horizontal.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
                if (labelByIcon) {
                    ProviderIcon(limit.provider, 12)
                    Spacer(GlanceModifier.width(4.dp))
                }
                Text(
                    text = "⚠",
                    style = TextStyle(color = DualErrorProvider, fontSize = 18.sp, fontWeight = FontWeight.Bold),
                )
            }
            Text(
                text = limit.row.errorShort(context),
                style = TextStyle(color = DualErrorProvider, fontSize = 9.sp, textAlign = TextAlign.Center),
                maxLines = 1,
            )
        }
        return
    }
    val reading = limit.bar?.paceAt(now)
    Column(modifier = modifier, horizontalAlignment = Alignment.Horizontal.CenterHorizontally) {
        Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
            if (labelByIcon) {
                ProviderIcon(limit.provider, 12)
                Spacer(GlanceModifier.width(4.dp))
            } else {
                Text(
                    text = context.getString(if (limit.isWeekly) R.string.dual_widget_week_short else R.string.dual_widget_5h),
                    style = TextStyle(color = DualMutedProvider, fontSize = 9.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                )
                Spacer(GlanceModifier.width(4.dp))
            }
            Text(
                text = reading?.let { context.getString(R.string.widget_percent_format, it.remainingPercent) } ?: "—",
                style = TextStyle(
                    color = reading?.tone?.percentProvider() ?: DualMutedProvider,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
        }
        if (reading != null) {
            val reset = reading.secondsUntilReset?.let { formatResetDuration(it) }
            val pace = if (showCaption) reading.paceText(context) else null
            Text(
                text = listOfNotNull(pace, reset?.let { "↻ $it" }).joinToString(" · "),
                style = TextStyle(color = DualMutedProvider, fontSize = 9.sp, textAlign = TextAlign.Center),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun NumberDivider() {
    Box(modifier = GlanceModifier.width(1.dp).height(28.dp).background(DualDividerProvider)) {}
}

@Composable
private fun ProviderIcon(provider: Provider, sizeDp: Int) {
    val icon = provider.iconRes ?: return
    Image(
        provider = ImageProvider(icon),
        contentDescription = null,
        modifier = GlanceModifier.size(sizeDp.dp),
        colorFilter = ColorFilter.tint(DualTextProvider),
    )
}

/**
 * Refresh icon with a much bigger invisible tap area than the icon, so it's easy to hit.
 * [fillHeight] lets the compact layout make the whole right-hand strip of the widget tappable.
 */
@Composable
private fun RefreshButton(
    context: Context,
    refreshing: Boolean,
    widthDp: Int = DualUsageLayout.REFRESH_WIDTH.toInt(),
    heightDp: Int = DualUsageLayout.REFRESH_WIDTH.toInt(),
    fillHeight: Boolean = false,
) {
    val area = if (fillHeight) {
        GlanceModifier.width(widthDp.dp).fillMaxHeight()
    } else {
        GlanceModifier.width(widthDp.dp).height(heightDp.dp)
    }
    Box(
        modifier = area.clickable(actionRunCallback<DualUsageRefreshAction>()),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_action_refresh),
            contentDescription = context.getString(R.string.dual_widget_refresh),
            modifier = GlanceModifier.size(15.dp),
            colorFilter = ColorFilter.tint(if (refreshing) DualMutedProvider else DualTextProvider),
        )
    }
}

/** Full-size error: the reason in plain words and what to do about it. */
@Composable
private fun ErrorMessage(context: Context, provider: Provider, row: DualUsageRow) {
    val name = context.getString(provider.nameRes)
    val detail = row.errorDetail ?: context.getString(R.string.dual_widget_error_detail_unknown)
    val text = when (row.errorReason ?: DualUsageErrorReason.SignInAgain) {
        DualUsageErrorReason.SignInAgain -> context.getString(R.string.dual_widget_error_signin_long, name)
        DualUsageErrorReason.RateLimited -> context.getString(R.string.dual_widget_error_rate_long, name)
        DualUsageErrorReason.ServerError -> context.getString(R.string.dual_widget_error_server_long, name, detail)
        DualUsageErrorReason.Offline -> context.getString(R.string.dual_widget_error_offline_long, name)
        DualUsageErrorReason.Unknown -> context.getString(R.string.dual_widget_error_unknown_long, name, detail)
    }
    Text(
        text = "⚠ $text",
        modifier = GlanceModifier.padding(top = 3.dp),
        style = TextStyle(color = DualErrorProvider, fontSize = 10.sp, fontWeight = FontWeight.Medium),
        maxLines = 3,
    )
}

private val DualUsageRow.isError: Boolean
    get() = status == DualUsageRowStatus.Error || status == DualUsageRowStatus.NeedsLogin

private fun DualUsageRow.effectiveReason(): DualUsageErrorReason =
    errorReason ?: DualUsageErrorReason.SignInAgain

/** Sign-in problems go to the add-account screen to sign in again; anything else opens the app. */
private fun DualUsageRow.fixDestination(): CodexMeterLaunchDestination =
    if (effectiveReason() == DualUsageErrorReason.SignInAgain) {
        CodexMeterLaunchDestination.AddAccount
    } else {
        CodexMeterLaunchDestination.Home
    }

private fun DualUsageRow.fixHintRes(): Int = when (effectiveReason()) {
    DualUsageErrorReason.SignInAgain -> R.string.dual_widget_error_hint_signin
    DualUsageErrorReason.Offline, DualUsageErrorReason.RateLimited, DualUsageErrorReason.ServerError ->
        R.string.dual_widget_error_hint_retry
    DualUsageErrorReason.Unknown -> R.string.dual_widget_error_hint_open
}

private fun DualUsageRow.errorShort(context: Context): String = context.getString(
    when (effectiveReason()) {
        DualUsageErrorReason.SignInAgain -> R.string.dual_widget_error_short_signin
        DualUsageErrorReason.RateLimited -> R.string.dual_widget_error_short_rate
        DualUsageErrorReason.ServerError -> R.string.dual_widget_error_short_server
        DualUsageErrorReason.Offline -> R.string.dual_widget_error_short_offline
        DualUsageErrorReason.Unknown -> R.string.dual_widget_error_short_unknown
    },
)

@Composable
private fun StatusLine(text: String) {
    Text(
        text = text,
        modifier = GlanceModifier.padding(top = 3.dp),
        style = TextStyle(color = DualMutedProvider, fontSize = 10.sp),
        maxLines = 2,
    )
}

// endregion

// region Text

/** "1.8× pace", "on pace", or null when there's no burn rate yet. */
private fun PaceReading.paceText(context: Context): String? {
    val rate = burnRate ?: return null
    return if (rate in ON_PACE_LOW..ON_PACE_HIGH) {
        context.getString(R.string.dual_widget_pace_on)
    } else {
        context.getString(R.string.dual_widget_pace_ratio_format, String.format(Locale.US, "%.1f", rate))
    }
}

private fun PaceReading.resetText(context: Context): String? =
    secondsUntilReset?.let { context.getString(R.string.dual_widget_reset_format, formatResetDuration(it)) }

/** Bars already show the reset countdown, so the caption is just the pace ("1.8× pace"). */
private fun PaceReading.fullCaption(context: Context): String =
    paceText(context) ?: resetText(context).orEmpty()

/** Bars narrower than this show "2h" instead of "2h 14m". */
private const val FULL_RESET_LABEL_MIN_BAR = 120f

private const val ON_PACE_LOW = 0.9
private const val ON_PACE_HIGH = 1.1

private fun DualUsageRow.updatedNote(context: Context): String =
    fetchedAtEpochSeconds?.let {
        context.getString(R.string.dual_widget_updated_format, Instant.ofEpochSecond(it).formatClock(context))
    }.orEmpty()

private fun Instant.formatClock(context: Context): String {
    // Always 12-hour ("3:55 PM"), even when the phone is set to 24-hour time.
    val locale = context.resources.configuration.locales[0]
    val pattern = DateFormat.getBestDateTimePattern(locale, "hm")
    return DateTimeFormatter.ofPattern(pattern, locale).withZone(ZoneId.systemDefault()).format(this)
}

// endregion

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
    ColorProvider(day = Color(0x99151821), night = Color(0xCCFFFFFF))
private val DualDividerProvider: UnitColorProvider =
    ColorProvider(day = Color(0x336A86B0), night = Color(0x55B9D8FF))
private val DualErrorProvider: UnitColorProvider =
    ColorProvider(day = Color(0xFFC81E1E), night = Color(0xFFFF8A8A))
