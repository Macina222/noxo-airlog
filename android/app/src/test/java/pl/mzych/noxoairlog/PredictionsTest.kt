package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.Reading
import pl.mzych.noxoairlog.data.predictMaintenance

/** Filter and deep clean predictions worked out by hand; the water tank is in TankEventsTest. */
class PredictionsTest {
    /** A reading every 15 min, always running. Steps down after 10 h and 50 h, i.e. 40 h for the measured step. */
    private fun rows(value: (level: Int) -> Reading) = (0..200).map { i ->
        value(if (i < 40) 0 else if (i < 200) 1 else 2).copy(t = 1_798_000_000L + i * 900, powerOn = true)
    }

    private val blank = Reading(0, null, null, null, null, null, null, null, misting = false)

    @Test fun filterUsesTheMeasuredHoursPerPercent() {
        val rows = rows { blank.copy(hflr = 80.0 - it) }
        val f = predictMaintenance(rows)!!.filter!!
        // 78 % left × 40 h = 3120 h; it runs 24 h a day → 130 days.
        assertEquals("78%", f.ringMain)
        assertEquals("Replace around 4 May 2027", f.headline)
        assertEquals("About 130 days left", f.detail)
        // The filter before this one does not count.
        val old = (1..20).map { blank.copy(t = rows[0].t - it * 900, powerOn = true, hflr = 2.0) }.reversed()
        assertEquals(f, predictMaintenance(old + rows)!!.filter)
    }

    @Test fun deepCleanUsesTheMeasuredCounter() {
        val d = predictMaintenance(rows { blank.copy(cltr = 100.0 - it, wath = 1350.0) })!!.deepClean
        // 98 h on the counter × 40 real hours for each = 3920 h → 163 days.
        assertEquals("98h", d.ringMain)
        assertEquals("About 163 days left · mists 0.0 h a day", d.detail)
        assertEquals(98 / 1350f, d.progress, 1e-6f)
        assertEquals(false, d.dueSoon)
    }

    /** No step on the counter yet: the rated life is used, and the card says so. */
    @Test fun ratedLifeIsARoughEstimate() {
        val f = predictMaintenance(rows { blank.copy(hflr = 80.0) })!!.filter!!
        assertEquals("About 146 days left · rough estimate", f.detail)
    }

    @Test fun runningDeepCleanShowsItsCountdown() {
        val d = predictMaintenance(listOf(blank.copy(t = 1_798_000_000L, cltr = 0.0, cdrr = 30.0, clsc = "CLNO")))!!.deepClean
        assertEquals("30m", d.ringMain)
        assertEquals(0.5f, d.progress, 1e-6f)
    }
}
