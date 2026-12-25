package pl.mzych.noxoairlog

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.Demo
import pl.mzych.noxoairlog.data.TankNotes
import pl.mzych.noxoairlog.data.buildDailyReport
import pl.mzych.noxoairlog.data.dayTakeaways
import pl.mzych.noxoairlog.data.dayVerdict
import pl.mzych.noxoairlog.data.parseNow
import pl.mzych.noxoairlog.data.predictMaintenance
import pl.mzych.noxoairlog.widget.WidgetSnapshot
import pl.mzych.noxoairlog.widget.buildSnapshot
import pl.mzych.noxoairlog.widget.parseSnapshot
import java.io.File
import java.time.LocalDate

/** The home screen widgets' values, built from the demo data. */
class WidgetSnapshotTest {
    private val nowS = 1_800_000_000L   // 15 Jan 2027, 09:00 in Warsaw
    private val day = LocalDate.of(2027, 1, 15)
    private fun asset(name: String) = File("src/main/assets/demo/$name").readText()
    private val now = parseNow(JSONObject(asset("now.json")).put("age_seconds", 40))
    private val rows = Demo.parseReadings(asset("readings.csv"), nowS)
    private val report = buildDailyReport(rows, day, emptyMap())

    private fun build(previous: WidgetSnapshot? = null, history: Boolean = true, demo: Boolean = false) = buildSnapshot(
        now, mapOf("pm25" to listOf(1.0, null, 2.5)), if (history) predictMaintenance(rows, TankNotes()) else null, if (history) report else null,
        previous, demo, nowS, 19.0..24.0, 40.0..60.0,
    )

    @Test
    fun survivesSavingAndLoading() {
        val s = build()
        assertEquals(7, s.sensors.size)
        assertEquals(3, s.upkeep.size)
        assertEquals(nowS - 40, s.readAt)
        assertEquals(s, parseSnapshot(s.toJson()))
        val bare = s.copy(day = null, upkeep = emptyList())
        assertEquals(bare, parseSnapshot(bare.toJson()))
        assertEquals(s.copy(day = s.day!!.copy(deltaPp = null)), parseSnapshot(s.copy(day = s.day!!.copy(deltaPp = null)).toJson()))
        assertNull(parseSnapshot("{\"demo\":"))
    }

    @Test
    fun refreshWithoutHistoryKeepsStateAndReport() {
        val full = build()
        val next = build(previous = full, history = false)
        assertEquals(full.upkeep, next.upkeep)
        assertEquals(full.day, next.day)
    }

    @Test
    fun demoValuesNeverCarryOverToRealOnes() {
        val real = build(previous = build(demo = true), history = false, demo = false)
        assertTrue(real.upkeep.isEmpty())
        assertNull(real.day)
    }

    @Test
    fun yesterdaysReportIsNotToday() {
        val s = build()
        assertEquals(report.current.goodPct, s.dayOn(day)!!.goodPct, 1e-9)
        assertNull(s.dayOn(day.plusDays(1)))
    }

    @Test
    fun oldAfterTwoMissedRefreshes() {
        val s = build()
        assertFalse(s.isOld(nowS + 60 * 60))
        assertTrue(s.isOld(nowS + 70 * 60))
    }

    @Test
    fun missingValueIsADash() {
        val s = buildSnapshot(now.copy(temperatureC = null, pollutants = now.pollutants.map { it.copy(value = null) }),
            emptyMap(), null, null, null, false, nowS, 19.0..24.0, 40.0..60.0)
        assertEquals("—", s.sensors.first { it.key == "pm25" }.value)
        assertEquals("—", s.sensors.first { it.key == "temp_c" }.value)
    }

    @Test
    fun emptyTankIsAnAlertOnItsLine() {
        fun water(code: String) = buildSnapshot(now.copy(device = now.device.copy(waterAlertCode = code)), emptyMap(),
            predictMaintenance(rows, TankNotes()), report, null, false, nowS, 19.0..24.0, 40.0..60.0).upkeep.first()
        assertEquals("Water tank is empty", water("TNKE").alert)
        assertNull(water("NONE").alert)
    }

    @Test
    fun verdictEdgesAndTakeaways() {
        assertEquals("Excellent air", dayVerdict(98.0, "day").title)
        assertEquals("Good day", dayVerdict(97.9, "day").title)
        assertEquals("Mixed week", dayVerdict(75.0, "week").title)
        assertEquals("Rough month", dayVerdict(74.9, "month").title)
        val clean = report.current.copy(goodPct = 99.0, minutesAbove = emptyMap())
        assertTrue(dayTakeaways(clean).first().text.startsWith("Good air for 99"))
        assertEquals("Stayed under all your alert limits.", dayTakeaways(clean).last().text)
        assertEquals("Above your limits: PM2.5 1 h 30 min", dayTakeaways(clean.copy(minutesAbove = mapOf("pm25" to 90.0))).last().text)
    }
}
