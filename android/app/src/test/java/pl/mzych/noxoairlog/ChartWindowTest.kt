package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.ChartWindow
import pl.mzych.noxoairlog.data.Demo
import pl.mzych.noxoairlog.data.dayRangeText
import pl.mzych.noxoairlog.data.dayWindow
import pl.mzych.noxoairlog.data.inWindow
import pl.mzych.noxoairlog.data.lastHours
import pl.mzych.noxoairlog.data.spikeTimeline
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

class ChartWindowTest {
    private val zone = ZoneId.of("Europe/Warsaw")
    private fun at(d: LocalDate) = d.atStartOfDay(zone).toEpochSecond()
    private val dec1 = LocalDate.of(2026, 12, 1)

    @Test fun pastDaysAreWhole() =
        assertEquals(ChartWindow(at(dec1), at(dec1.plusDays(3)) - 1), dayWindow(dec1, dec1.plusDays(2), at(dec1.plusDays(9)), zone))

    @Test fun rangeWithTodayEndsAtTheNewestReading() {
        val newest = at(dec1) + 5 * 3600
        assertEquals(ChartWindow(at(dec1), newest), dayWindow(dec1, dec1, newest, zone))
    }

    @Test fun rangeAfterTheNewestReadingStaysValid() {
        val w = dayWindow(dec1, dec1, at(dec1) - 60, zone)
        assertTrue(w.end > w.start)
    }

    /** Clocks go back on 25 Oct 2026: that day is 25 h long. */
    @Test fun clockChangeDay() {
        val d = LocalDate.of(2026, 10, 25)
        assertEquals(25 * 3600L - 1, dayWindow(d, d, at(dec1), zone).let { it.end - it.start })
    }

    @Test fun rangeTexts() {
        assertEquals("1 Dec 2026", dayRangeText(dec1, dec1))
        assertEquals("1–14 Dec 2026", dayRangeText(dec1, dec1.plusDays(13)))
        assertEquals("28 Nov – 3 Dec 2026", dayRangeText(LocalDate.of(2026, 11, 28), LocalDate.of(2026, 12, 3)))
        assertEquals("30 Dec 2026 – 2 Jan 2027", dayRangeText(LocalDate.of(2026, 12, 30), LocalDate.of(2027, 1, 2)))
    }

    private val rows = Demo.parseReadings(File("src/main/assets/demo/readings.csv").readText(), 1_800_000_000L)

    @Test fun inWindowMatchesAFilter() {
        val newest = rows.last().t
        listOf(lastHours(24, newest), ChartWindow(newest - 500_000, newest - 300_000), ChartWindow(newest + 1, newest + 9), ChartWindow(0, 9))
            .forEach { w -> assertEquals(rows.filter { it.t in w.start..w.end }, rows.inWindow(w)) }
    }

    /** A past window lists the same events, with the same causes, as the full timeline does for that time. */
    @Test fun spikesStopAtTheEndOfTheWindow() {
        val thr = mapOf("pm25" to 15.0, "pm10" to 45.0, "voc" to 4.0, "nox" to 4.0, "hcho" to 0.1)
        val from = rows.last().t - 10 * 86400L
        val to = rows.last().t - 4 * 86400L
        val want = spikeTimeline(rows, thr, emptyList(), from).filter { it.event.start <= to }
        assertTrue(want.isNotEmpty())
        assertEquals(want, spikeTimeline(rows, thr, emptyList(), from, to))
    }

    /** The min–max band keeps every extreme, but one huge peak does not set the scale. */
    @Test fun bandKeepsExtremesAndScaleIgnoresOnePeak() {
        val w = ChartWindow(rows.last().t - 7 * 86400L, rows.last().t)
        val peakAt = rows.size - 5000
        val data = rows.mapIndexed { i, r -> if (i == peakAt) r.copy(pm25 = 627.0) else r }.inWindow(w)
        val band = bucketExtremes(data, "pm25", w.start, w.end)
        assertEquals(627.0, band.mapNotNull { it?.endInclusive }.max(), 0.0)
        assertEquals(data.mapNotNull { it.pm25 }.min(), band.mapNotNull { it?.start }.min(), 0.0)
        assertTrue(bandScale(band)!!.endInclusive < 100)
        assertEquals(null, bandScale(listOf(null, null)))
    }
}
