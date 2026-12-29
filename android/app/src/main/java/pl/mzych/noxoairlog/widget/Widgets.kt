package pl.mzych.noxoairlog.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.Keep
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.unit.ColorProvider
import pl.mzych.noxoairlog.AppTab
import pl.mzych.noxoairlog.MainActivity
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.ThemeMode
import pl.mzych.noxoairlog.data.WarningKind
import pl.mzych.noxoairlog.data.dayVerdict
import pl.mzych.noxoairlog.data.hm
import pl.mzych.noxoairlog.hexColor
import pl.mzych.noxoairlog.minChartSpan
import pl.mzych.noxoairlog.pollutantIcon
import pl.mzych.noxoairlog.takeawayLook
import pl.mzych.noxoairlog.tierFace
import pl.mzych.noxoairlog.ui.theme.appColorScheme
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Which value a Right now widget shows; not set = everything. Kept per widget. */
val SENSOR_KEY = stringPreferencesKey("sensor")

/** The app's colours for the launcher's light and dark mode (the same scheme twice when Settings forces one). */
private class Look(private val light: ColorScheme, private val dark: ColorScheme) {
    fun of(role: ColorScheme.() -> Color): ColorProvider = ColorProvider(day = light.role(), night = dark.role())
}

private val LocalLook = staticCompositionLocalOf<Look> { error("Only inside a widget") }

/**
 * Common parts of all widgets: colours, last values, tap to open [tab]. They look like the app's cards.
 * Every subclass needs @Keep: Glance finds a widget by its class name, and the release build otherwise merges
 * the subclasses into one, so a refresh draws one widget's content in all of them.
 */
abstract class AirLogWidget(private val tab: AppTab) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    @Composable
    protected abstract fun Content(s: WidgetSnapshot, old: Boolean)

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetStore.load(context)
        provideContent {
            val mode = AppSettings.themeMode
            fun scheme(dark: Boolean) = appColorScheme(context, dark, AppSettings.dynamicColor)
            CompositionLocalProvider(LocalLook provides Look(scheme(mode == ThemeMode.DARK), scheme(mode != ThemeMode.LIGHT))) { Frame() }
        }
    }

    @Composable
    private fun Frame() {
        val open = Intent(Intent.ACTION_VIEW, Uri.parse("noxoairlog://${tab.name.lowercase()}"), LocalContext.current, MainActivity::class.java)
        // Values from the demo must not pass for real ones (and the other way round).
        val s = WidgetStore.snapshot?.takeIf { it.demo == AppSettings.demoMode }
        Box(
            GlanceModifier.fillMaxSize().background(role { surfaceContainer })
                .cornerRadius(android.R.dimen.system_app_widget_background_radius).clickable(actionStartActivity(open)),
        ) {
            when {
                !AppSettings.collectorSet -> Message("Set up in the app", null)
                s == null -> Message(if (WidgetStore.refreshing) "Loading…" else "No data yet", "")
                else -> Content(s, old = s.isOld(System.currentTimeMillis() / 1000))
            }
        }
    }
}

