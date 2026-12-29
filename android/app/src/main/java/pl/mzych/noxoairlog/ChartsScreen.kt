package pl.mzych.noxoairlog

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Chair
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.timeTicks
import pl.mzych.noxoairlog.data.valueTicks
import pl.mzych.noxoairlog.ui.theme.GoogleSansFlex
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.CausedSpike
import pl.mzych.noxoairlog.data.NotesStore
import pl.mzych.noxoairlog.data.UserNote
import pl.mzych.noxoairlog.data.CollectorTooOld
import pl.mzych.noxoairlog.data.postUserNote
import kotlinx.coroutines.CancellationException
import pl.mzych.noxoairlog.data.spikeTimeline
import pl.mzych.noxoairlog.data.HistoryStore
import pl.mzych.noxoairlog.data.Reading
import pl.mzych.noxoairlog.data.ChartWindow
import pl.mzych.noxoairlog.data.dayRangeText
import pl.mzych.noxoairlog.data.dayWindow
import pl.mzych.noxoairlog.data.inWindow
import pl.mzych.noxoairlog.data.lastHours
import pl.mzych.noxoairlog.data.timeAt
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** Time windows offered above the chart. */
enum class ChartRange(val label: String, val hours: Int) {
    H6("6 h", 6), H24("24 h", 24), D3("3 d", 72), D7("7 d", 168);

    companion object {
        /** Settings stores the enum name ("H24"); fall back to 24 h for anything unknown. */
        fun fromKey(key: String) = entries.firstOrNull { it.name == key } ?: H24
    }
}

/** A chartable metric: how to label, format and judge it. */
data class ChartMetric(
    val key: String,
    val label: String,
    val unit: String,
    val icon: ImageVector,
    val decimals: Int,
    val minSpan: Double,
    val limit: Double? = null,                                   // dashed alert line (pollutants)
    val comfort: ClosedFloatingPointRange<Double>? = null,       // shaded band (temp / humidity)
)

// Limits match the dashboard's default alert thresholds (WHO 24 h for PM, Dyson "Moderate" for VOC/NO₂).
/** Limit lines and comfort bands come from Settings (the values in CHART_METRICS are only defaults). */
fun ChartMetric.withSettings(): ChartMetric = when (key) {
    "temp_c" -> copy(comfort = AppSettings.tempComfort)
    "humidity_pct" -> copy(comfort = AppSettings.humBand)
    else -> copy(limit = AppSettings.thresholds[key] ?: limit)
}

val CHART_METRICS = listOf(
    ChartMetric("pm25", "PM2.5", "µg/m³", Icons.Rounded.Grain, 0, 8.0, limit = 15.0),
    ChartMetric("pm10", "PM10", "µg/m³", Icons.Rounded.BlurOn, 0, 8.0, limit = 45.0),
    ChartMetric("voc", "VOC", "index", Icons.Rounded.Science, 1, 2.0, limit = 4.0),
    ChartMetric("nox", "NO₂", "index", Icons.Rounded.LocalFireDepartment, 1, 2.0, limit = 4.0),
    ChartMetric("hcho", "HCHO", "mg/m³", Icons.Rounded.Chair, 3, 0.04, limit = 0.1),
    ChartMetric("temp_c", "Temperature", "°C", Icons.Rounded.Thermostat, 1, 3.0, comfort = 19.0..24.0),
    ChartMetric("humidity_pct", "Humidity", "%", Icons.Rounded.WaterDrop, 0, 10.0, comfort = 30.0..60.0),
)

