package pl.mzych.noxoairlog

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.ForecastHour
import pl.mzych.noxoairlog.data.OutdoorNow
import java.time.LocalDateTime

class TipsModelTest {
    private val outdoor = OutdoorNow(12.0, 20.0, 3.0, 80.0, 0.0, "Warszawa, ul. Wokalna", 3.9, "gios")
    private val hour = ForecastHour(LocalDateTime.parse("2026-12-02T18:00"), 3.0, 80.0, 0.0, 5.0, 0.0, 3, 10.0, 20.0, 12.0, 20.0)

    @Test
    fun keepsLastOutlookOnError() = runBlocking {
        var calls = 0
        val model = TipsModel { _, _ ->
            calls++
            if (calls == 1) outdoor to listOf(hour) else error("offline")
        }
        model.refreshOnce(52.0, 21.0)
        assertNull(model.error)
        model.refreshOnce(52.0, 21.0)
        assertEquals(outdoor, model.outdoor)
        assertEquals(listOf(hour), model.forecast)
        assertNotNull(model.error)
    }

    /** The 30-min timer stops while the phone sleeps, so coming back to the app has to check the age itself. */
    @Test
    fun outdatedAfter30Minutes() = runBlocking {
        val model = TipsModel { _, _ -> outdoor to listOf(hour) }
        assertFalse(model.isOutdated())   // the first load is on its way
        model.refreshOnce(52.0, 21.0)
        val loaded = model.lastUpdated!!
        assertFalse(model.isOutdated(loaded.plusSeconds(29 * 60)))
        assertTrue(model.isOutdated(loaded.plusSeconds(31 * 60)))
    }

    /** A refresh cancelled by a restart (pull / new home location) is not a connection error. */
    @Test
    fun cancellationIsNotAnError() = runBlocking {
        val model = TipsModel { _, _ -> throw kotlinx.coroutines.CancellationException("restarted") }
        val thrown = runCatching { model.refreshOnce(52.0, 21.0) }.exceptionOrNull()
        assertTrue(thrown is kotlinx.coroutines.CancellationException)
        assertNull(model.error)
    }
}
