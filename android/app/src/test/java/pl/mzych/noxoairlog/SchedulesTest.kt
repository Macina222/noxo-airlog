package pl.mzych.noxoairlog

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.ALARM
import pl.mzych.noxoairlog.data.ControlState
import pl.mzych.noxoairlog.data.Level
import pl.mzych.noxoairlog.data.Oscillation
import pl.mzych.noxoairlog.data.SUNRISE
import pl.mzych.noxoairlog.data.SUNSET
import pl.mzych.noxoairlog.data.Schedule
import pl.mzych.noxoairlog.data.missing
import pl.mzych.noxoairlog.data.daysText
import pl.mzych.noxoairlog.data.parseSchedule
import pl.mzych.noxoairlog.data.settingsText
import pl.mzych.noxoairlog.data.statusText
import pl.mzych.noxoairlog.data.timesText
import pl.mzych.noxoairlog.data.toJson
import java.time.DayOfWeek
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.LocalDateTime
import java.time.ZoneId

/** data/Schedules.kt; the collector's side is collector/schedules.py. */
class SchedulesTest : CollectorTest() {
    private val zone = ZoneId.of("Europe/Warsaw")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toEpochSecond()
    private val night = Schedule(start = "23:30", end = "07:00", settings = ControlState(night = true))

    // ── JSON ──

    @Test fun jsonIsWhatTheCollectorExpects() {
        assertEquals(JSONObject("""{"on": true, "days": [0, 1, 2, 3, 4, 5, 6], "start": "23:30", "end": "07:00", "settings": {"night": true}}""").toString(),
            JSONObject(night.toJson(1.0, 2.0).toString()).toString())
        val all = Schedule(id = "ab", on = false, days = setOf(SUNDAY, MONDAY), start = SUNSET, end = ALARM, fallback = "08:00",
            settings = ControlState(power = true, night = false, fan = Level.Fixed(4), humidity = Level.Auto, oscillation = Oscillation.Preset(90)))
        val json = all.toJson(52.2, 21.0)
        assertEquals("[0,6]", json.getJSONArray("days").toString())
        assertEquals(listOf("ab", "sunset", "alarm", "08:00", 52.2, 21.0),
            listOf("id", "start", "end", "fallback", "lat", "lon").map { json.get(it) })
        assertEquals(setOf("power", "night", "fan", "humidity", "oscillation"), json.getJSONObject("settings").keys().asSequence().toSet())
        assertEquals(all.copy(home = 52.2 to 21.0), parseSchedule(JSONObject(json.toString())))
        assertEquals(setOf("lat", "lon"), night.copy(end = SUNRISE).toJson(1.0, 2.0).keys().asSequence().toSet() - night.toJson(1.0, 2.0).keys().asSequence().toSet())
    }

    /** Switching it on and off on a phone with another home, or none, must not move the sunset. */
    @Test fun savedHomeStays() {
        val saved = parseSchedule(night.copy(start = SUNSET).toJson(50.1, 19.9))
        val json = saved.copy(on = false).toJson(52.2, 21.0)
        assertEquals(listOf(50.1, 19.9), listOf(json.get("lat"), json.get("lon")))
        assertEquals(52.2, saved.copy(home = null).toJson(52.2, 21.0).get("lat"))
    }

    @Test fun powerOffAndHumidifierOffGoAlone() {
        fun settings(s: ControlState) = night.copy(settings = s).toJson(0.0, 0.0).getJSONObject("settings").toString()
        assertEquals("""{"power":false}""", settings(ControlState(power = false, night = true, fan = Level.Auto)))
        assertEquals("""{"humidifier":false}""", settings(ControlState(humidifier = false, humidity = Level.Fixed(50))))
    }

    @Test fun whatTheCollectorAdds() {
        val s = parseSchedule(JSONObject("""{"id": "ab", "on": true, "days": [0], "start": "23:30", "end": "alarm", "fallback": "09:00",
            "settings": {"night": true}, "active": true, "next": [100, 200], "note": "the purifier is not connected", "alarm_phone": "Pixel"}"""))
        assertEquals(listOf(true, 100L to 200L, "the purifier is not connected", "Pixel"), listOf(s.active, s.next, s.note, s.alarmPhone))
        val bare = parseSchedule(JSONObject("""{"id": "ab", "on": false, "days": [0], "start": "23:30", "end": "07:00",
            "settings": {"night": true}, "active": false, "next": null, "note": null, "alarm_phone": null}"""))
        assertEquals(listOf(null, null, null), listOf(bare.next, bare.note, bare.alarmPhone))
    }

    // ── rules and texts ──

    @Test fun saysWhatIsMissing() {
        assertNull(night.missing)
        assertEquals("Choose at least one day.", night.copy(days = emptySet()).missing)
        assertEquals("Choose at least one setting to change.", night.copy(settings = ControlState()).missing)
        assertEquals("It starts and ends at the same time.", night.copy(end = "23:30").missing)
        assertEquals("It starts and ends at the same time.", night.copy(end = ALARM, fallback = "23:30").missing)
        assertNull(night.copy(end = SUNRISE).missing)
    }

