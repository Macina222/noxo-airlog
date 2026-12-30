package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.ForecastHour
import pl.mzych.noxoairlog.data.comfortStatus
import pl.mzych.noxoairlog.data.dayTemperature
import java.time.LocalDateTime

/** data/Humidity.kt and AppSettings.optimalHumidity. */
class HumidityTest {
    private fun top(outsideC: Double?) = AppSettings.optimalHumidity(20.7, outsideC).endInclusive

    @Test fun theColderOutsideTheLessHumidity() {
        assertEquals(listOf(57, 57, 54, 49, 44, 40), listOf(null, 5.0, 0.0, -5.0, -10.0, -15.0).map { Math.round(top(it)).toInt() })
        assertEquals("warmer outside changes nothing", top(null), top(30.0), 0.0)
    }

    @Test fun inAHardFrostTheRangeStaysARange() {
        for (outside in listOf(-20.0, -40.0)) {
            val r = AppSettings.optimalHumidity(20.7, outside)
            assertEquals(true, r.start <= r.endInclusive && r.start >= AppSettings.humBand.start)
        }
    }

    @Test fun theStatusFitsTheNumbersOnTheScreen() {
        fun humidity(v: Double) = comfortStatus(v, 37.03..51.8, decimals = 0).first
        assertEquals("52 % of 37–52 %", "Optimal", humidity(52.0))
        assertEquals("37 % of 37–52 %", "Optimal", humidity(37.0))
        assertEquals(listOf("Below comfort", "Above comfort"), listOf(humidity(36.0), humidity(53.0)))
        fun temperature(v: Double) = comfortStatus(v, 19.0..24.0, decimals = 1).first
        assertEquals(listOf("Optimal", "Above comfort"), listOf(temperature(24.04), temperature(24.06)))
    }

    @Test fun theDayIsTheNext24Hours() {
        val now = LocalDateTime.parse("2026-12-29T12:30")
        // Two hours that have passed, 24 h at -5 °C, then warm.
        val hours = List(40) { ForecastHour(now.withMinute(0).plusHours(it - 2L), if (it in 2..25) -5.0 else 20.0, null, null, null, null, null, null, null, null, null) }
        assertEquals(-5.0, dayTemperature(hours, now)!!, 1e-9)
        assertNull(dayTemperature(hours.take(8), now))
    }
}
