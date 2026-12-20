package com.kmnexus.codexmeter.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.kmnexus.codexmeter.R
import com.kmnexus.codexmeter.ui.theme.CodexMeterTheme
import kotlinx.coroutines.runBlocking

/**
 * Settings for one "AI usage" widget: bars or numbers. Opened when the widget is added
 * (optional, defaults to bars) and from long-press → widget settings.
 */
class DualUsageWidgetConfigurationActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setDimAmount(DIM_AMOUNT)

        val appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val glanceId = runCatching {
            GlanceAppWidgetManager(this).getGlanceIdBy(appWidgetId)
        }.getOrNull()
        val current = glanceId?.let { id ->
            runCatching {
                runBlocking {
                    getAppWidgetState<Preferences>(this@DualUsageWidgetConfigurationActivity, PreferencesGlanceStateDefinition, id)
                }.dualUsageStyle()
            }.getOrNull()
        } ?: DualUsageStyle.Bars

        setContent {
            CodexMeterTheme {
                DualUsageStyleDialog(
                    initial = current,
                    onCancel = { finish() },
                    onSave = { style -> save(appWidgetId, style) },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
    }

    private fun save(appWidgetId: Int, style: DualUsageStyle) {
        runBlocking {
            runCatching {
                val glanceId = GlanceAppWidgetManager(this@DualUsageWidgetConfigurationActivity).getGlanceIdBy(appWidgetId)
                updateAppWidgetState(this@DualUsageWidgetConfigurationActivity, glanceId) { prefs ->
                    prefs[DUAL_USAGE_STYLE_KEY] = style.name
                }
                DualUsageWidget().update(this@DualUsageWidgetConfigurationActivity, glanceId)
            }
        }
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        finish()
    }

    private companion object {
        const val DIM_AMOUNT = 0.32f
    }
}

@Composable
private fun DualUsageStyleDialog(
    initial: DualUsageStyle,
    onCancel: () -> Unit,
    onSave: (DualUsageStyle) -> Unit,
) {
    var selected by remember { mutableStateOf(initial) }
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        tonalElevation = 6.dp,
        modifier = Modifier.widthIn(min = 280.dp, max = 360.dp),
    ) {
        Column(modifier = Modifier.padding(24.dp)) {
            Text(stringResource(R.string.dual_widget_config_title), style = MaterialTheme.typography.titleLarge)
            StyleOption(
                title = stringResource(R.string.dual_widget_style_bars),
                description = stringResource(R.string.dual_widget_style_bars_desc),
                selected = selected == DualUsageStyle.Bars,
                onClick = { selected = DualUsageStyle.Bars },
            )
            StyleOption(
                title = stringResource(R.string.dual_widget_style_numbers),
                description = stringResource(R.string.dual_widget_style_numbers_desc),
                selected = selected == DualUsageStyle.Numbers,
                onClick = { selected = DualUsageStyle.Numbers },
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.dual_widget_config_cancel)) }
                TextButton(onClick = { onSave(selected) }) { Text(stringResource(R.string.dual_widget_config_save)) }
            }
        }
    }
}

@Composable
private fun StyleOption(title: String, description: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .selectable(selected = selected, onClick = onClick),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.padding(start = 8.dp, top = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
