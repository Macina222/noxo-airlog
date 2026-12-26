package pl.mzych.noxoairlog

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import pl.mzych.noxoairlog.data.CheckStatus
import pl.mzych.noxoairlog.data.checkCollectorPower

class DiagnoseTest {
    private fun power(error: String) = checkCollectorPower(JSONObject().put("collector", JSONObject().put("error", error))).status

    @Test fun collectorWithoutBatteryIsNotAProblem() {
        assertEquals(CheckStatus.SKIP, power("no battery on this collector"))   // text from read_battery() in api.py
        assertEquals(CheckStatus.WARN, power("termux-battery-status not found"))
    }
}
