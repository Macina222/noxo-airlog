package pl.mzych.noxoairlog.data

import org.json.JSONArray
import org.json.JSONObject

/*
 * Which push notifications the collector sends, and when it stays quiet. Stored on the collector and shared by all paired
 * phones, because they all listen to one ntfy topic.
 * Design: docs/superpowers/specs/2026-12-30-manage-notifications-design.md
 */

enum class PushGroup(val label: String) { AIR("Air at home"), PURIFIER("Purifier"), OUTSIDE("Outside"), COLLECTOR("Collector") }

/** What can be turned off. [key] as in NOTIFICATIONS in collector/control.py. */
enum class PushRule(val key: String, val label: String, val group: PushGroup) {
    PM25("indoor_pm25", "PM2.5 high", PushGroup.AIR),
    VOC("indoor_voc", "VOC high", PushGroup.AIR),
    HCHO("indoor_hcho", "Formaldehyde high", PushGroup.AIR),
    TANK("water_tank", "Water tank empty or out", PushGroup.PURIFIER),
    TANK_QUESTION("tank_question", "\"Water tank filled?\" question", PushGroup.PURIFIER),
    FILTER("filter", "Filter running low", PushGroup.PURIFIER),
    SCHEDULE("schedule_missed", "Schedule didn't work", PushGroup.PURIFIER),
    STORM("forecast_storm", "Thunderstorm", PushGroup.OUTSIDE),
    GUSTS("forecast_gusts", "Strong gusts", PushGroup.OUTSIDE),
    SMOG("forecast_smog", "Smog rising", PushGroup.OUTSIDE),
    AIRING("forecast_airing", "Good time to air", PushGroup.OUTSIDE),
    STALE("collector_stale", "No data from the purifier", PushGroup.COLLECTOR),
    POWER("collector_power", "Collector unplugged or low", PushGroup.COLLECTOR),
}

/** Quiet hours are full hours, [from] until [to]; they are kept while [quiet] is off. */
data class NotificationSettings(
    val quiet: Boolean,
    val from: Int,
    val to: Int,
    val enabled: Map<String, Boolean>,
    val topicSet: Boolean,      // false: setup.py --notify was not run, so nothing is sent
    val locationSet: Boolean,   // false: no forecast, so nothing from PushGroup.OUTSIDE
)

internal fun parseNotifications(json: JSONObject): NotificationSettings {
    val hours = json.getJSONArray("quiet_hours")
    val enabled = json.getJSONObject("enabled")
    return NotificationSettings(
        quiet = json.getBoolean("quiet"),
        from = hours.getInt(0),
        to = hours.getInt(1),
        enabled = enabled.keys().asSequence().associateWith(enabled::getBoolean),
        topicSet = json.getBoolean("topic_set"),
        locationSet = json.getBoolean("location_set"),
    )
}

internal fun NotificationSettings.toJson(): JSONObject = JSONObject()
    .put("quiet", quiet)
    .put("quiet_hours", JSONArray(listOf(from, to)))
    .put("enabled", JSONObject(enabled))

fun NotificationSettings.summary(): String {
    val rules = PushRule.entries.filter { locationSet || it.group != PushGroup.OUTSIDE }
    return "${rules.count { enabled[it.key] == true }} of ${rules.size} on · " + if (quiet) "Quiet $from:00–$to:00" else "No quiet hours"
}