@Keep
class NowWidget : AirLogWidget(AppTab.NOW) {
    @Composable
    override fun Content(s: WidgetSnapshot, old: Boolean) {
        val chosen = currentState(SENSOR_KEY)?.let { key -> s.sensors.firstOrNull { it.key == key } }
        val size = LocalSize.current
        when {
            chosen != null -> OneSensor(chosen, s, old)
            size.width < 250.dp || size.height < 170.dp -> Hero(s, old, GlanceModifier.fillMaxSize(), withFooter = true)
            else -> Column(GlanceModifier.fillMaxSize().background(role { surface }).padding(8.dp)) {
                Hero(s, old, GlanceModifier.fillMaxWidth().height(62.dp).cornerRadius(22.dp), withFooter = false)
                // Seven values in two rows; the eighth place holds the reading time and the refresh button.
                s.sensors.chunked(4).forEachIndexed { r, row ->
                    Spacer(GlanceModifier.height(6.dp))
                    Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
                        row.forEachIndexed { i, sensor ->
                            if (i > 0) Spacer(GlanceModifier.width(6.dp))
                            SensorTile(sensor, old, GlanceModifier.defaultWeight())
                        }
                        if (r == 1) {
                            Spacer(GlanceModifier.width(6.dp))
                            Column(GlanceModifier.defaultWeight().fillMaxHeight(), Alignment.Vertical.CenterVertically, Alignment.Horizontal.CenterHorizontally) {
                                RefreshButton(30.dp)
                                FlexText(readTime(s.readAt), 11f, 500, role { onSurfaceVariant })
                            }
                        }
                    }
                }
            }
        }
    }

    /** Like the Air quality card on Now: filled with the tier's colour. */
    @Composable
    private fun Hero(s: WidgetSnapshot, old: Boolean, modifier: GlanceModifier, withFooter: Boolean) {
        val ink = if (old) role { onSurfaceVariant } else fixed(INK)
        Column(modifier.background(if (old) role { surfaceContainerHighest } else fixed(hexColor(s.tierColorHex))).padding(start = 16.dp, end = 10.dp)) {
            Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                Column(GlanceModifier.defaultWeight()) {
                    FlexText(s.tier, 24f, 700, ink, maxWidth = LocalSize.current.width - 100.dp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FlexText(if (withFooter) "" else "Dominant: ", 12f, 400, ink)
                        Icon(pollutantIcon(s.dominantKey), 14.dp, ink)
                        Spacer(GlanceModifier.width(3.dp))
                        FlexText(s.dominantLabel, 12f, 400, ink)
                    }
                }
                Box(GlanceModifier.size(44.dp).cornerRadius(22.dp).background(fixed(Color.White.copy(alpha = 0.28f))), Alignment.Center) {
                    Icon(tierFace(s.tier), 30.dp, ink)
                }
            }
            if (withFooter) Footer(readTime(s.readAt), ink)
        }
    }

    @Composable
    private fun SensorTile(sensor: WidgetSensor, old: Boolean, modifier: GlanceModifier) {
        Column(
            modifier.fillMaxHeight().background(role { surfaceContainer }).cornerRadius(16.dp).padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(sensorIcon(sensor.key), 14.dp, status(sensor.colorHex, old))
                Spacer(GlanceModifier.width(3.dp))
                FlexText(sensor.label, 11f, 500, role { onSurfaceVariant })
            }
            FlexText(sensor.value + if (sensor.key == "temp_c") "°" else if (sensor.key == "humidity_pct") "%" else "", 17f, 700, main(old))
        }
    }

    /** Like a sensor's card on Now: icon and name, value, status, and the last 6 h when there is room. */
    @Composable
    private fun OneSensor(sensor: WidgetSensor, s: WidgetSnapshot, old: Boolean) {
        val color = status(sensor.colorHex, old)
        Column(GlanceModifier.fillMaxSize().padding(start = 16.dp, top = 14.dp, end = 10.dp)) {
            Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconCircle(sensorIcon(sensor.key), 28.dp, sensor.colorHex, old)
                        Spacer(GlanceModifier.width(8.dp))
                        FlexText(sensor.label, 14f, 700, main(old))
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        FlexText(sensor.value, 32f, 700, main(old))
                        Spacer(GlanceModifier.width(4.dp))
                        FlexText(sensor.unit, 12f, 400, role { onSurfaceVariant }, GlanceModifier.padding(bottom = 5.dp))
                    }
                    FlexText(sensor.status, 12f, 500, role { onSurfaceVariant })
                }
                val chart = LocalSize.current.width - 170.dp
                if (chart >= 80.dp && sensor.history.count { it != null } >= 2) {
                    Spacer(GlanceModifier.defaultWeight())
                    Art(chart, 64.dp, color, null) { w, h, density -> sparkArt(sensor.history, minChartSpan(sensor.key), w, h, density) }
                    Spacer(GlanceModifier.width(8.dp))
                }
            }
            Footer(readTime(s.readAt))
        }
    }
}

