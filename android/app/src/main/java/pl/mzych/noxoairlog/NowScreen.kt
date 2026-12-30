package pl.mzych.noxoairlog

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Chair
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material3.Surface
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Masks
import androidx.compose.material.icons.rounded.MoodBad
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SentimentDissatisfied
import androidx.compose.material.icons.rounded.SentimentSatisfied
import androidx.compose.material.icons.rounded.SentimentVeryDissatisfied
import androidx.compose.material.icons.rounded.SentimentVerySatisfied
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import android.content.Context
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.HistoryStore
import pl.mzych.noxoairlog.data.Maintenance
import pl.mzych.noxoairlog.data.TankEvent
import pl.mzych.noxoairlog.data.NotesStore
import pl.mzych.noxoairlog.data.CollectorTooOld
import pl.mzych.noxoairlog.data.nextTankQuestion
import pl.mzych.noxoairlog.data.postTankAnswer
import pl.mzych.noxoairlog.data.tankNotes
import pl.mzych.noxoairlog.data.predictMaintenance
import java.time.LocalDate
import pl.mzych.noxoairlog.data.DayStats
import pl.mzych.noxoairlog.data.TileInputs
import pl.mzych.noxoairlog.data.TileTarget
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.buildDailyReport
import pl.mzych.noxoairlog.data.severitySeries
import pl.mzych.noxoairlog.data.History
import pl.mzych.noxoairlog.data.NowData
import pl.mzych.noxoairlog.data.Pollutant
import pl.mzych.noxoairlog.data.NowCache
import pl.mzych.noxoairlog.data.POLLUTANT_LABELS
import pl.mzych.noxoairlog.data.comfortStatus
import pl.mzych.noxoairlog.data.connectionMessage
import pl.mzych.noxoairlog.data.fetchHistoryJson
import pl.mzych.noxoairlog.data.fetchNowJson
import pl.mzych.noxoairlog.data.isUnreachable
import pl.mzych.noxoairlog.data.parseHistory
import pl.mzych.noxoairlog.data.parseNow
import pl.mzych.noxoairlog.data.isStale
import pl.mzych.noxoairlog.data.lowerTarget
import pl.mzych.noxoairlog.data.ongoingSpike
import pl.mzych.noxoairlog.data.readAt
import pl.mzych.noxoairlog.data.roughAge
import pl.mzych.noxoairlog.widget.WidgetStore

/**
 * Latest data for the Now screen. It lives in [DysonApp] (not inside NowScreen), so it survives
 * switching tabs: coming back to Now shows the cached values at once, no reload.
 */
class NowModel(private val context: Context) {
    var data by mutableStateOf<NowData?>(null)
        private set
    var history by mutableStateOf<History>(emptyMap())
        private set
    /** Filter / water / deep-clean predictions from the local history; null until the first sync. */
    var maintenance by mutableStateOf<Maintenance?>(null)
        private set
    /** Tank taken out and put back: State asks "Water tank filled?" about it; null = nothing to ask. */
    var tankQuestion by mutableStateOf<TankEvent?>(null)
        private set
    /** Today's stats so far (Quick Tiles "Good today" / "Above limits"); null until the first sync. */
    var today by mutableStateOf<DayStats?>(null)
        private set
    /** Overall severity over the last 6 h (hero card chart); empty until the history is loaded. */
    var severity by mutableStateOf<List<Double?>>(emptyList())
        private set
    /** Why the last refresh failed, with what to do; null when it worked. */
    var error by mutableStateOf<String?>(null)
        private set
    /** The collector has answered since the start; until then [data] is the saved reading ([NowCache]) or null. */
    var live by mutableStateOf(false)
        private set
    /** Bumped after every history sync, so Reports knows to recompute. */
    var historyVersion by mutableIntStateOf(0)
        private set
    /** Bumped by "Try again" to restart the refresh loop right away. */
    var retryCount by mutableIntStateOf(0)
        private set

    /** True while a pull-to-refresh is running (drives the spinner at the top). */
    var refreshing by mutableStateOf(false)
        private set

    fun retry() { error = null; retryCount++ }

    /** Stores the answer on the collector, then refreshes. Returns the problem to show, or null when stored. */
    suspend fun answerTank(filled: Boolean): String? {
        val end = tankQuestion?.end ?: return null
        try {
            postTankAnswer(end, filled)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CollectorTooOld) {
            return "Update the collector to answer (see \"Update the collector\" in the setup guide on GitHub)."
        } catch (e: Exception) {
            return "Couldn't reach the collector — try again."
        }
        tankQuestion = null
        retry()
        return null
    }

