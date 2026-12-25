package pl.mzych.noxoairlog.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.POLLUTANT_KEYS
import pl.mzych.noxoairlog.data.POLLUTANT_LABELS
import pl.mzych.noxoairlog.data.ThemeMode
import pl.mzych.noxoairlog.ui.theme.NoxoAirLogTheme

/** Shown when a Right now widget is added or reconfigured: everything, or one value. */
class SensorPickerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        setResult(RESULT_CANCELED, result)   // back = the widget is not added
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        enableEdgeToEdge()
        val choices = listOf(null to "Everything") + POLLUTANT_KEYS.map { it to POLLUTANT_LABELS.getValue(it) } +
            listOf("temp_c" to "Temperature", "humidity_pct" to "Humidity")
        setContent {
            val dark = when (AppSettings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            NoxoAirLogTheme(darkTheme = dark, dynamicColor = AppSettings.dynamicColor) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState())) {
                        Text("Right now widget: what to show", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(24.dp))
                        choices.forEach { (key, label) ->
                            Text(label, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.fillMaxWidth().clickable { choose(widgetId, key, result) }.padding(horizontal = 24.dp, vertical = 16.dp))
                        }
                    }
                }
            }
        }
    }

    private fun choose(widgetId: Int, key: String?, result: Intent) {
        lifecycleScope.launch {
            val id = GlanceAppWidgetManager(this@SensorPickerActivity).getGlanceIdBy(widgetId)
            updateAppWidgetState(this@SensorPickerActivity, id) { if (key == null) it.remove(SENSOR_KEY) else it[SENSOR_KEY] = key }
            NowWidget().update(this@SensorPickerActivity, id)
            setResult(RESULT_OK, result)
            finish()
        }
    }
}