private const val BUCKETS = 240           // points drawn, whatever the range
private const val SYNC_EVERY_MS = 120_000L
private const val BAND_FROM_S = 26 * 3600L   // longer ranges get the min–max band (6 h and 24 h stay a plain line)
private const val MAX_GAP_S = 15 * 60     // longer gaps (collector offline) break the line

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChartsScreen(modifier: Modifier = Modifier, scroll: ScrollState = rememberScrollState()) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    var readings by remember { mutableStateOf<List<Reading>>(emptyList()) }
    var syncing by remember { mutableStateOf(false) }
    var syncProgress by remember { mutableIntStateOf(0) }
    var syncError by remember { mutableStateOf<String?>(null) }
    var lastSync by remember { mutableStateOf<Instant?>(null) }
    var pulling by remember { mutableStateOf(false) }   // pull-to-refresh in progress
    // Starts at the default range from Settings → General.
    var range by rememberSaveable { mutableStateOf(ChartRange.fromKey(AppSettings.defaultChartRange)) }
    // Own dates picked with the calendar button (epoch days); null = one of the fixed ranges.
    var customFrom by rememberSaveable { mutableStateOf<Long?>(null) }
    var customTo by rememberSaveable { mutableStateOf<Long?>(null) }
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var metricKey by rememberSaveable { mutableStateOf("pm25") }
    val metric = CHART_METRICS.first { it.key == metricKey }.withSettings()
    // Dashboard notes for the spike causes: the saved copy first, refreshed with every sync.
    var notes by remember { mutableStateOf<List<UserNote>>(emptyList()) }
    // Spike row tapped → its lead sensor's peak is pinned on the chart until the next touch.
    var pinned by remember { mutableStateOf<CausedSpike?>(null) }

    suspend fun syncNow() {
        syncing = true
        syncProgress = 0
        try {
            HistoryStore.sync(context) { syncProgress = it }
            notes = NotesStore.refresh(context)
            syncError = null
            lastSync = Instant.now()
        } catch (e: Exception) {
            syncError = e.message ?: e.javaClass.simpleName
        }
        readings = HistoryStore.readings(context)
        syncing = false
    }

    // Show what's stored right away, then fetch what's new — and keep doing that every 2 minutes.
    LaunchedEffect(AppSettings.demoMode) {   // demo on / off swaps the data
        readings = HistoryStore.readings(context)
        notes = NotesStore.cached(context)
        while (true) {
            syncNow()
            delay(SYNC_EVERY_MS)
        }
    }

    RefreshBox(
        isRefreshing = pulling,
        onRefresh = {
            scope.launch {
                pulling = true
                if (!syncing) syncNow()
                pulling = false
            }
        },
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ScreenTitle("Charts")
            SyncStatus(
                count = readings.size,
                syncing = syncing,
                progress = syncProgress,
                error = syncError,
                lastSync = lastSync,
                onRefresh = { scope.launch { if (!syncing) syncNow() } },
            )

            if (readings.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                    if (syncing) LoadingIndicator() else Text("No data yet")
                }
                return@Column
            }

            val custom = customFrom?.let { f -> customTo?.let { t -> LocalDate.ofEpochDay(f) to LocalDate.ofEpochDay(t) } }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SegmentedChoice<ChartRange?>(
                    ChartRange.entries,
                    selected = if (custom == null) range else null,
                    label = { it?.label.orEmpty() },
                    onSelect = { r -> r?.let { range = it }; customFrom = null; customTo = null; pinned = null },
                    modifier = Modifier.weight(1f),
                )
                FilledTonalIconToggleButton(checked = custom != null, onCheckedChange = { pickerOpen = true }) {
                    Icon(Icons.Rounded.CalendarMonth, contentDescription = "Custom range")
                }
            }
            MetricChips(selected = metricKey, onSelect = { metricKey = it; pinned = null })

            val newest = readings.last().t
            val zone = ZoneId.systemDefault()
            val window = custom?.let { (f, t) -> dayWindow(f, t, newest, zone) } ?: lastHours(range.hours, newest)
            if (pickerOpen) {
                val today = LocalDate.now(zone)
                ChartRangePicker(
                    initial = custom,
                    first = minOf(Instant.ofEpochSecond(readings.timeAt(0)).atZone(zone).toLocalDate(), today),
                    today = today,
                    onDismiss = { pickerOpen = false },
                    onPicked = { f, t ->
                        customFrom = f.toEpochDay(); customTo = t.toEpochDay()
                        pinned = null
                        pickerOpen = false
                    },
                )
            }
            // Off the UI thread: a custom range can cover months. The old chart stays until the new one is ready.
            val chart by produceState<ChartData?>(null, readings, window, metric) {
                value = withContext(Dispatchers.Default) { chartData(readings, metric, window) }
            }
            // Spikes + causes, off the UI thread. The whole history goes in, so a long spike that began
            // before the range keeps its real start.
            val thresholds = AppSettings.thresholds
            val timeline by produceState(emptyList<CausedSpike>(), readings, window, thresholds, notes) {
                value = withContext(Dispatchers.Default) {
                    spikeTimeline(readings, thresholds, notes, fromT = window.start,
                        toT = if (custom == null) Long.MAX_VALUE else window.end)
                }
            }
            val pin = pinned?.event?.lead?.takeIf { it.key == metric.key }

            Card(
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(Modifier.padding(start = 8.dp, end = 16.dp, top = 16.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)) {
                        Icon(metric.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Text(
                            "${metric.label} · ${metric.unit}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    if (custom != null) {
                        Text(
                            dayRangeText(custom.first, custom.second),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
                        )
                    }
                    val c = chart
                    if (c == null || c.stats == null) {
                        Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
                            if (c == null) LoadingIndicator() else Text("No readings in this period")
                        }
                    } else BigChart(
                        buckets = c.buckets,
                        band = c.band,
                        metric = c.metric,
                        startT = c.window.start,
                        endT = c.window.end,
                        markers = timeline.flatMap { c -> c.event.members.filter { it.key == metric.key }.map { it.peakT } },
                        pinned = pin?.let { it.peakT to it.peak },
                        onTouch = { pinned = null },
                        modifier = Modifier.fillMaxWidth().height(240.dp),
                    )
                }
            }

            chart?.let { c -> c.stats?.let { StatsRow(it, c.metric) } }
            SpikesCard(
                items = timeline,
                rangeLabel = custom?.let { dayRangeText(it.first, it.second) } ?: range.label,
                emptyText = if (custom != null) "No spikes in this period ✓" else "No spikes in the last ${range.label} ✓",
                selected = pinned,
                newestT = newest,
                onSelect = { s ->
                    if (pinned?.event == s.event) pinned = null
                    else { metricKey = s.event.lead.key; pinned = s }
                },
                notesEnabled = !AppSettings.demoMode,
                onNote = { s, type ->
                    try {
                        postUserNote(s.event.start, type)
                        notes = (notes + UserNote(s.event.start, type)).sortedBy { it.t }
                        NotesStore.save(context, notes)
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: CollectorTooOld) {
                        "Update the collector to add notes (see \"Update the collector\" in the setup guide on GitHub)."
                    } catch (e: Exception) {
                        "Couldn't reach the collector — try again."
                    }
                },
            )
            BottomBarSpacer()
        }
    }
}