@Keep
class StateWidget : AirLogWidget(AppTab.STATE) {
    /** Like the Maintenance cards on State. */
    @Composable
    override fun Content(s: WidgetSnapshot, old: Boolean) {
        if (s.upkeep.isEmpty()) return Message("No history yet", readTime(s.readAt))
        Column(GlanceModifier.fillMaxSize().padding(start = 14.dp, top = 10.dp, end = 10.dp)) {
            s.upkeep.forEach { line ->
                Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                    val (icon, name) = when (line.kind) {
                        WarningKind.WATER -> Icons.Rounded.WaterDrop to "Water tank"
                        WarningKind.FILTER -> Icons.Rounded.FilterAlt to "Filter"
                        else -> Icons.Rounded.CleaningServices to "Deep clean"
                    }
                    Ring(line.progress, 40.dp, line.colorHex, old) {
                        Icon(if (line.alert != null) Icons.Rounded.Error else icon, 18.dp, status(line.colorHex, old))
                    }
                    Spacer(GlanceModifier.width(12.dp))
                    Column {
                        val room = LocalSize.current.width - 80.dp
                        FlexText(listOf(name, line.amount).filter { it.isNotEmpty() }.joinToString(" · "), 12f, 500, role { onSurfaceVariant }, maxWidth = room)
                        FlexText(line.alert ?: line.headline, 15f, 600, if (line.alert != null && !old) role { error } else main(old), maxWidth = room)
                    }
                }
            }
            Footer(readTime(s.readAt))
        }
    }
}

@Keep
class GoodTodayWidget : AirLogWidget(AppTab.REPORTS) {
    @Composable
    override fun Content(s: WidgetSnapshot, old: Boolean) {
        val day = s.dayOn(LocalDate.now(REPORT_ZONE))
        Column(GlanceModifier.fillMaxSize().padding(start = 14.dp, top = 12.dp, end = 10.dp)) {
            FlexText("Good today", 14f, 700, main(old))
            Box(GlanceModifier.fillMaxWidth().defaultWeight(), Alignment.Center) {
                val ring = minOf(LocalSize.current.height - 78.dp, LocalSize.current.width - 40.dp, 110.dp)
                Ring((day?.goodPct ?: 0.0).toFloat() / 100, ring, GOOD, old) {
                    FlexText(day?.let { "%.0f%%".format(it.goodPct) } ?: "—", if (ring < 70.dp) 14f else 24f, 700, main(old))
                }
            }
            Footer(readTime(s.readAt))
        }
    }
}

