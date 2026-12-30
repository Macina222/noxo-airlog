package pl.mzych.noxoairlog

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import pl.mzych.noxoairlog.data.PushRule
import pl.mzych.noxoairlog.data.parseNotifications
import pl.mzych.noxoairlog.data.summary
import pl.mzych.noxoairlog.data.toJson

class NotificationsTest {
    private fun settings(vararg off: String, quiet: Boolean = true, location: Boolean = true) = parseNotifications(JSONObject()
        .put("quiet", quiet).put("quiet_hours", org.json.JSONArray(listOf(23, 7)))
        .put("enabled", JSONObject(PushRule.entries.associate { it.key to (it.key !in off) }))
        .put("topic_set", true).put("location_set", location))

    @Test fun parsesAndSendsBack() {
        val json = settings("filter").toJson()
        assertEquals(setOf("quiet", "quiet_hours", "enabled"), json.keys().asSequence().toSet())
        assertEquals("[23,7]", json.getJSONArray("quiet_hours").toString())
        assertEquals(true, json.getBoolean("quiet"))
        assertEquals(PushRule.entries.associate { it.key to (it != PushRule.FILTER) },
            json.getJSONObject("enabled").let { e -> e.keys().asSequence().associateWith(e::getBoolean) })
    }

    @Test fun summary() {
        assertEquals("11 of 13 on · Quiet 23:00–7:00", settings("filter", "indoor_voc").summary())
        assertEquals("11 of 13 on · No quiet hours", settings("filter", "indoor_voc", quiet = false).summary())
        assertEquals("9 of 9 on · Quiet 23:00–7:00", settings(location = false).summary())
    }

    /** The collector refuses settings with other keys. */
    @Test fun rulesMatchTheCollector() {
        val control = listOf("../../collector/control.py", "../collector/control.py").map(::File).first { it.exists() }
        val names = Regex("""(?s)\nNOTIFICATIONS = \((.*?)\)""").find(control.readText())!!.groupValues[1]
        assertEquals(Regex("\"(\\w+)\"").findAll(names).map { it.groupValues[1] }.toList(), PushRule.entries.map { it.key })
    }
}