    /** Pull-to-refresh: restart the loop, so it fetches everything right now. */
    fun refresh() {
        if (refreshing) return
        refreshing = true
        retryCount++
    }

    private var source: String? = null   // whose data is shown: a collector's address or the demo

    /** At the start, and never one collector's (or the demo's) data as another's. */
    private suspend fun showSaved(next: String) {
        source = next
        live = false
        error = null
        val saved = if (next == DEMO) null else NowCache.load(context, next)
        data = saved?.first
        history = saved?.second.orEmpty()
        severity = emptyList()
        maintenance = null
        tankQuestion = null
        today = null
    }

    /** Fetch now, then every 30 s. Old values stay on screen until new ones arrive. */
    suspend fun refreshForever() {
        var lastRecompute = 0L   // a restart (pull-to-refresh, "Try again", answer) recomputes at once
        var synced = true
        while (true) {
            val url = if (AppSettings.demoMode) DEMO else AppSettings.collectorUrl
            if (url != source) {
                showSaved(url)
                lastRecompute = 0L
            }
            // No collector address yet (new install): nothing to fetch, check again shortly.
            if (!AppSettings.collectorSet) {
                refreshing = false
                delay(2_000)
                continue
            }
            var unreachable = false
            try {
                val nowJson = fetchNowJson()
                val now = parseNow(nowJson)
                // Charts are a bonus: if history fails, keep the previous history.
                val historyJson = runCatching { fetchHistoryJson(HISTORY_HOURS) }.getOrNull()
                val newHistory = historyJson?.let { runCatching { parseHistory(it) }.getOrNull() }
                data = now
                if (newHistory != null) history = newHistory
                error = null
                live = true
                if (newHistory != null && url != DEMO) NowCache.save(context, url, nowJson, historyJson)
            } catch (e: CancellationException) {
                throw e   // restarted by pull-to-refresh / "Try again": not a connection problem
            } catch (e: Exception) {
                unreachable = isUnreachable(e)
                error = connectionMessage(context, e)
            }
            // Predictions need the full history: fetch only the new rows, then recompute off the UI thread.
            // Every ~10 min only: scanning the whole history every 30 s costs battery.
            if (System.currentTimeMillis() - lastRecompute >= RECOMPUTE_MS || !synced && !unreachable) runCatching {
                lastRecompute = System.currentTimeMillis()
                // Offline: still recompute from the local copy, so "today" moves on after midnight. It doesn't wait for
                // another timeout; the sync comes as soon as the collector answers.
                synced = !unreachable
                if (synced) runCatching { HistoryStore.sync(context) }.onFailure { if (it is CancellationException) throw it }
                val rows = HistoryStore.readings(context)
                severity = withContext(Dispatchers.Default) { severitySeries(rows) }
                val fetched = if (synced) NotesStore.fetch(context)?.tankNotes() else null
                val notes = fetched ?: NotesStore.cached(context).tankNotes()
                historyVersion++   // after the notes: the monthly report reads the saved copy
                maintenance = withContext(Dispatchers.Default) { predictMaintenance(rows, notes) }
                // Demo: nothing to answer to. Collector unreachable: keep the question as it was.
                tankQuestion = if (AppSettings.demoMode) null else withContext(Dispatchers.Default) {
                    nextTankQuestion(tankQuestion, rows, fetched, System.currentTimeMillis() / 1000)
                }
                val report = withContext(Dispatchers.Default) {
                    buildDailyReport(rows, LocalDate.now(REPORT_ZONE), AppSettings.thresholds)
                }
                today = report.current
                // Not after a failed fetch: data would be older than its age says.
                data?.takeIf { error == null }?.let { WidgetStore.save(context, it, history, maintenance, report) }
            }
            refreshing = false
            delay(REFRESH_MS)
        }
    }
}

/** Creates the [NowModel] once and keeps it refreshing in the background, whichever tab is open. */
@Composable
fun rememberNowModel(): NowModel {
    val context = LocalContext.current.applicationContext
    val model = remember { NowModel(context) }
    LaunchedEffect(model.retryCount, AppSettings.thresholds) { model.refreshForever() }
    WhenNetworkConnects(model::retry)
    return model
}

