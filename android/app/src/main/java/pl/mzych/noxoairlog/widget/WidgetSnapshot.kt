package pl.mzych.noxoairlog.widget

import org.json.JSONArray
import org.json.JSONObject
import pl.mzych.noxoairlog.data.DailyReport
import pl.mzych.noxoairlog.data.History
import pl.mzych.noxoairlog.data.Maintenance
import pl.mzych.noxoairlog.data.MaintenanceInfo
import pl.mzych.noxoairlog.data.NowData
import pl.mzych.noxoairlog.data.TakeawayKind
import pl.mzych.noxoairlog.data.TakeawayLine
import pl.mzych.noxoairlog.data.WarningKind
import pl.mzych.noxoairlog.data.dayTakeaways
import pl.mzych.noxoairlog.data.fmtValue
import pl.mzych.noxoairlog.data.quickLook
import java.time.LocalDate

/** One value on the Right now widget, already formatted ("—" = no value). */
data class WidgetSensor(
    val key: String,
    val label: String,
    val value: String,
    val unit: String,
    val status: String,            // "Good", "Below comfort"…
    val colorHex: String,
    val history: List<Double?>,    // last 6 h, oldest first; null = gap
)

/** One line of the State widget. [alert] = the purifier needs you now; shown instead of [headline]. */
data class WidgetUpkeep(
    val kind: WarningKind,
    val amount: String,
    val headline: String,
    val progress: Float,
    val colorHex: String,
    val alert: String?,
)

/** One day's report. [deltaPp] = change of the Good share against the day before, same hours. */
data class WidgetDay(
    val date: LocalDate,
    val goodPct: Double,
    val deltaPp: Double?,
    val takeaways: List<TakeawayLine>,
)

/** Everything the home screen widgets draw. Saved after each refresh, so they work without a connection. */
data class WidgetSnapshot(
    val demo: Boolean,        // sample data: never shown once the demo is over
    val readAt: Long,         // epoch s of the newest reading
    val tier: String,
    val tierColorHex: String,
    val dominantKey: String,
    val dominantLabel: String,
    val sensors: List<WidgetSensor>,
    val upkeep: List<WidgetUpkeep>,   // empty until the history was loaded once
    val day: WidgetDay?,
) {
    /** Two refreshes missed: the widget greys the values out. */
    fun isOld(nowS: Long): Boolean = nowS - readAt > OLD_S

    /** The report only while it is still about [today] (after midnight it would be yesterday's). */
    fun dayOn(today: LocalDate): WidgetDay? = day?.takeIf { it.date == today }

    fun toJson(): String = JSONObject()
        .put("demo", demo).put("read_at", readAt).put("tier", tier).put("tier_color", tierColorHex)
        .put("dominant", dominantKey).put("dominant_label", dominantLabel)
        .put("sensors", JSONArray(sensors.map {
            JSONObject().put("key", it.key).put("label", it.label).put("value", it.value).put("unit", it.unit)
                .put("status", it.status).put("color", it.colorHex).put("history", JSONArray(it.history.map { v -> v ?: JSONObject.NULL }))
        }))
        .put("upkeep", JSONArray(upkeep.map {
            JSONObject().put("kind", it.kind.name).put("amount", it.amount).put("headline", it.headline)
                .put("progress", it.progress.toDouble()).put("color", it.colorHex).put("alert", it.alert)
        }))
        .put("day", day?.let {
            JSONObject().put("date", it.date.toString()).put("good", it.goodPct).put("delta", it.deltaPp)
                .put("takeaways", JSONArray(it.takeaways.map { l -> JSONObject().put("kind", l.kind.name).put("text", l.text).put("tier", l.tier) }))
        })
        .toString()
}

private const val OLD_S = 65 * 60L
private const val GREY = "#94A3B8"