    @Test fun texts() {
        assertEquals("23:30 → 07:00", timesText(night))
        assertEquals("Sunset → sunrise", timesText(night.copy(start = SUNSET, end = SUNRISE)))
        assertEquals("23:30 → alarm", timesText(night.copy(end = ALARM)))
        val all = DayOfWeek.entries.toSet()
        assertEquals(listOf("Every day", "Mon–Fri", "Weekends", "Mon, Wed"),
            listOf(all, all - SATURDAY - SUNDAY, setOf(SATURDAY, SUNDAY), setOf(WEDNESDAY, MONDAY)).map(::daysText))
        assertEquals("Mon, Wed, Fri", daysText(setOf(FRIDAY, MONDAY, WEDNESDAY)))
        assertEquals("Night mode on", settingsText(night.settings))
        assertEquals("Power off", settingsText(ControlState(power = false)))
        assertEquals("Power on · Night mode off · Fan 4 · Humidifier 50% · Oscillation 90°", settingsText(ControlState(power = true,
            night = false, fan = Level.Fixed(4), humidity = Level.Fixed(50), oscillation = Oscillation.Preset(90))))
        assertEquals("Fan auto · Humidifier off · Oscillation off",
            settingsText(ControlState(fan = Level.Auto, humidifier = false, oscillation = Oscillation.Off)))
    }

    @Test fun status() {
        val now = at("2026-12-28T12:00")
        fun text(s: Schedule) = statusText(s, now, zone)
        val tonight = at("2026-12-28T23:30") to at("2026-12-29T06:50")
        assertEquals("Next: today, 23:30 → 06:50", text(night.copy(next = tonight)))
        assertEquals("Next: tomorrow, 00:30 → 06:50", text(night.copy(next = at("2026-12-29T00:30") to at("2026-12-29T06:50"))))
        assertEquals("Next: Saturday, 23:30 → 07:00", text(night.copy(next = at("2027-01-02T23:30") to at("2027-01-03T07:00"))))
        assertEquals("On now, until 06:50", text(night.copy(active = true, next = tonight)))
        assertNull(text(night))   // switched off
    }

    // ── requests ──

    private val alarmList = """{"schedules": [{"id": "ab", "on": true, "days": [0], "start": "23:30", "end": "alarm", "fallback": "09:00",
        "settings": {"night": true}}], "alarm": 500}"""
    private fun info(schedules: String) = """{"supported": true, "connected": true, "paired": true, "state": {}, """ + schedules.drop(1)
    private val posts get() = requests.filter { it.line.startsWith("POST /api/schedules ") }.map { it.body }

    @Test fun alarmIsSentOnlyWhenAScheduleUsesItAndItChanged() = runBlocking {
        pairedWith("abc")
        fun answers(schedules: String) { respond = { 200 to if (it.line.startsWith("GET")) info(schedules) else alarmList } }
        for ((schedules, next, sent) in listOf(
            Triple("""{"schedules": [], "alarm": null}""", 900L, emptyList()),
            Triple(alarmList, 500L, emptyList()),
            Triple(alarmList, 900L, listOf("""{"alarm":900}""")),
            Triple(alarmList, null, listOf("""{"alarm":null}""")),
        )) {
            requests.clear()
            nextAlarm = next
            answers(schedules)
            val control = newControl()
            control.syncAlarm(control.fetch())
            assertEquals(sent, posts)
        }
    }

    @Test fun olderCollectorHasNoSchedules() = runBlocking {
        answer = """{"supported": true, "connected": true, "paired": true, "state": {}}"""
        val control = newControl()
        assertNull(control.syncAlarm(control.fetch()).schedules)
        assertEquals(1, requests.size)
    }

    @Test fun modelSavesDeletesAndReportsProblems() = runBlocking {
        pairedWith("abc")
        var saved = 200 to """{"schedules": [], "alarm": null}"""
        respond = { if (it.line.startsWith("GET")) 200 to info("""{"schedules": [], "alarm": null}""") else saved }
        val model = ControlModel(newControl(), this)
        model.refresh()
        assertEquals(emptyList<Schedule>(), model.schedules)
        saved = 200 to alarmList
        nextAlarm = 500
        assertNull(model.saveSchedule(night.copy(end = ALARM)))
        assertEquals("ab", model.schedules?.single()?.id)
        saved = 400 to """{"error": "this schedule was deleted"}"""
        assertEquals("This schedule was deleted.", model.saveSchedule(night.copy(id = "x")))
        assertEquals("ab", model.schedules?.single()?.id)
        saved = 200 to """{"schedules": [], "alarm": null}"""
        assertNull(model.deleteSchedule("ab"))
        assertEquals("""{"delete":"ab"}""", posts.last())
        assertEquals(emptyList<Schedule>(), model.schedules)
    }
}