private const val DEMO = "demo"
private const val REFRESH_MS = 30_000L
private const val RECOMPUTE_MS = 10 * 60_000L
private const val HISTORY_HOURS = 6

private val WARN = Color(0xFFF59E0B)

/** Stand-ins shown while the first /api/now is on its way, so the layout is already there. */
private val PLACEHOLDER_POLLUTANTS = POLLUTANT_LABELS.map { (key, label) ->
    val unit = when (key) { "voc", "nox" -> "index"; "hcho" -> "mg/m³"; else -> "µg/m³" }
    Pollutant(key, label, value = null, unit = unit, tier = "", color = "#94A3B8", goodBelow = null)
}

@Composable
fun NowScreen(
    model: NowModel,
    controls: ControlModel,
    visible: Boolean,
    tiles: TileInputs,
    onEditTiles: () -> Unit,
    onOpenTile: (TileTarget) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
) {
    val data = model.data
    val spike = ongoingSpike(data.takeIf { model.live }, model.history, AppSettings.thresholds)
    RefreshControls(controls, visible && (AppSettings.quickTilesVisible && shownTiles(controls).any { it.control } ||
        spike != null && controls.hasControls), model.retryCount)
    val error = model.error
    when {
        // Nothing ever loaded and the collector is unreachable → full error page.
        data == null && error != null -> ErrorMessage(message = error, onRetry = model::retry, onOpenSettings = onOpenSettings, modifier = modifier)
        // Otherwise the layout: skeleton while data == null, cached values after that.
        else -> RefreshBox(isRefreshing = model.refreshing, onRefresh = model::refresh, modifier = modifier) {
            NowContent(
                data = data, history = model.history, severity = model.severity, live = model.live, problem = error,
                autoOffer = { AutoOffer(spike, controls) },
                quickTiles = { QuickTilesSection(tiles, controls, onEdit = onEditTiles, onOpen = onOpenTile) },
                scroll = scroll,
            )
        }
    }
}

/** The whole page. [data] == null means "still loading": same layout, shimmering placeholders. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NowContent(
    data: NowData?,
    history: History,
    severity: List<Double?>,
    live: Boolean,
    problem: String?,
    autoOffer: @Composable () -> Unit,
    quickTiles: @Composable () -> Unit,
    scroll: ScrollState,
    modifier: Modifier = Modifier,
) {
    val loading = data == null
    // Which card is open (one at a time); tapping it again closes it.
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    fun toggle(key: String) { if (!loading) expanded = if (expanded == key) null else key }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ScreenTitle("Right now")
        DataAgeHeader(data, live, problem)

        AirQualityCard(data, severity, expanded = expanded == "aqi", onToggle = { toggle("aqi") })
        autoOffer()
        quickTiles()

        SectionTitle("Climate")
        // Healthy humidity depends on the temperature here and outside, clipped to the band from Settings.
        val humComfort = data?.temperatureC?.let { AppSettings.optimalHumidity(it) } ?: AppSettings.humBand
        val coldLimit = data?.temperatureC?.let { coldLimit(it, humComfort) }
        val lowerTo = if (data != null && coldLimit != null) lowerTarget(data, coldLimit) else null
        ComfortPill(
            icon = Icons.Rounded.Thermostat,
            title = "Temperature",
            decimals = 1,
            unit = "°C",
            value = data?.temperatureC,
            comfort = AppSettings.tempComfort,
            scale = 14.0..30.0,
            comfortText = AppSettings.tempComfort.let { "Comfort %.1f–%.1f °C".format(it.start, it.endInclusive) },
            loading = loading,
            expanded = expanded == "temp",
            onToggle = { toggle("temp") },
            details = { TemperatureDetails(data?.temperatureC) },
        )
        ComfortPill(
            icon = Icons.Rounded.WaterDrop,
            title = "Humidity",
            decimals = 0,
            unit = "%",
            value = data?.humidityPct,
            comfort = humComfort,
            scale = 20.0..80.0,
            comfortText = data?.let {
                "Optimal %.0f–%.0f %%".format(humComfort.start, humComfort.endInclusive) +
                    (it.targetHumidityPct?.let { t -> " · target %.0f %%".format(t) } ?: "") +
                    (if (lowerTo != null) " is too high" else "")
            } ?: " ",
            loading = loading,
            expanded = expanded == "hum",
            onToggle = { toggle("hum") },
            details = { HumidityDetails(data, humComfort, coldLimit, lowerTo) },
        )

        SectionTitle("Sensors · last $HISTORY_HOURS h")
        (data?.pollutants ?: PLACEHOLDER_POLLUTANTS).forEach { p ->
            PollutantPill(p, history[p.key].orEmpty(), loading, expanded = expanded == p.key, onToggle = { toggle(p.key) })
        }

        BottomBarSpacer()
    }
}

/**
 * Under the title of Now and State: when the values are from, and a warning when they are old. Not [live] = a reading saved
 * earlier; [problem] = why the last refresh failed.
 */
