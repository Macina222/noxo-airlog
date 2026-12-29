package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.timeTicks
import pl.mzych.noxoairlog.data.valueTicks
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class ChartAxisTest {
    private val zone = ZoneId.of("Europe/Warsaw")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(zone).toEpochSecond()
    private fun hours(from: String, to: String) = timeTicks(at(from), at(to), zone).times.map { Instant.ofEpochSecond(it).atZone(zone).hour }

    private fun ticks(lo: Double, hi: Double, decimals: Int) = valueTicks(lo, hi, decimals).map { "%.${decimals}f".format(it) }

    @Test fun valuesAreRound() {
        assertEquals(listOf("0", "5", "10"), ticks(0.0, 10.8, 0))
        assertEquals(listOf("0", "2", "4", "6", "8"), ticks(0.0, 8.6, 0))
        assertEquals(listOf("0.00", "0.02", "0.04", "0.06", "0.08", "0.10"), ticks(0.0, 0.1, 2))
        assertEquals(listOf("20", "22", "24"), ticks(18.7, 24.2, 0))
    }

    /** A flat line without decimals: "3 3 3 4" would be wrong. */
    @Test fun noLabelTwice() {
        assertEquals(listOf("3", "4"), ticks(2.9, 4.1, 0))
        assertEquals(listOf("0", "200", "400", "600"), ticks(0.0, 627.0, 0))
    }

    @Test fun fullHoursUpToTwoDays() {
        assertEquals(listOf(12, 14, 16), hours("2026-12-29T10:38", "2026-12-29T16:38"))
        assertEquals(listOf(18, 0, 6, 12), hours("2026-12-28T16:38", "2026-12-29T16:38"))
    }

    @Test fun midnightsForLongerRanges() {
        val week = timeTicks(at("2026-12-22T16:38"), at("2026-12-29T16:38"), zone)
        assertTrue(week.wholeDays)
        assertEquals(7, week.times.size)
        val year = timeTicks(at("2026-01-01T00:00"), at("2026-12-29T16:38"), zone)
        assertTrue("${year.times.size}", year.times.size in 4..6)
    }

    /** 25 October 2026 has 25 hours. */
    @Test fun clockChange() =
        assertEquals(listOf(0, 6, 12, 18), hours("2026-10-24T23:00", "2026-10-25T21:59"))
}
