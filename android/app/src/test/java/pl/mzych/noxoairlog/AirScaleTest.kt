package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.mzych.noxoairlog.data.AirScale
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.Demo
import pl.mzych.noxoairlog.data.buildDailyReport
import java.io.File
import java.time.Instant
import java.time.ZoneId

class AirScaleTest {
    private fun classes(s: AirScale, key: String, vararg v: Double) = v.map { s.classOf(key, it) }

    @Test fun ijpIsUnchanged() {
        assertEquals(listOf(0, 1, 1, 2, 5, 6), classes(AirScale.IJP, "pm25", 13.0, 13.1, 35.0, 55.0, 250.0, 251.0))
        assertEquals(listOf(0, 6), classes(AirScale.IJP, "voc", 2.0, 9.6))
    }

    /** EEA bands revised in 2024. */
    @Test fun europeanBands() {
        assertEquals(listOf(0, 1, 2, 3, 4, 5), classes(AirScale.EUROPEAN, "pm25", 5.0, 15.0, 50.0, 90.0, 140.0, 141.0))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), classes(AirScale.EUROPEAN, "pm10", 15.0, 45.0, 120.0, 195.0, 270.0, 271.0))
        assertNull(AirScale.EUROPEAN.classOf("voc", 5.0))
    }

    /** EPA table 6; values between two bands (9.05) are cut to 0.1 (PM10: to 1) first. */
    @Test fun usBands() {
        assertEquals(listOf(0, 0, 1, 1, 2, 3, 4, 5), classes(AirScale.US, "pm25", 9.0, 9.05, 9.1, 35.4, 55.4, 125.4, 225.4, 225.5))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), classes(AirScale.US, "pm10", 54.9, 154.0, 254.0, 354.0, 424.0, 425.0))
    }

    @Test fun indexFollowsTheHomeCountry() {
        assertEquals(AirScale.IJP, AirScale.forCountry("PL"))
        assertEquals("US", AirScale.forCountry("US").name)
        assertEquals("US", AirScale.forCountry("PR").name)   // Puerto Rico has its own code
        for (c in listOf("DE", "GB", "JP", null)) assertEquals("country $c", "EUROPEAN", AirScale.forCountry(c).name)
    }

    @Test fun everyClassHasALevel() = AirScale.entries.forEach { s ->
        assertEquals(s.levels.last(), s.pm25Level(10_000.0))
    }

    @Test fun reportSharesAddUpForEveryScale() {
        val rows = Demo.parseReadings(File("src/main/assets/demo/readings.csv").readText(), 1_800_000_000L)
        val day = Instant.ofEpochSecond(rows.last().t).atZone(ZoneId.of("Europe/Warsaw")).toLocalDate().minusDays(1)
        val stats = buildDailyReport(rows, day, AppSettings.DEFAULT_THRESHOLDS).current
        AirScale.entries.forEach { s ->
            val shares = stats.indexShares.getValue(s)
            assertEquals(s.levels.size, shares.size)
            assertEquals(100.0, shares.sum(), 1e-6)
        }
    }
}