@Composable
internal fun DataAgeHeader(data: NowData?, live: Boolean, problem: String?) {
    val c = MaterialTheme.colorScheme
    val at = data?.readAt(LocalDate.now(REPORT_ZONE))
    Text(
        when {
            data == null -> "Connecting to the collector…"
            problem != null -> "Updated $at"   // the age stopped counting at the last refresh
            !live -> "Updated $at · connecting…"
            else -> "Updated $at · ${roughAge(data.ageSeconds)} ago"
        },
        style = MaterialTheme.typography.bodyMedium,
        color = c.onSurfaceVariant,
    )
    if (data == null) return
    // Refresh failed but we still have older data: keep it and say so quietly.
    if (problem != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.CloudOff, contentDescription = null, tint = WARN, modifier = Modifier.size(20.dp))
            Column(Modifier.padding(start = 8.dp)) {
                Text("Showing the last reading", style = MaterialTheme.typography.labelLarge)
                Text(problem, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            }
        }
    } else if (live && data.isStale) {
        // The collector answers but has nothing new. Same advice as its push (rule_collector_stale in notify.py).
        Surface(shape = RoundedCornerShape(24.dp), color = c.errorContainer, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.Error, contentDescription = null)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("No new readings for ${roughAge(data.ageSeconds)}", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "The values below are old. Restart the purifier: unplug it for 30 seconds, then plug it back in.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

/** The top of [optimal] when it is the cold outside that sets it; null otherwise. */
private fun coldLimit(tempC: Double, optimal: ClosedFloatingPointRange<Double>): Double? =
    optimal.endInclusive.takeIf { it < AppSettings.optimalHumidity(tempC, outsideC = null).endInclusive }

@Composable
internal fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 10.dp, start = 4.dp))
}