/** Calendar for the custom range: first and last day (tap only one day for a single-day chart). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChartRangePicker(
    initial: Pair<LocalDate, LocalDate>?,
    first: LocalDate,
    today: LocalDate,
    onDismiss: () -> Unit,
    onPicked: (LocalDate, LocalDate) -> Unit,
) {
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initial?.first?.utcMillis(),
        initialSelectedEndDateMillis = initial?.second?.utcMillis(),
        initialDisplayedMonthMillis = (initial?.first ?: today).utcMillis(),
        yearRange = first.year..today.year,
        selectableDates = daysBetween(first, today),
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = state.selectedStartDateMillis != null,
                onClick = {
                    val from = state.selectedStartDateMillis?.toDate() ?: return@TextButton
                    onPicked(from, state.selectedEndDateMillis?.toDate() ?: from)
                },
            ) { Text("Show") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) {
        DateRangePicker(
            state = state,
            showModeToggle = false,
            title = { Text("Select dates", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 64.dp, top = 20.dp)) },
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SyncStatus(
    count: Int,
    syncing: Boolean,
    progress: Int,
    error: String?,
    lastSync: Instant?,
    onRefresh: () -> Unit,
) {
    val text = when {
        syncing && progress > 0 -> "Downloading… %,d new readings".format(progress)
        syncing -> "Checking for new readings…"
        error != null -> "Offline · showing %,d stored readings".format(count)
        else -> "%,d readings · synced %s".format(count, lastSync?.let { timeFmt("HH:mm", it.epochSecond) } ?: "—")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when {
                syncing -> LoadingIndicator(Modifier.size(24.dp))
                error != null -> Icon(Icons.Rounded.CloudOff, null, tint = MaterialTheme.colorScheme.error)
                else -> Icon(Icons.Rounded.CloudDone, null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).padding(start = 8.dp),
        )
        IconButton(onClick = onRefresh, enabled = !syncing) { Icon(Icons.Rounded.Refresh, contentDescription = "Sync now") }
    }
}

@Composable
private fun MetricChips(selected: String, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CHART_METRICS.forEach { m ->
            FilterChip(
                selected = m.key == selected,
                onClick = { onSelect(m.key) },
                label = { Text(m.label) },
                leadingIcon = { Icon(m.icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
                shape = RoundedCornerShape(50),
            )
        }
    }
}

/**
 * Line chart with y-axis labels, time labels, a limit line or comfort band, and touch scrubbing:
 * press or drag on the chart to see the exact time and value.
 */
