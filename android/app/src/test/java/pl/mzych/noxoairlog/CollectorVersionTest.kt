package pl.mzych.noxoairlog

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.Demo
import pl.mzych.noxoairlog.data.MIN_COLLECTOR_API
import pl.mzych.noxoairlog.data.parseNow
import java.io.File
import java.time.ZoneId

/** The "Update the collector" pop-up: api_version in /api/now against MIN_COLLECTOR_API. */
class CollectorVersionTest {
    private fun now() = JSONObject(File("src/main/assets/demo/now.json").readText())
        .put("timestamp_display", "1 Dec 2026, 10:00")

    @Test fun missingOrLowerVersionIsTooOld() {
        assertTrue(parseNow(now().apply { remove("api_version") }).collectorTooOld)
        assertTrue(parseNow(now().put("api_version", MIN_COLLECTOR_API - 1)).collectorTooOld)
    }

    @Test fun sameOrNewerVersionIsFine() {
        assertFalse(parseNow(now().put("api_version", MIN_COLLECTOR_API)).collectorTooOld)
        assertFalse(parseNow(now().put("api_version", MIN_COLLECTOR_API + 1)).collectorTooOld)
    }

    @Test fun demoIsNeverTooOld() =
        assertFalse(parseNow(Demo.shiftNow(now(), 1_800_000_000L, ZoneId.of("Europe/Warsaw"))).collectorTooOld)

    /** The collector files in this repo must satisfy the app built from it. */
    @Test fun repoCollectorMatchesTheApp() {
        val api = listOf("../../collector/api.py", "../collector/api.py").map(::File).first { it.exists() }
        val version = Regex("""(?m)^API_VERSION = (\d+)$""").find(api.readText())!!.groupValues[1].toInt()
        assertTrue("the app needs $MIN_COLLECTOR_API, api.py has $version", MIN_COLLECTOR_API <= version)
    }
}
