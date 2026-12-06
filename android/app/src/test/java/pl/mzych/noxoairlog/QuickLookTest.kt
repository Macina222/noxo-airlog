package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.DeviceState
import pl.mzych.noxoairlog.data.Maintenance
import pl.mzych.noxoairlog.data.MaintenanceInfo
import pl.mzych.noxoairlog.data.NowData
import pl.mzych.noxoairlog.data.WarningKind
import pl.mzych.noxoairlog.data.quickLook

class QuickLookTest {
    private fun info(soon: Boolean = false) = MaintenanceInfo("x", 0.5f, "r", null, "#000000", "soon-ish", "d", dueSoon = soon)

    private fun now(water: String = "NONE", filter: Double? = 50.0, clean: Double? = 100.0, autoOff: Double? = null, power: String = "ON") =
        NowData(
            "12:00", 5, "Good", "#00ff00", "pm25", "PM2.5", emptyList(), 21.0, 19.0..24.0, 45.0, 30.0..60.0, 50.0,
            power, "AUTO", filter, water == "NONE",
            DeviceState(
                autoMode = if (autoOff == null) "ON" else "OFF", autoOffHours = autoOff, nightMode = false, nightModeKnown = true,
                humidifierOn = true, mistActive = false, autoHumidity = true, waterAlertCode = water, deepCleanHoursLeft = clean,
                deepCleanCycleHours = 1350.0, deepCleanActive = false, deepCleanMinutesLeft = null, deepCleanStage = "NONE",
                mistDuty24hPct = null, airflow = null, oscillation = null,
            ),
            80, false,
        )

    @Test fun allGood() = assertEquals(emptyList<Any>(), quickLook(now(), Maintenance(info(), info(), info())))

    @Test fun noDataNoWarnings() = assertEquals(emptyList<Any>(), quickLook(null, null))

    @Test fun hardWarningsFirst() {
        val w = quickLook(now(water = "TNKE", autoOff = 20.0, clean = 0.0), Maintenance(info(soon = true), info(), info()))
        assertEquals(listOf(WarningKind.WATER, WarningKind.DEEP_CLEAN, WarningKind.FILTER, WarningKind.AUTO), w.map { it.kind })
        assertEquals(listOf(true, true, false, false), w.map { it.hard })
    }

    @Test fun emptyTankBeatsLowPrediction() {
        val w = quickLook(now(water = "TNKE"), Maintenance(info(), info(soon = true), info()))
        assertEquals(1, w.size)
        assertTrue(w[0].hard)
    }

    @Test fun autoOffOnlyWhenLongAndPowerOn() {
        assertEquals(0, quickLook(now(autoOff = 3.0), null).size)
        assertEquals(0, quickLook(now(autoOff = 30.0, power = "OFF"), null).size)
        assertEquals("Auto mode off for 30 h", quickLook(now(autoOff = 30.0), null).single().text)
    }

    @Test fun filterAtZeroIsHard() = assertTrue(quickLook(now(filter = 0.0), null).single().hard)
}