@Keep
class ReportWidget : AirLogWidget(AppTab.REPORTS) {
    /** Like the score card on Reports, with its takeaways below when the widget is tall enough. */
    @Composable
    override fun Content(s: WidgetSnapshot, old: Boolean) {
        val day = s.dayOn(LocalDate.now(REPORT_ZONE)) ?: return Message("No readings today yet", readTime(s.readAt))
        val verdict = dayVerdict(day.goodPct, "day")
        val size = LocalSize.current
        val tall = size.height >= 290.dp && size.width >= 250.dp
        Column(GlanceModifier.fillMaxSize().padding(start = 16.dp, top = 14.dp, end = 10.dp)) {
            Row(if (tall) GlanceModifier.fillMaxWidth() else GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                Ring(day.goodPct.toFloat() / 100, 88.dp, GOOD, old) {
                    FlexText("%.0f%%".format(day.goodPct), 20f, 700, main(old))
                }
                Spacer(GlanceModifier.width(14.dp))
                val face = size.width >= 300.dp
                val room = size.width - if (face) 176.dp else 130.dp
                Column(GlanceModifier.defaultWeight()) {
                    FlexText(verdict.title, 22f, 600, main(old), maxWidth = room)
                    FlexText("of today in Good", 12f, 400, role { onSurfaceVariant }, maxWidth = room)
                    day.deltaPp?.let { d ->
                        val (arrow, hex) = if (abs(d) < 0.05) "=" to GREY else if (d > 0) "▲" to GOOD else "▼" to WORSE
                        Spacer(GlanceModifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(GlanceModifier.background(tint(hex, old)).cornerRadius(12.dp).padding(horizontal = 8.dp, vertical = 2.dp)) {
                                FlexText("$arrow %.1f pts".format(abs(d)), 12f, 600, status(hex, old))
                            }
                            Spacer(GlanceModifier.width(6.dp))
                            FlexText("vs yesterday", 11f, 400, role { onSurfaceVariant }, maxWidth = room - 80.dp)
                        }
                    }
                }
                if (face) {
                    Icon(tierFace(verdict.faceTier), 36.dp, if (old) role { onSurfaceVariant } else role { primary })
                    Spacer(GlanceModifier.width(8.dp))
                }
            }
            if (tall) Column(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AutoAwesome, 18.dp, role { primary })
                    Spacer(GlanceModifier.width(8.dp))
                    FlexText("Instant takeaways", 15f, 700, main(old))
                }
                day.takeaways.forEach { line ->
                    val (icon, color) = takeawayLook(line)
                    Row(GlanceModifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconCircle(icon, 26.dp, color, old)
                        Spacer(GlanceModifier.width(10.dp))
                        FlexText(line.text, 13f, 400, main(old), maxWidth = size.width - 72.dp, maxLines = 2)
                    }
                }
            }
            Footer(readTime(s.readAt))
        }
    }
}

val WIDGETS = listOf(NowWidget(), StateWidget(), GoodTodayWidget(), ReportWidget())

abstract class AirLogWidgetReceiver(override val glanceAppWidget: GlanceAppWidget) : GlanceAppWidgetReceiver() {
    /** First widget of this kind: it may need the history, which was not loaded so far. */
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        refreshWidgetsNow(context)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        // Only the periodic job here: a one-off job from onUpdate can set off another onUpdate, and so on.
        scheduleWidgetRefresh(context)
    }
}

class NowWidgetReceiver : AirLogWidgetReceiver(NowWidget())
class StateWidgetReceiver : AirLogWidgetReceiver(StateWidget())
class GoodTodayWidgetReceiver : AirLogWidgetReceiver(GoodTodayWidget())
class ReportWidgetReceiver : AirLogWidgetReceiver(ReportWidget())

// --- building blocks ---------------------------------------------------------------------------

private val INK = Color(0xFF0B1220)   // text on the tier colours, as on Now
private const val GOOD = "#22C55E"
private const val WORSE = "#EF4444"
private const val GREY = "#94A3B8"
private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

/** "14:05", or "24 Dec, 14:05" when the reading is not from today. */
private fun readTime(t: Long): String {
    val date = Instant.ofEpochSecond(t).atZone(REPORT_ZONE).toLocalDate()
    return if (date == LocalDate.now(REPORT_ZONE)) hm(t) else "${DAY.format(date)}, ${hm(t)}"
}

private fun sensorIcon(key: String): ImageVector = when (key) {
    "temp_c" -> Icons.Rounded.Thermostat
    "humidity_pct" -> Icons.Rounded.WaterDrop
    else -> pollutantIcon(key)
}

@Composable
private fun role(role: ColorScheme.() -> Color) = LocalLook.current.of(role)

private fun fixed(color: Color) = ColorProvider(day = color, night = color)

/** Main text: greyed out when the reading is old. */
@Composable
private fun main(old: Boolean) = if (old) role { onSurfaceVariant } else role { onSurface }

private fun status(hex: String, old: Boolean) = fixed(hexColor(if (old) GREY else hex))

/** The pale version of a status colour, behind icons and pills. */
private fun tint(hex: String, old: Boolean) = fixed(hexColor(if (old) GREY else hex).copy(alpha = 0.16f))

