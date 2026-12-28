package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.Levels
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.Reading
import pl.mzych.noxoairlog.data.buildWeeklyReport
import pl.mzych.noxoairlog.data.dayStats
import pl.mzych.noxoairlog.data.sameStretch
import java.time.LocalDate
import java.time.LocalDateTime

/** Report numbers worked out by hand. */
class ReportsTest {
    private val limits = AppSettings.DEFAULT_THRESHOLDS
    private val monday = LocalDate.of(2026, 11, 30)
    private val start = monday.atStartOfDay(REPORT_ZONE).toEpochSecond()

    private fun r(minute: Int, pm25: Double, misting: Boolean = false) =
        Reading(start + minute * 60L, pm25, null, null, null, null, null, null, misting)

    @Test fun sharesAreWeightedByTimeAndGapsDoNotCount() {
        // 00:00–00:04 clean, nothing logged until 01:00, then 01:00–01:04 at 40 µg/m³ (Moderate) with mist.
        val rows = (0..4).map { r(it, 5.0) } + (60..64).map { r(it, 40.0, misting = true) }
        val s = dayStats(rows, start, start + 86_400, limits)
        // Clean: 4 × 1 min + 5 min (the most one reading counts for) = 9 min. Moderate: 5 × 1 min.
        assertEquals(9 / 14.0 * 100, s.goodPct, 1e-9)
        assertEquals(5 / 14.0 * 100, s.tierShares[1], 1e-9)
        assertEquals(5.0, s.minutesAbove.getValue("pm25"), 1e-9)
        assertEquals(5 / 60.0, s.mistHours, 1e-9)
        assertEquals(start + 3_600, s.peak!!.t)
        assertEquals(22.5, s.avg.getValue("pm25")!!, 1e-9)
        assertEquals(5 / 36.0, s.hourlySeverity[0]!!, 1e-9)
        assertEquals(1 + 4 / 18.0, s.hourlySeverity[1]!!, 1e-9)
        assertNull(s.hourlySeverity[2])
        assertNull(s.cleanestHour)   // fewer than 10 readings in any hour
    }

    @Test fun weekHasLevelsAndOnlyDaysWithData() {
        val w = buildWeeklyReport((0..100).map { r(it, it.toDouble()) }, monday, limits)
        assertEquals(Levels(median = 50.0, p95 = 95.0, max = 100.0), w.levels["pm25"])
        assertNull(w.levels["voc"])
        assertEquals(listOf(true, false, false, false, false, false, false), w.days.map { it.hasData })
        assertEquals(false, w.previous.hasData)
    }

    /** The earlier period may be shorter: its part must not run into the one it is compared with. */
    @Test fun earlierPeriodEndsBeforeThisOne() {
        fun end(prevStart: String, start: String, now: String): String {
            fun at(t: String) = LocalDateTime.parse(t).atZone(REPORT_ZONE)
            val s = at(start).toEpochSecond()
            return java.time.Instant.ofEpochSecond(sameStretch(at(prevStart), s, at(now).toEpochSecond() - s))
                .atZone(REPORT_ZONE).toLocalDateTime().toString()
        }
        assertEquals("2026-11-28T12:00", end("2026-11-01T00:00", "2026-12-01T00:00", "2026-12-28T12:00"))
        assertEquals("2026-12-01T00:00", end("2026-11-01T00:00", "2026-12-01T00:00", "2026-12-31T12:00"))
        assertEquals("2027-03-01T00:00", end("2027-02-01T00:00", "2027-03-01T00:00", "2027-03-31T12:00"))
        assertEquals("2026-10-25T00:00", end("2026-10-24T00:00", "2026-10-25T00:00", "2026-10-25T23:30"))   // a day of 25 h
    }
}