/** Hero card: overall air quality in its tier colour (neutral + loading indicator while waiting). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AirQualityCard(data: NowData?, severity: List<Double?>, expanded: Boolean, onToggle: () -> Unit) {
    val motion = MaterialTheme.motionScheme
    Card(
        onClick = onToggle,
        modifier = Modifier.fillMaxWidth().animateContentSize(motion.defaultSpatialSpec()),
        shape = RoundedCornerShape(32.dp),
        colors = if (data == null || data.isStale) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
        else CardDefaults.cardColors(containerColor = hexColor(data.aqiColor), contentColor = Color(0xFF0B1220)),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Air quality", style = MaterialTheme.typography.titleMedium)
                    if (data == null) {
                        ShimmerBox(Modifier.padding(vertical = 8.dp).width(150.dp).height(44.dp))
                        ShimmerBox(Modifier.width(120.dp).height(18.dp))
                    } else {
                        Text(data.aqiTier, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {   // with large text the name goes below
                            Text("Dominant:", style = MaterialTheme.typography.bodyLarge)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    pollutantIcon(data.dominantKey),
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 4.dp).size(20.dp),
                                )
                                Text(data.dominantLabel, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
                Box(
                    Modifier.size(64.dp).background(Color.White.copy(alpha = 0.28f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (data == null) LoadingIndicator(Modifier.size(48.dp))
                    else Icon(tierFace(data.aqiTier), contentDescription = data.aqiTier, modifier = Modifier.size(40.dp))
                }
            }

            // Severity over the last 6 h, like the dashboard's Overall AQI card: worst pollutant's
            // tier score (below 1.0 = Good), from the local history.
            Box(
                Modifier
                    .padding(top = 14.dp, bottom = 8.dp)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(LocalContentColor.current.copy(alpha = 0.14f))
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Severity · 6 h", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                Text("Good < 1.0", style = MaterialTheme.typography.labelMedium)
                if (data != null) ExpandArrow(expanded, LocalContentColor.current)
            }
            if (data != null && severity.count { it != null } < 2) {
                // Not the grey shimmer: the card already has its colour.
                Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(40.dp)
                    .background(LocalContentColor.current.copy(alpha = 0.08f), RoundedCornerShape(12.dp)))
            } else if (data == null) {
                ShimmerBox(Modifier.padding(top = 6.dp).fillMaxWidth().height(40.dp), RoundedCornerShape(12.dp))
            } else {
                Sparkline(
                    values = severity,
                    color = LocalContentColor.current,
                    guide = 1.0,
                    minSpan = 0.5,
                    modifier = Modifier.padding(top = 6.dp).fillMaxWidth().height(40.dp),
                )
            }
            if (data != null) {
                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                    exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                ) {
                    Column(Modifier.padding(top = 10.dp)) {
                        HorizontalDivider(color = LocalContentColor.current.copy(alpha = 0.14f))
                        AirQualityDetails(data)
                    }
                }
            }
        }
    }
}

/** One full-width pill: DATA | CHART. */
@Composable
private fun PollutantPill(p: Pollutant, values: List<Double?>, loading: Boolean, expanded: Boolean, onToggle: () -> Unit) {
    val color = if (loading) MaterialTheme.colorScheme.outline else hexColor(p.color)
    val valueText = when {
        p.value == null -> "—"
        p.unit == "mg/m³" -> "%.3f".format(p.value)
        p.unit == "index" -> "%.1f".format(p.value)
        else -> "%.0f".format(p.value)
    }
    val known = values.filterNotNull()
    val rangeText = if (known.isNotEmpty()) {
        val fmt = if (p.unit == "mg/m³") "%.3f" else if (p.unit == "index") "%.1f" else "%.0f"
        "${fmt.format(known.min())}–${fmt.format(known.max())}"
    } else "no history"

    Pill(expanded = expanded, onClick = onToggle, details = { PollutantDetails(p, values) }) {
        LabelAndChart(label = {
            IconLabel(pollutantIcon(p.key), p.label, color)
            ValueLine(valueText, p.unit, loading)
            if (loading) ShimmerBox(Modifier.padding(top = 4.dp).width(56.dp).height(12.dp))
            else Text(p.tier, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }) {
            if (loading) {
                ShimmerBox(Modifier.fillMaxWidth().height(52.dp), RoundedCornerShape(12.dp))
            } else {
                Sparkline(
                    values = values,
                    color = color,
                    guide = p.goodBelow,
                    minSpan = minChartSpan(p.key),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                )
            }
            Text(
                if (loading) " " else rangeText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.End).padding(top = 4.dp),
            )
        }
    }
}

/**
 * The two sides of a pill. The label is wider with large text, so that "Temperature" stays in one piece; when that leaves too
 * little for the numbers under the chart, the chart goes below.
 */
@Composable
private fun RowScope.LabelAndChart(label: @Composable ColumnScope.() -> Unit, chart: @Composable ColumnScope.() -> Unit) =
    BoxWithConstraints(Modifier.weight(1f)) {
        val fontScale = LocalDensity.current.fontScale
        val labelWidth = 132.dp * fontScale.coerceIn(1f, 1.6f)
        if (maxWidth - labelWidth - 12.dp < 64.dp * fontScale) Column {
            label()
            Column(Modifier.padding(top = 8.dp), content = chart)
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(labelWidth), content = label)
            Column(Modifier.weight(1f).padding(start = 12.dp), content = chart)
        }
    }

/** Full-width pill: DATA | COMFORT BAR (temperature, humidity). */
@Composable
private fun ComfortPill(
    icon: ImageVector,
    title: String,
    decimals: Int,
    unit: String,
    value: Double?,
    comfort: ClosedFloatingPointRange<Double>,
    scale: ClosedFloatingPointRange<Double>,
    comfortText: String,
    loading: Boolean = false,
    expanded: Boolean = false,
    onToggle: () -> Unit = {},
    details: @Composable () -> Unit = {},
) {
    val (status, color) = if (loading || value == null) (if (loading) "" else "—") to MaterialTheme.colorScheme.outline
        else comfortStatus(value, comfort, decimals).let { (word, hex) -> word to hexColor(hex) }
    Pill(expanded = expanded, onClick = onToggle, details = details) {
        LabelAndChart(label = {
            IconLabel(icon, title, color)
            ValueLine(value?.let { "%.${decimals}f".format(it) } ?: "—", unit, loading)
            if (loading) ShimmerBox(Modifier.padding(top = 4.dp).width(56.dp).height(12.dp))
            else Text(status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }) {
            ComfortBar(value = value, comfort = comfort, scale = scale, markerColor = color)
            Text(
                comfortText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.End).padding(top = 8.dp),
            )
        }
    }
}