/** A picture of [width] × [height] in [color]; [draw] gets the size in pixels and the screen density. */
@Composable
private fun Art(
    width: Dp, height: Dp, color: ColorProvider, description: String?, modifier: GlanceModifier = GlanceModifier,
    draw: (w: Int, h: Int, density: Float) -> android.graphics.Bitmap,
) {
    val density = LocalContext.current.resources.displayMetrics.density
    Image(ImageProvider(draw((width.value * density).toInt(), (height.value * density).toInt(), density)), description,
        modifier.size(width, height), colorFilter = ColorFilter.tint(color))
}

/** Text in the app's typeface; screen readers get it as the picture's description. */
@Composable
private fun FlexText(
    text: String, sizeSp: Float, weight: Int, color: ColorProvider, modifier: GlanceModifier = GlanceModifier,
    maxWidth: Dp = LocalSize.current.width - 24.dp, maxLines: Int = 1,
) {
    if (text.isEmpty()) return
    val context = LocalContext.current
    val density = context.resources.displayMetrics.density
    val art = textArt(context, text, sizeSp, weight, (maxWidth.value * density).toInt(), maxLines)
    Box(modifier) {
        Image(ImageProvider(art), text, GlanceModifier.size((art.width / density).dp, (art.height / density).dp), colorFilter = ColorFilter.tint(color))
    }
}

@Composable
private fun Icon(icon: ImageVector, size: Dp, color: ColorProvider, description: String? = null) =
    Art(size, size, color, description) { w, _, _ -> iconArt(icon, w) }

@Composable
private fun IconCircle(icon: ImageVector, size: Dp, color: Color, old: Boolean) {
    val shown = if (old) hexColor(GREY) else color
    Box(GlanceModifier.size(size).cornerRadius(size / 2).background(fixed(shown.copy(alpha = 0.16f))), Alignment.Center) {
        Icon(icon, size * 0.6f, fixed(shown))
    }
}

@Composable
private fun IconCircle(icon: ImageVector, size: Dp, hex: String, old: Boolean) = IconCircle(icon, size, hexColor(hex), old)

/** The app's wavy progress ring with something in the middle. */
@Composable
private fun Ring(progress: Float, size: Dp, hex: String, old: Boolean, center: @Composable () -> Unit) {
    Box(GlanceModifier.size(size), Alignment.Center) {
        Art(size, size, role { secondaryContainer }, null) { w, _, density -> ringTrackArt(progress, w, density) }
        Art(size, size, status(hex, old), null) { w, _, density -> ringArt(progress, w, density) }
        center()
    }
}

/** Reading time on the left, refresh button on the right. */
@Composable
private fun Footer(time: String, color: ColorProvider = role { onSurfaceVariant }) {
    Row(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        FlexText(time, 12f, 500, color)
        Spacer(GlanceModifier.defaultWeight())
        RefreshButton(32.dp)
    }
}

/** Round tonal button, like Settings in the app's header. The touch area is larger than the circle. */
@Composable
private fun RefreshButton(size: Dp) {
    Box(GlanceModifier.size(48.dp, size + 4.dp).clickable(actionRunCallback<RefreshAction>()), Alignment.Center) {
        Box(GlanceModifier.size(size).cornerRadius(size / 2).background(role { secondaryContainer }), Alignment.Center) {
            if (WidgetStore.refreshing) CircularProgressIndicator(GlanceModifier.size(18.dp), color = role { onSecondaryContainer })
            else Icon(Icons.Rounded.Refresh, 20.dp, role { onSecondaryContainer }, "Refresh")
        }
    }
}

/** Only a text; [time] null = no refresh button (nothing to refresh from). */
@Composable
private fun Message(text: String, time: String?) {
    Column(GlanceModifier.fillMaxSize().padding(start = 16.dp, top = 14.dp, end = 10.dp)) {
        Box(GlanceModifier.defaultWeight()) { FlexText(text, 14f, 600, role { onSurface }, maxLines = 2) }
        if (time != null) Footer(time)
    }
}