@Composable
private fun BigChart(
    buckets: List<Double?>,
    band: List<ClosedFloatingPointRange<Double>?>?,
    metric: ChartMetric,
    startT: Long,
    endT: Long,
    markers: List<Long>,
    pinned: Pair<Long, Double>?,
    onTouch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var touched by remember(buckets) { mutableStateOf<Int?>(null) }

    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val limitColor = MaterialTheme.colorScheme.error
    val bandColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f)
    val bubbleBg = MaterialTheme.colorScheme.inverseSurface
    val bubbleFg = MaterialTheme.colorScheme.inverseOnSurface
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontFamily = GoogleSansFlex, fontSize = 11.sp, color = labelColor)
    val span = endT - startT
    val long = span > 8 * 86400   // weekdays repeat: show dates
    val ticks = remember(startT, endT) { timeTicks(startT, endT, REPORT_ZONE) }
    val timePattern = when {
        long -> "d MMM"
        ticks.wholeDays -> "EEE"
        span <= 26 * 3600 -> "HH:mm"
        else -> "EEE HH:mm"
    }
    val bubblePattern = if (long) "d MMM HH:mm" else "EEE HH:mm"

    Canvas(
        modifier
            .pointerInput(buckets) {
                detectTapGestures(onPress = { pos ->
                    onTouch()
                    touched = indexAt(pos.x, size.width.toFloat())
                    tryAwaitRelease()
                    touched = null
                })
            }
            .pointerInput(buckets) {
                // Only sideways, so a swipe up or down on the chart scrolls the page.
                detectHorizontalDragGestures(
                    onDragStart = { onTouch(); touched = indexAt(it.x, size.width.toFloat()) },
                    onHorizontalDrag = { change, _ -> touched = indexAt(change.position.x, size.width.toFloat()) },
                    onDragEnd = { touched = null },
                    onDragCancel = { touched = null },
                )
            }
    ) {
        val values = buckets.mapNotNull { it }
        if (values.isEmpty()) return@Canvas

        val leftPad = 44.dp.toPx()
        val bottomPad = 22.dp.toPx()
        val topPad = 8.dp.toPx()
        val w = size.width - leftPad
        val h = size.height - bottomPad - topPad

        // y range: data, plus the limit/comfort when nearby, never narrower than minSpan.
        var lo = values.min()
        var hi = values.max()
        band?.let { bandScale(it) }?.let { lo = minOf(lo, it.start); hi = maxOf(hi, it.endInclusive) }
        metric.limit?.let { if (it <= hi * 1.6) hi = maxOf(hi, it) }
        if (hi - lo < metric.minSpan) {
            val mid = (hi + lo) / 2
            lo = maxOf(0.0, mid - metric.minSpan / 2); hi = lo + metric.minSpan
        }
        val pad = (hi - lo) * 0.08
        lo = if (metric.comfort == null) maxOf(0.0, lo - pad) else lo - pad   // pollutants never go below 0
        hi += pad

        fun x(i: Int) = leftPad + i / (BUCKETS - 1f) * w
        fun y(v: Double) = topPad + (1 - ((v - lo) / (hi - lo))).toFloat() * h
        fun fmt(v: Double) = "%.${metric.decimals}f".format(v)

        // Grid + y labels
        for (v in valueTicks(lo, hi, metric.decimals)) {
            val yy = y(v)
            drawLine(grid.copy(alpha = 0.5f), Offset(leftPad, yy), Offset(size.width, yy), 1.dp.toPx())
            val tl = measurer.measure(fmt(v), labelStyle)
            drawText(tl, topLeft = Offset(leftPad - tl.size.width - 6.dp.toPx(), yy - tl.size.height / 2))
        }
        // Time labels
        for (t in ticks.times) {
            val tl = measurer.measure(timeFmt(timePattern, t), labelStyle)
            val xx = (leftPad + w * (t - startT) / span - tl.size.width / 2).coerceIn(leftPad - 4.dp.toPx(), size.width - tl.size.width)
            drawText(tl, topLeft = Offset(xx, size.height - tl.size.height))
        }
        // Comfort band / limit line
        metric.comfort?.let {
            // Only the part of the comfort band that falls inside the visible y-range.
            val top = y(minOf(it.endInclusive, hi)).coerceIn(topPad, topPad + h)
            val bottom = y(maxOf(it.start, lo)).coerceIn(topPad, topPad + h)
            if (bottom > top) drawRect(bandColor, topLeft = Offset(leftPad, top), size = Size(w, bottom - top))
        }
        metric.limit?.let {
            if (it in lo..hi) {
                drawLine(
                    limitColor.copy(alpha = 0.8f), Offset(leftPad, y(it)), Offset(size.width, y(it)),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx())),
                )
            }
        }

        // Lowest–highest reading per point; peaks beyond the scale are cut at its edge.
        band?.forEachIndexed { i, b ->
            if (b == null) return@forEachIndexed
            val half = w / (BUCKETS - 1) / 2
            val top = y(minOf(b.endInclusive, hi)); val bottom = y(maxOf(b.start, lo))
            if (bottom > top) drawRect(line.copy(alpha = 0.4f), Offset(maxOf(leftPad, x(i) - half), top), Size(half * 2, bottom - top))
        }

        // Line (broken at gaps) + gradient fill under each segment
        val segments = mutableListOf<List<Int>>()
        var current = mutableListOf<Int>()
        buckets.forEachIndexed { i, v ->
            if (v == null) { if (current.isNotEmpty()) segments += current; current = mutableListOf() } else current += i
        }
        if (current.isNotEmpty()) segments += current
        val bottomY = topPad + h
        segments.forEach { seg ->
            val path = Path().apply {
                moveTo(x(seg.first()), y(buckets[seg.first()]!!))
                for (k in 1 until seg.size) {
                    val i0 = seg[k - 1]; val i1 = seg[k]
                    val mid = (x(i0) + x(i1)) / 2
                    cubicTo(mid, y(buckets[i0]!!), mid, y(buckets[i1]!!), x(i1), y(buckets[i1]!!))
                }
            }
            val fill = Path().apply {
                addPath(path)
                lineTo(x(seg.last()), bottomY); lineTo(x(seg.first()), bottomY); close()
            }
            // Gradient fill for pollutants; temperature/humidity keep a clean line over their comfort band.
            if (metric.comfort == null && band == null) {
                drawPath(fill, Brush.verticalGradient(listOf(line.copy(alpha = 0.28f), line.copy(alpha = 0f)), startY = topPad, endY = bottomY))
            }
            drawPath(path, line, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }

        // Spike peaks of this sensor: small dots on the line.
        markers.forEach { t ->
            val i = bucketOf(t, startT, endT)
            val v = buckets.getOrNull(i) ?: return@forEach
            drawCircle(surface, 5.dp.toPx(), Offset(x(i), y(v)))
            drawCircle(limitColor, 3.5.dp.toPx(), Offset(x(i), y(v)))
        }

        /** Vertical line, dot at ([i], [v]) and a bubble with [text]. */
        fun scrub(i: Int, v: Double, text: String) {
            val xx = x(i)
            drawLine(labelColor.copy(alpha = 0.6f), Offset(xx, topPad), Offset(xx, bottomY), 1.dp.toPx())
            drawCircle(surface, 7.dp.toPx(), Offset(xx, y(v)))
            drawCircle(line, 5.dp.toPx(), Offset(xx, y(v)))
            val bubble = measurer.measure(
                text,
                TextStyle(fontFamily = GoogleSansFlex, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = bubbleFg),
            )
            val bw = bubble.size.width + 20.dp.toPx()
            val bh = bubble.size.height + 12.dp.toPx()
            val bx = (xx - bw / 2).coerceIn(leftPad, size.width - bw)
            drawRoundRect(bubbleBg, Offset(bx, 0f), Size(bw, bh), CornerRadius(bh / 2, bh / 2))
            drawText(bubble, topLeft = Offset(bx + 10.dp.toPx(), 6.dp.toPx()))
        }

        // Touch scrubbing shows the bucket's value; a pinned spike peak shows its exact value and time.
        val i = touched
        if (i != null) {
            buckets.getOrNull(i)?.let { v ->
                // "8 (2–627) µg/m³": the average, then the lowest and highest reading behind it.
                val spread = band?.getOrNull(i)?.takeIf { fmt(it.start) != fmt(it.endInclusive) }
                    ?.let { " (${fmt(it.start)}–${fmt(it.endInclusive)})" }.orEmpty()
                scrub(i, v, "${fmt(v)}$spread ${metric.unit}  ·  ${timeFmt(bubblePattern, startT + span * i / (BUCKETS - 1))}")
            }
        } else if (pinned != null) {
            val (t, peak) = pinned
            val pi = bucketOf(t, startT, endT)
            // The dot sits on the line (bucket mean); the bubble tells the real peak.
            val v = buckets.getOrNull(pi) ?: peak
            scrub(pi, v, "Peak ${fmt(peak)} ${metric.unit}  ·  ${timeFmt(bubblePattern, t)}")
        }
    }
}

