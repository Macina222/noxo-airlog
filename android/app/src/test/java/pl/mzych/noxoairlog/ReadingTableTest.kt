package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import pl.mzych.noxoairlog.data.TankNotes
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.Demo
import pl.mzych.noxoairlog.data.Reading
import pl.mzych.noxoairlog.data.ReadingTable
import pl.mzych.noxoairlog.data.buildDailyReport
import pl.mzych.noxoairlog.data.buildMonthlyReport
import pl.mzych.noxoairlog.data.buildWeeklyReport
import pl.mzych.noxoairlog.data.between
import pl.mzych.noxoairlog.data.firstAtOrAfter
import pl.mzych.noxoairlog.data.lastAtOrBefore
import pl.mzych.noxoairlog.data.lastPerTimestamp
import pl.mzych.noxoairlog.data.timeAt
import pl.mzych.noxoairlog.data.mondayOf
import pl.mzych.noxoairlog.data.predictMaintenance
import pl.mzych.noxoairlog.data.spikeTimeline
import pl.mzych.noxoairlog.data.REPORT_ZONE
import java.io.File
import java.time.Instant
import java.time.YearMonth

/** The compact history store gives back exactly what went in, and the app computes the same from it. */
class ReadingTableTest {
    private val demo: List<Reading> by lazy {
        Demo.parseReadings(File("src/main/assets/demo/readings.csv").readText(), newest = 1_800_000_000L)
    }

    private fun tableOf(rows: List<Reading>) = ReadingTable().apply { rows.forEach(::add) }.snapshot()

    private fun r(t: Long, pm25: Double? = 5.0, wacd: String = "NONE") =
        Reading(t, pm25, 8.0, 0.5, 0.3, 0.012, 21.31, 48.0, misting = true, powerOn = true, wacd = wacd,
            hflr = 90.0, cltr = 237.0, wath = 1350.0, cdrr = 60.0, clsc = "CLNO")

    @Test
    fun twoWeeksOfRealReadingsRoundTripExactly() {
        val stored = tableOf(demo)
        assertEquals(demo.size, stored.size)
        for (i in demo.indices) assertEquals("row $i", demo[i], stored[i])
    }

    @Test
    fun valuesTheDeviceCannotSendBecomeMissing() {
        val stored = tableOf(listOf(r(1, pm25 = 40_000.0), r(2, pm25 = Double.NaN), r(3, pm25 = null), r(4, pm25 = -3.0)))
        assertNull(stored[0].pm25)
        assertNull(stored[1].pm25)
        assertNull(stored[2].pm25)
        assertEquals(-3.0, stored[3].pm25!!, 0.0)
        assertEquals(8.0, stored[0].pm10!!, 0.0)   // the rest of the row is kept
    }

    @Test
    fun snapshotDoesNotChangeWhenMoreRowsArrive() {
        val table = ReadingTable()
        table.add(r(1)); table.add(r(2))
        val before = table.snapshot()
        repeat(5000) { table.add(r(3L + it)) }   // forces the columns to grow
        assertEquals(listOf(r(1), r(2)), before)
        assertEquals(5002, table.snapshot().size)
        assertEquals(r(5002), table.snapshot().last())
    }

    @Test
    fun tooManyDistinctCodesFallBackToNotLogged() {
        val stored = tableOf((0 until 300).map { r(it.toLong(), wacd = "W$it") })
        assertEquals("W0", stored[0].wacd)
        assertEquals("", stored[299].wacd)
    }

    @Test
    fun lastPerTimestampKeepsTheLastOfEachDuplicate() {
        val a = r(1, pm25 = 1.0); val b = r(1, pm25 = 2.0); val c = r(2); val d = r(3, pm25 = 3.0); val e = r(3, pm25 = 4.0)
        assertEquals(listOf(b, c, e), listOf(a, b, c, d, e).lastPerTimestamp())
        val clean = listOf(a, c, d)
        assertSame(clean, clean.lastPerTimestamp())
    }

    @Test
    fun timeScansMatchFilterAndIndexOf() {
        // Out of order (a clock jump) and duplicated times, on a plain list, the store and the dedup view.
        val rows = listOf(10L, 20, 20, 30, 15, 40, 40, 50).map { r(it) }
        for (list in listOf(rows, tableOf(rows), tableOf(rows).lastPerTimestamp())) {
            for (t in listOf(0L, 15, 20, 25, 40, 50, 60)) {
                assertEquals(list.indexOfFirst { it.t >= t }, list.firstAtOrAfter(t))
                assertEquals(list.indexOfLast { it.t <= t }, list.lastAtOrBefore(t))
                assertEquals(list.filter { it.t in t until t + 20 }, list.between(t, t + 20))
            }
            assertEquals(list.map { it.t }, list.indices.map { list.timeAt(it) })
        }
    }

    @Test
    fun predictionsReportsAndSpikesAreTheSameFromTheCompactStore() {
        val stored = tableOf(demo)
        val thresholds = AppSettings.DEFAULT_THRESHOLDS
        val newestDay = Instant.ofEpochSecond(demo.last().t).atZone(REPORT_ZONE).toLocalDate()
        assertEquals(predictMaintenance(demo), predictMaintenance(stored))
        for (day in listOf(newestDay, newestDay.minusDays(3)))
            assertEquals(buildDailyReport(demo, day, thresholds), buildDailyReport(stored, day, thresholds))
        val week = mondayOf(newestDay).minusWeeks(1)
        assertEquals(buildWeeklyReport(demo, week, thresholds), buildWeeklyReport(stored, week, thresholds))
        val month = YearMonth.from(newestDay)
        assertEquals(buildMonthlyReport(demo, month, thresholds, TankNotes()), buildMonthlyReport(stored, month, thresholds, TankNotes()))
        val from = demo.last().t - 7 * 86400
        assertEquals(spikeTimeline(demo, thresholds, emptyList(), from), spikeTimeline(stored, thresholds, emptyList(), from))
    }
}
