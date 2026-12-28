package pl.mzych.noxoairlog

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.HistoryStore
import pl.mzych.noxoairlog.data.HistoryStore.toCsvLine
import pl.mzych.noxoairlog.data.Reading
import java.io.File

/** A row of the collector's /api/rows → [Reading] → the app's own file → [Reading]. */
class HistoryStoreTest : CollectorTest() {
    /** What the collector really sends, from collector/api.py. */
    private val columns = Regex("SYNC_COLUMNS = \\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
        .find(File("../../collector/api.py").readText())!!.groupValues[1].let { list -> Regex("\"(\\w+)\"").findAll(list).map { it.groupValues[1] }.toList() }

    // A different value everywhere, so two swapped columns show.
    private val sent = mapOf<String, Any>(
        "t" to 1_798_000_000L, "pm25" to 11.0, "pm10" to 12.0, "voc" to 1.3, "nox" to 1.4, "hcho" to 0.015,
        "temp_c" to 21.6, "humidity_pct" to 47.0, "fpwr" to "ON", "fnsp" to "0004", "msta" to "OFF", "wacd" to "TNKE",
        "hflr" to 78.0, "cltr" to 901.0, "wath" to 1350.0, "cdrr" to 60.0, "clsc" to "CLNO",
    )
    private val expected = Reading(
        t = 1_798_000_000L, pm25 = 11.0, pm10 = 12.0, voc = 1.3, nox = 1.4, hcho = 0.015, tempC = 21.6, humidityPct = 47.0,
        misting = false, powerOn = true, wacd = "TNKE", hflr = 78.0, cltr = 901.0, wath = 1350.0, cdrr = 60.0, clsc = "CLNO",
    )

    private fun row(values: Map<String, Any>) = HistoryStore.rowToReading(columns, JSONArray(columns.map { values[it] ?: JSONObject.NULL }))

    private fun stored(r: Reading) = HistoryStore.parseCsvLine(r.toCsvLine().removeSuffix("\n"))

    @Test fun everyColumnSurvives() {
        assertEquals(sent.keys, columns.toSet())
        assertEquals(expected, row(sent))
        assertEquals(expected, stored(expected))
        val misting = expected.copy(misting = true, powerOn = false)   // the two flags are neighbours in the file
        assertEquals(misting, row(sent + mapOf("msta" to "HUMD", "fpwr" to "OFF")))
        assertEquals(misting, stored(misting))
    }

    /** The only copy of the history may be the one on the phone. */
    @Test fun oldCopyStaysUntilTheNewOneIsComplete() = runBlocking {
        val file = File.createTempFile("readings", ".csv").apply { deleteOnExit(); writeText("old") }
        fun page(t: Long, more: Boolean) = """{"columns": ["t", "pm25"], "rows": [[$t, 7.0]], "more": $more, "next_since": $t}"""
        suspend fun download() = HistoryStore.replaceCopy(url, file) {}
        suspend fun fails() {
            assertTrue(runCatching { download() }.isFailure)
            assertEquals("old", file.readText())
        }
        respond = { if ("since=0&" in it.line) 200 to page(5, more = true) else 500 to "" }   // breaks off after the first page
        fails()
        respond = { 200 to """{"columns": ["t"], "rows": [], "more": false}""" }
        fails()
        respond = { 200 to if ("since=0&" in it.line) page(5, more = true) else page(6, more = false) }
        assertEquals(listOf(5L, 6L), download().snapshot().map { it.t })
        assertEquals(listOf(5L, 6L), file.readLines().map { HistoryStore.parseCsvLine(it)!!.t })
    }

    @Test fun missingValuesStayMissing() {
        val empty = Reading(5, null, null, null, null, null, null, null, misting = false)
        assertEquals(empty, row(mapOf("t" to 5L)))
        assertEquals(empty, stored(empty))
        assertEquals(empty, HistoryStore.rowToReading(listOf("t"), JSONArray(listOf(5L))))   // an older collector
    }
}
