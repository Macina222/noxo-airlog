package pl.mzych.noxoairlog.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/*
 * Schedules: from – to, use these settings, then go back to the earlier ones. The collector runs them (collector/schedules.py).
 * Design: docs/superpowers/specs/2026-12-28-schedules-design.md
 */

/** Instead of a "HH:mm" time in [Schedule.start] and [Schedule.end]. */
const val SUNSET = "sunset"
const val SUNRISE = "sunrise"
const val ALARM = "alarm"

/** [days] it starts on. [settings]: null = not changed. The part after it is what the collector adds. */
data class Schedule(
    val id: String? = null,          // null = not saved yet
    val on: Boolean = true,
    val days: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    val start: String = "23:00",     // or SUNSET
    val end: String = ALARM,         // or SUNRISE, or a time
    val fallback: String = "08:00",  // the end when there is no alarm
    val settings: ControlState = ControlState(night = true),
    val home: Pair<Double, Double>? = null,   // latitude and longitude it was saved with, when it needs the sun; null = use the current one
    val active: Boolean = false,
    val next: Pair<Long, Long>? = null,   // start and end of the running period or the next one, epoch seconds
    val note: String? = null,             // what it is waiting for, or what went wrong
    val alarmPhone: String? = null,       // whose alarm ends it; null = that phone is no longer paired
)

/** The commands that make [this], in the form the collector takes them. */
private fun ControlState.commands(): List<Setting> =
    if (power == false) listOf(Setting.Power(false))   // the others would turn the purifier on
    else listOfNotNull(
        power?.let(Setting::Power),
        night?.let(Setting::Night),
        fan?.let(Setting::Fan),
        if (humidifier == false) Setting.Humidifier(false) else humidity?.let(Setting::Humidity),
        oscillation?.let(Setting::Oscillate),
    )

/** Why it can't be saved yet; null = it can. */
val Schedule.missing: String?
    get() = when {
        start == (if (end == ALARM) fallback else end) -> "It starts and ends at the same time."
        days.isEmpty() -> "Choose at least one day."
        settings.commands().isEmpty() -> "Choose at least one setting to change."
        else -> null
    }

/** [lat], [lon]: the home for a schedule that has none yet, sent only when it needs the sun. */
internal fun Schedule.toJson(lat: Double, lon: Double): JSONObject {
    val set = JSONObject()
    for (command in settings.commands()) command.toJson().let { json -> json.keys().forEach { set.put(it, json.get(it)) } }
    return JSONObject().putOpt("id", id).put("on", on).put("days", JSONArray(days.map { it.value - 1 }.sorted()))
        .put("start", start).put("end", end).putOpt("fallback", fallback.takeIf { end == ALARM })
        .apply { if (start == SUNSET || end == SUNRISE) put("lat", home?.first ?: lat).put("lon", home?.second ?: lon) }
        .put("settings", set)
}

internal fun parseSchedule(json: JSONObject): Schedule {
    fun text(name: String) = json.opt(name) as? String
    val days = json.getJSONArray("days")
    return Schedule(
        id = text("id"),
        on = json.getBoolean("on"),
        days = List(days.length()) { DayOfWeek.of(days.getInt(it) + 1) }.toSet(),
        start = json.getString("start"),
        end = json.getString("end"),
        fallback = text("fallback") ?: Schedule().fallback,
        settings = parseControlState(json.getJSONObject("settings")),
        home = if (json.has("lat")) json.getDouble("lat") to json.getDouble("lon") else null,
        active = json.optBoolean("active"),
        next = json.optJSONArray("next")?.let { it.getLong(0) to it.getLong(1) },
        note = text("note"),
        alarmPhone = text("alarm_phone"),
    )
}

// ── texts ──

fun timesText(s: Schedule): String = "${s.start.replaceFirstChar { it.uppercase() }} → ${s.end}"

fun DayOfWeek.short(): String = getDisplayName(TextStyle.SHORT, Locale.ENGLISH)

fun daysText(days: Set<DayOfWeek>): String {
    val weekend = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
    return when (days) {
        DayOfWeek.entries.toSet() -> "Every day"
        DayOfWeek.entries.toSet() - weekend -> "Mon–Fri"
        weekend -> "Weekends"
        else -> days.sorted().joinToString { it.short() }
    }
}

fun settingsText(s: ControlState): String = s.commands().joinToString(" · ") {
    when (it) {
        is Setting.Power -> if (it.on) "Power on" else "Power off"
        is Setting.Night -> if (it.on) "Night mode on" else "Night mode off"
        is Setting.Fan -> "Fan ${levelText(it.speed).lowercase()}"
        is Setting.Humidifier -> "Humidifier off"
        is Setting.Humidity -> "Humidifier ${levelText(it.target, "%").lowercase()}"
        is Setting.Oscillate -> "Oscillation ${oscillationText(it.oscillation).lowercase()}"
        is Setting.Timer, is Setting.Airflow -> error("not in schedules")
    }
}

private val HM = DateTimeFormatter.ofPattern("HH:mm")

/** When it runs; null while it is switched off. */
fun statusText(s: Schedule, now: Long, zone: ZoneId): String? {
    val (start, end) = s.next?.let { (a, b) -> Instant.ofEpochSecond(a).atZone(zone) to Instant.ofEpochSecond(b).atZone(zone) } ?: return null
    if (s.active) return "On now, until ${HM.format(end)}"
    val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate()   // LocalDate.ofInstant needs Android 14
    val day = when (start.toLocalDate()) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        else -> start.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    }
    return "Next: $day, ${HM.format(start)} → ${HM.format(end)}"
}
