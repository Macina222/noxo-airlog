package pl.mzych.noxoairlog.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** One stored reading. Values use the same "app" scaling as the dashboard. */
data class Reading(
    val t: Long,               // epoch seconds (UTC)
    val pm25: Double?,
    val pm10: Double?,
    val voc: Double?,
    val nox: Double?,
    val hcho: Double?,
    val tempC: Double?,
    val humidityPct: Double?,
    val misting: Boolean,      // humidifier actively misting (msta == HUMD)
    // Device state used by the maintenance predictions (Predictions.kt):
    val powerOn: Boolean = false,  // fpwr == ON
    val wacd: String = "",         // water alert: "NONE", "TNKE" (empty), "TNKP" (removed), "" = not logged
    val hflr: Double? = null,      // filter life %
    val cltr: Double? = null,      // misting hours left until deep clean
    val wath: Double? = null,      // deep-clean cycle length, h
    val cdrr: Double? = null,      // deep-clean countdown, min
    val clsc: String = "",         // deep-clean stage
) {
    /** Value by metric key, so charts can be generic. */
    fun value(key: String): Double? = when (key) {
        "pm25" -> pm25
        "pm10" -> pm10
        "voc" -> voc
        "nox" -> nox
        "hcho" -> hcho
        "temp_c" -> tempC
        "humidity_pct" -> humidityPct
        else -> null
    }
}

data class SyncResult(val added: Int, val total: Int)

/**
 * Local copy of the collector's history ("approach C").
 *
 * Readings live in a small CSV file inside the app's private storage. [sync] asks the collector's
 * /api/rows for everything newer than the last stored reading and appends it, so after the first
 * download only a few new rows travel each time.
 */
object HistoryStore {
    // v2 added the device-state columns. An old v1 file is deleted and history re-downloaded once.
    private const val FILE_NAME = "readings_v2.csv"
    private const val OLD_FILE_NAME = "readings.csv"
    private const val PAGE = 5000

    private val mutex = Mutex()
    private var cache: ReadingTable? = null

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    /** All stored readings, oldest first (loaded from disk once, then kept in memory as a compact [ReadingTable]). */
    suspend fun readings(context: Context): List<Reading> =
        if (AppSettings.demoMode) withContext(Dispatchers.IO) { Demo.readings() }
        else mutex.withLock { loadLocked(context).snapshot() }

    /** Download everything newer than what we have. [onProgress] gets the running count of new rows. */
    suspend fun sync(context: Context, onProgress: (Int) -> Unit = {}): SyncResult = if (AppSettings.demoMode) {
        SyncResult(added = 0, total = readings(context).size)   // the demo never downloads
    } else mutex.withLock {
        val table = loadLocked(context)
        val added = download(AppSettings.collectorUrl, file(context), table) { withContext(Dispatchers.Main) { onProgress(it) } }
        SyncResult(added = added, total = table.snapshot().size)
    }

    /** Settings → "Re-download history": the old copy stays until the whole new one is here. Throws when it can't be downloaded. */
    suspend fun redownload(context: Context, onProgress: (Int) -> Unit) {
        if (AppSettings.demoMode) return   // never touch the real copy from the demo
        mutex.withLock {
            cache = replaceCopy(AppSettings.collectorUrl, file(context)) { withContext(Dispatchers.Main) { onProgress(it) } }
        }
    }

    /**
     * After an import: the collector has readings older than the last one here, so everything is downloaded again. Unlike in
     * [redownload], readings that only this phone has stay: the collector they came from may be gone.
     */
    suspend fun addOlder(context: Context) {
        if (AppSettings.demoMode) return
        mutex.withLock {
            cache = replaceCopy(AppSettings.collectorUrl, file(context), loadLocked(context).snapshot().lastPerTimestamp()) {}
        }
    }

    /** [keep]: readings to put between the downloaded ones, in time order; for the same time the downloaded one counts. */
    internal suspend fun replaceCopy(
        url: String, file: File, keep: List<Reading> = emptyList(), onProgress: suspend (Int) -> Unit,
    ): ReadingTable {
        val table = ReadingTable()
        val fresh = File("${file.path}.new")
        withContext(Dispatchers.IO) { fresh.delete() }   // left by a download that was cut off
        val added = download(url, fresh, table, onProgress)
        // Also when the collector has no readings: then there is no new file.
        if (added == 0) throw IOException("No new copy of the history")
        return withContext(Dispatchers.IO) {
            val all = if (keep.isEmpty()) table else ReadingTable().also { all ->
                fresh.bufferedWriter().use { out ->
                    merged(table.snapshot(), keep) { all.add(it); out.write(it.toCsvLine()) }
                }
            }
            if (!fresh.renameTo(file)) throw IOException("No new copy of the history")
            all
        }
    }

