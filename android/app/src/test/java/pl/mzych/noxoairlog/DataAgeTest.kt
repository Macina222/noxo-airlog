package pl.mzych.noxoairlog

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.isStale
import pl.mzych.noxoairlog.data.parseNow
import pl.mzych.noxoairlog.data.roughAge
import pl.mzych.noxoairlog.data.readAt
import java.io.File
import java.time.LocalDate
import javax.xml.parsers.DocumentBuilderFactory

class DataAgeTest {
    private fun nowAged(seconds: Int) =
        parseNow(JSONObject(File("src/main/assets/demo/now.json").readText()).put("age_seconds", seconds))

    @Test fun ageUsesTheLargestSensibleUnit() {
        assertEquals("0 s", roughAge(-3))   // clocks a little apart
        assertEquals("45 s", roughAge(45))
        assertEquals("2 min", roughAge(120))
        assertEquals("119 min", roughAge(7_199))
        assertEquals("12 h", roughAge(43_200))
        assertEquals("3 days", roughAge(3 * 86_400))
    }

    @Test fun readingsAreStaleFrom15Minutes() {
        assertFalse(nowAged(899).isStale)
        assertTrue(nowAged(900).isStale)
    }

    @Test fun theDateIsLeftOutToday() {
        val now = parseNow(JSONObject(File("src/main/assets/demo/now.json").readText()).put("timestamp_display", "05 Jan 2027, 16:39"))
        assertEquals("16:39", now.readAt(LocalDate.of(2027, 1, 5)))
        assertEquals("05 Jan 2027, 16:39", now.readAt(LocalDate.of(2027, 1, 6)))
    }

    /** The app promises that readings stay on the user's devices: only the settings file may go to Google. */
    @Test fun cloudBackupTakesOnlySettings() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/data_extraction_rules.xml"))
        val cloud = doc.getElementsByTagName("cloud-backup").item(0) as org.w3c.dom.Element
        val includes = cloud.getElementsByTagName("include")
        assertEquals(1, includes.length)
        val only = includes.item(0) as org.w3c.dom.Element
        assertEquals("sharedpref" to "settings.xml", only.getAttribute("domain") to only.getAttribute("path"))
    }
}