/** The bucket a time falls into (same rounding as [bucketize]). */
private fun bucketOf(t: Long, startT: Long, endT: Long): Int {
    val span = (endT - startT).coerceAtLeast(1)
    return (((t - startT).toDouble() / span) * (BUCKETS - 1)).roundToInt().coerceIn(0, BUCKETS - 1)
}

/** Which bucket a finger at [px] points at (the plot starts after the 44 dp label column). */
private fun androidx.compose.ui.unit.Density.indexAt(px: Float, width: Float): Int {
    val left = 44.dp.toPx()
    return (((px - left) / (width - left)) * (BUCKETS - 1)).roundToInt().coerceIn(0, BUCKETS - 1)
}

/** Lowest and highest value per slot of [bucketize]; null where there is no reading. */
internal fun bucketExtremes(readings: List<Reading>, key: String, startT: Long, endT: Long): List<ClosedFloatingPointRange<Double>?> {
    val lo = DoubleArray(BUCKETS) { Double.POSITIVE_INFINITY }
    val hi = DoubleArray(BUCKETS) { Double.NEGATIVE_INFINITY }
    for (r in readings) {
        val v = r.value(key) ?: continue
        val i = bucketOf(r.t, startT, endT)
        if (v < lo[i]) lo[i] = v
        if (v > hi[i]) hi[i] = v
    }
    return List(BUCKETS) { if (lo[it] <= hi[it]) lo[it]..hi[it] else null }
}