    /** Row by row, because a year of [Reading] objects does not fit in memory. */
    private inline fun merged(first: List<Reading>, second: List<Reading>, add: (Reading) -> Unit) {
        var j = 0
        for (i in first.indices) {
            val t = first.timeAt(i)
            while (j < second.size && second.timeAt(j) < t) add(second[j++])
            if (j < second.size && second.timeAt(j) == t) j++
            add(first[i])
        }
        while (j < second.size) add(second[j++])
    }

    /** Adds everything newer than what [table] has to it and to [out]; returns the number of new rows. */
    private suspend fun download(url: String, out: File, table: ReadingTable, onProgress: suspend (Int) -> Unit): Int {
        var since = table.snapshot().lastOrNull()?.t ?: 0L
        var added = 0
        withContext(Dispatchers.IO) {
            while (true) {
                val page = JSONObject(httpGet("$url/api/rows?since=$since&limit=$PAGE", timeoutMs = 20_000, connectMs = 5_000))
                val columns = page.getJSONArray("columns").toStringList()
                val rows = page.getJSONArray("rows")
                if (rows.length() == 0) break
                val fresh = ArrayList<Reading>(rows.length())
                for (i in 0 until rows.length()) fresh += rowToReading(columns, rows.getJSONArray(i))
                out.appendText(fresh.joinToString(separator = "") { it.toCsvLine() })
                fresh.forEach(table::add)
                added += fresh.size
                since = page.optLong("next_since", fresh.last().t)
                onProgress(added)
                if (!page.optBoolean("more")) break
            }
        }
        return added
    }

    private suspend fun loadLocked(context: Context): ReadingTable {
        cache?.let { return it }
        val loaded = withContext(Dispatchers.IO) {
            File(context.filesDir, OLD_FILE_NAME).delete()
            val f = file(context)
            ReadingTable().also { table ->
                if (f.exists()) f.useLines { lines -> lines.forEach { line -> parseCsvLine(line)?.let(table::add) } }
            }
        }
        cache = loaded
        return loaded
    }

    // --- tiny CSV format: t,pm25,pm10,voc,nox,hcho,temp,humidity,misting,
    //     power,wacd,hflr,cltr,wath,cdrr,clsc ------------------------------------------------------

    internal fun Reading.toCsvLine(): String =
        listOf(t, pm25, pm10, voc, nox, hcho, tempC, humidityPct, if (misting) 1 else 0,
            if (powerOn) 1 else 0, wacd, hflr, cltr, wath, cdrr, clsc)
            .joinToString(",") { it?.toString() ?: "" } + "\n"

    internal fun parseCsvLine(line: String): Reading? {
        val p = line.split(',')
        if (p.size < 16) return null
        fun d(i: Int) = p[i].toDoubleOrNull()
        return Reading(
            t = p[0].toLongOrNull() ?: return null,
            pm25 = d(1), pm10 = d(2), voc = d(3), nox = d(4), hcho = d(5),
            tempC = d(6), humidityPct = d(7), misting = p[8] == "1",
            powerOn = p[9] == "1", wacd = p[10], hflr = d(11), cltr = d(12), wath = d(13), cdrr = d(14),
            clsc = p[15],
        )
    }

    internal fun rowToReading(columns: List<String>, row: JSONArray): Reading {
        fun d(name: String): Double? {
            val i = columns.indexOf(name)
            return if (i < 0 || row.isNull(i)) null else row.getDouble(i)
        }
        fun s(name: String): String {
            val i = columns.indexOf(name)
            return if (i < 0 || row.isNull(i)) "" else row.getString(i).trim().replace(",", ";")
        }
        return Reading(
            t = row.getLong(columns.indexOf("t")),
            pm25 = d("pm25"), pm10 = d("pm10"), voc = d("voc"), nox = d("nox"), hcho = d("hcho"),
            tempC = d("temp_c"), humidityPct = d("humidity_pct"),
            misting = s("msta").equals("HUMD", true),
            powerOn = s("fpwr").equals("ON", true),
            wacd = s("wacd").uppercase(),
            hflr = d("hflr"), cltr = d("cltr"), wath = d("wath"), cdrr = d("cdrr"),
            clsc = s("clsc"),
        )
    }

    private fun JSONArray.toStringList() = List(length()) { getString(it) }
}
