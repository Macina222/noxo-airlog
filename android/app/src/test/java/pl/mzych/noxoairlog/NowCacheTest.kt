package pl.mzych.noxoairlog

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.NowCache
import pl.mzych.noxoairlog.data.isStale
import java.io.File
import java.time.OffsetDateTime

class NowCacheTest {
    private val url = "http://100.64.0.1:8000"
    private val time = "2026-12-29T16:39:00+01:00"
    private val readAt = OffsetDateTime.parse(time).toEpochSecond()
    private fun demo(name: String) = JSONObject(File("src/main/assets/demo/$name.json").readText())
    private val saved = NowCache.encode(url,
        demo("now").put("timestamp", time).put("age_seconds", 5).put("api_version", 0), demo("history"))

    @Test fun theAgeIsCountedFromTheReading() {
        val (now, history) = NowCache.decode(saved, url, readAt + 3_600)!!
        assertEquals(3_600, now.ageSeconds)
        assertTrue(now.isStale)
        assertEquals(5, now.pollutants.size)
        assertTrue(history.getValue("pm25").isNotEmpty())
        assertEquals(0, NowCache.decode(saved, url, readAt - 60)!!.first.ageSeconds)   // clocks a little apart
    }

    /** The collector may have been updated since. */
    @Test fun aSavedAnswerNeverAsksToUpdateTheCollector() =
        assertFalse(NowCache.decode(saved, url, readAt)!!.first.collectorTooOld)

    @Test fun anotherCollectorOrABrokenFileGivesNothing() {
        assertNull(NowCache.decode(saved, "http://100.64.0.2:8000", readAt))
        assertNull(NowCache.decode(saved.dropLast(20), url, readAt))
        assertNull(NowCache.decode("", url, readAt))
    }
}