/** null when [text] is not a snapshot (missing or damaged file). */
fun parseSnapshot(text: String): WidgetSnapshot? = runCatching {
    val j = JSONObject(text)
    fun <T> JSONArray.mapObjects(f: (JSONObject) -> T) = List(length()) { f(getJSONObject(it)) }
    WidgetSnapshot(
        demo = j.getBoolean("demo"),
        readAt = j.getLong("read_at"),
        tier = j.getString("tier"),
        tierColorHex = j.getString("tier_color"),
        dominantKey = j.getString("dominant"),
        dominantLabel = j.getString("dominant_label"),
        sensors = j.getJSONArray("sensors").mapObjects {
            WidgetSensor(it.getString("key"), it.getString("label"), it.getString("value"), it.getString("unit"),
                it.getString("status"), it.getString("color"),
                it.getJSONArray("history").let { h -> List(h.length()) { i -> if (h.isNull(i)) null else h.getDouble(i) } })
        },
        upkeep = j.getJSONArray("upkeep").mapObjects {
            WidgetUpkeep(WarningKind.valueOf(it.getString("kind")), it.getString("amount"), it.getString("headline"),
                it.getDouble("progress").toFloat(), it.getString("color"), if (it.has("alert")) it.getString("alert") else null)
        },
        day = j.optJSONObject("day")?.let {
            WidgetDay(LocalDate.parse(it.getString("date")), it.getDouble("good"),
                if (it.has("delta")) it.getDouble("delta") else null,
                it.getJSONArray("takeaways").mapObjects { l -> TakeawayLine(TakeawayKind.valueOf(l.getString("kind")), l.getString("text"), l.getInt("tier")) })
        },
    )
}.getOrNull()

/**
 * [maintenance] / [report] null = the history was not loaded this time: the values from [previous] stay.
 */
fun buildSnapshot(
    now: NowData,
    history: History,
    maintenance: Maintenance?,
    report: DailyReport?,
    previous: WidgetSnapshot?,
    demo: Boolean,
    nowS: Long,
    tempComfort: ClosedFloatingPointRange<Double>,
    humidityComfort: ClosedFloatingPointRange<Double>,
): WidgetSnapshot {
    val kept = previous?.takeIf { it.demo == demo }
    return WidgetSnapshot(
        demo = demo,
        readAt = nowS - now.ageSeconds,
        tier = now.aqiTier,
        tierColorHex = now.aqiColor,
        dominantKey = now.dominantKey,
        dominantLabel = now.dominantLabel.substringBefore(" ("),
        sensors = now.pollutants.map { p ->
            WidgetSensor(p.key, p.label.substringBefore(" ("), p.value?.let { fmtValue(p.key, it) } ?: "—", p.unit,
                if (p.value == null) "No data" else p.tier, if (p.value == null) GREY else p.color, history[p.key].orEmpty())
        } + listOf(
            climate("temp_c", "Temp", now.temperatureC, "%.1f", "°C", tempComfort, history),
            climate("humidity_pct", "Humidity", now.humidityPct, "%.0f", "%", humidityComfort, history),
        ),
        upkeep = maintenance?.let { m ->
            val alerts = quickLook(now, m).filter { it.hard }.associate { it.kind to it.text.substringBefore(" — ") }
            listOfNotNull(
                m.water.line(WarningKind.WATER, m.water.ringSub, alerts),
                m.filter?.let { it.line(WarningKind.FILTER, it.ringMain, alerts) },
                m.deepClean.line(WarningKind.DEEP_CLEAN, m.deepClean.ringMain, alerts),
            )
        } ?: kept?.upkeep.orEmpty(),
        day = if (report == null) kept?.day else report.current.takeIf { it.hasData }?.let { cur ->
            WidgetDay(report.day, cur.goodPct, report.previous.takeIf { it.hasData }?.let { cur.goodPct - it.goodPct },
                dayTakeaways(cur))
        },
    )
}

/** The headline's part in brackets does not fit on a widget. */
private fun MaintenanceInfo.line(kind: WarningKind, amount: String?, alerts: Map<WarningKind, String>) =
    WidgetUpkeep(kind, amount.orEmpty(), headline.substringBefore(" ("), progress, colorHex, alerts[kind])

/** Same colours and words as the climate cards on Now. */
private fun climate(
    key: String, label: String, value: Double?, format: String, unit: String, comfort: ClosedFloatingPointRange<Double>, history: History,
): WidgetSensor {
    val (status, color) = when {
        value == null -> "No data" to GREY
        value < comfort.start -> "Below comfort" to "#38BDF8"
        value > comfort.endInclusive -> "Above comfort" to "#F59E0B"
        else -> "Optimal" to "#22C55E"
    }
    return WidgetSensor(key, label, value?.let { format.format(it) } ?: "—", unit, status, color, history[key].orEmpty())
}