/**
 * The y range the band asks for: 5th–95th percentile of its ends, so one extreme peak (PM2.5 627 on a
 * 4-week chart) doesn't flatten the line.
 */
internal fun bandScale(band: List<ClosedFloatingPointRange<Double>?>): ClosedFloatingPointRange<Double>? {
    val lows = band.mapNotNull { it?.start }.sorted()
    val highs = band.mapNotNull { it?.endInclusive }.sorted()
    if (lows.isEmpty()) return null
    return lows[(lows.lastIndex * 0.05).roundToInt()]..highs[(highs.lastIndex * 0.95).roundToInt()]
}

/** Averages the readings into BUCKETS slots; empty slots (collector offline) stay null = gap. */
private fun bucketize(readings: List<Reading>, key: String, startT: Long, endT: Long): List<Double?> {
    val sums = DoubleArray(BUCKETS)
    val counts = IntArray(BUCKETS)
    val span = (endT - startT).coerceAtLeast(1)
    for (r in readings) {
        val v = r.value(key) ?: continue
        val i = (((r.t - startT).toDouble() / span) * (BUCKETS - 1)).roundToInt().coerceIn(0, BUCKETS - 1)
        sums[i] += v; counts[i]++
    }
    val raw = List(BUCKETS) { if (counts[it] > 0) sums[it] / counts[it] else null }
    // Short holes between buckets (fewer readings than buckets on short ranges) are not real gaps:
    // fill them by carrying the previous value, unless the hole is longer than MAX_GAP_S.
    val bucketSeconds = span.toDouble() / (BUCKETS - 1)
    val maxHoleBuckets = (MAX_GAP_S / bucketSeconds).toInt().coerceAtLeast(1)
    val out = raw.toMutableList()
    var lastIdx = -1
    for (i in raw.indices) {
        if (raw[i] != null) {
            if (lastIdx >= 0 && i - lastIdx in 2..maxHoleBuckets) for (j in lastIdx + 1 until i) out[j] = raw[lastIdx]
            lastIdx = i
        }
    }
    return out
}