/**
 * Rounded container shared by all data rows. Tapping it opens [details] under the row (and closes
 * it again); the size change and the arrow use the theme's spring.
 */
@Composable
internal fun Pill(
    expanded: Boolean = false,
    onClick: () -> Unit = {},
    details: @Composable () -> Unit = {},
    content: @Composable RowScope.() -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().animateContentSize(motion.defaultSpatialSpec()),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 10.dp, top = 14.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                content()
                ExpandArrow(expanded)
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Column(Modifier.padding(top = 10.dp, end = 6.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    details()
                }
            }
        }
    }
}

/** Small ▾ that turns over when the card is open. */
@Composable
internal fun ExpandArrow(expanded: Boolean, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val turn by animateFloatAsState(if (expanded) 180f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "arrow")
    Icon(Icons.Rounded.ExpandMore, contentDescription = if (expanded) "Show less" else "Show more", tint = tint,
        modifier = Modifier.padding(start = 4.dp).size(20.dp).rotate(turn))
}

/** Small tinted icon bubble + label. */
@Composable
private fun IconLabel(icon: ImageVector, label: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp).background(tint.copy(alpha = 0.18f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        }
        Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
    }
}

/** Big number + unit, or a shimmering bar of the same height while loading. */
@Composable
private fun ValueLine(valueText: String, unit: String, loading: Boolean) {
    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 4.dp)) {
        if (loading) {
            ShimmerBox(Modifier.padding(vertical = 4.dp).width(64.dp).height(24.dp))
        } else {
            Text(valueText, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
        Text(" $unit", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 3.dp))
    }
}

/** A grey placeholder block with a soft highlight sweeping across it ("skeleton" loading). */
@Composable
internal fun ShimmerBox(modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(8.dp)) {
    val base = MaterialTheme.colorScheme.surfaceContainerHighest
    val highlight = MaterialTheme.colorScheme.surfaceBright
    val sweep by rememberInfiniteTransition(label = "shimmer").animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart),
        label = "shimmerX",
    )
    Box(
        modifier.background(
            Brush.linearGradient(
                colors = listOf(base, highlight, base),
                start = Offset(sweep, 0f),
                end = Offset(sweep + 300f, 0f),
            ),
            shape,
        )
    )
}

/** Smallest y-range a sparkline shows, per sensor (same idea as the dashboard's min_spans). */
internal fun minChartSpan(key: String): Double = when (key) {
    "pm25", "pm10" -> 8.0
    "voc", "nox" -> 2.0
    "hcho" -> 0.04
    else -> 0.0
}

/** A face for the overall tier (names come from TIERS in collector/api.py). */
internal fun tierFace(tier: String): ImageVector = when (tier) {
    "Good" -> Icons.Rounded.SentimentVerySatisfied
    "Moderate" -> Icons.Rounded.SentimentSatisfied
    "Bad" -> Icons.Rounded.SentimentDissatisfied
    "Very bad" -> Icons.Rounded.SentimentVeryDissatisfied
    "Extremely poor" -> Icons.Rounded.MoodBad
    "Hazardous" -> Icons.Rounded.Masks           // put a mask on
    else -> Icons.Rounded.Air
}

internal fun pollutantIcon(key: String): ImageVector = when (key) {
    "pm25" -> Icons.Rounded.Grain                 // fine particles
    "pm10" -> Icons.Rounded.BlurOn                // coarser dust
    "voc" -> Icons.Rounded.Science                // chemicals / aerosols
    "nox" -> Icons.Rounded.LocalFireDepartment    // combustion (gas stove, traffic)
    "hcho" -> Icons.Rounded.Chair                 // formaldehyde: furniture, boards
    else -> Icons.Rounded.Air
}

@Composable
internal fun ErrorMessage(message: String, onRetry: () -> Unit, onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.CloudOff, contentDescription = null, modifier = Modifier.size(48.dp))
        Text("Can't reach the collector", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onRetry) { Text("Try again") }
            OutlinedButton(onClick = onOpenSettings) { Text("Check settings") }
        }
    }
}

/** "#22C55E" → Color. Falls back to grey if the API ever sends something odd. */
internal fun hexColor(hex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Color(0xFF94A3B8))