/** What the chart and the tiles under it show; [stats] is null when the window has no values. */
private class ChartData(val metric: ChartMetric, val window: ChartWindow, val buckets: List<Double?>, val band: List<ClosedFloatingPointRange<Double>?>?, val stats: ChartStats?)

private class ChartStats(val min: Double, val avg: Double, val p95: Double, val max: Double, val outsideS: Long)

private fun chartData(all: List<Reading>, metric: ChartMetric, window: ChartWindow): ChartData {
    val rows = all.inWindow(window)
    return ChartData(metric, window, bucketize(rows, metric.key, window.start, window.end),
        // One point averages many readings on longer ranges: the band shows the lowest and highest behind it.
        if (window.end - window.start > BAND_FROM_S) bucketExtremes(rows, metric.key, window.start, window.end) else null, chartStats(rows, metric))
}

private fun chartStats(readings: List<Reading>, metric: ChartMetric): ChartStats? {
    val vals = readings.mapNotNull { it.value(metric.key) }.sorted()
    if (vals.isEmpty()) return null
    // Minutes beyond the limit (or outside the comfort band), counting each reading as its gap to the next.
    var outsideS = 0L
    for (i in 0 until readings.lastIndex) {
        val a = readings[i]
        val v = a.value(metric.key) ?: continue
        val bad = metric.limit?.let { v > it } ?: metric.comfort?.let { v !in it } ?: false
        val dt = readings[i + 1].t - a.t
        if (bad && dt <= MAX_GAP_S) outsideS += dt
    }
    return ChartStats(vals.first(), vals.average(), vals[((vals.size - 1) * 0.95).roundToInt()], vals.last(), outsideS)
}

@Composable
private fun StatsRow(s: ChartStats, metric: ChartMetric) {
    fun fmt(v: Double) = "%.${metric.decimals}f".format(v)
    val outsideLabel = if (metric.limit != null) "Above limit" else "Outside band"

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatTile("Min", fmt(s.min), Modifier.weight(1f))
        StatTile("Avg", fmt(s.avg), Modifier.weight(1f))
        StatTile("P95", fmt(s.p95), Modifier.weight(1f))
        StatTile("Max", fmt(s.max), Modifier.weight(1f))
    }
    StatTile(outsideLabel, "%.1f h".format(s.outsideS / 3600.0), Modifier.fillMaxWidth(),
        hint = metric.limit?.let { "limit ${fmt(it)} ${metric.unit}" }
            ?: metric.comfort?.let { "band ${fmt(it.start)}–${fmt(it.endInclusive)} ${metric.unit}" })
}

@Composable
private fun StatTile(title: String, value: String, modifier: Modifier = Modifier, hint: String? = null) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun timeFmt(pattern: String, epochSeconds: Long): String =
    DateTimeFormatter.ofPattern(pattern).withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(epochSeconds))
