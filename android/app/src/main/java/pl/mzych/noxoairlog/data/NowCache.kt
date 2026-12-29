package pl.mzych.noxoairlog.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.OffsetDateTime

/**
 * The collector's last /api/now and /api/history answers (filesDir/last_now.json), so Now and State have something to show
 * right after the start, also without a connection. Never used in demo mode or for another collector.
 */
object NowCache {
    private const val FILE_NAME = "last_now.json"

    fun encode(url: String, now: JSONObject, history: JSONObject): String =
        JSONObject().put("url", url).put("now", now).put("history", history).toString()

    /** null = nothing usable for the collector at [url]. */
    fun decode(text: String, url: String, nowS: Long): Pair<NowData, History>? = runCatching {
        val saved = JSONObject(text)
        if (saved.getString("url") != url) return null
        val now = saved.getJSONObject("now")
        now.put("age_seconds", (nowS - OffsetDateTime.parse(now.getString("timestamp")).toEpochSecond()).coerceAtLeast(0))
        now.put("api_version", MIN_COLLECTOR_API)   // it may have been updated since: only its own answer can say "too old"
        parseNow(now) to parseHistory(saved.getJSONObject("history"))
    }.getOrNull()

    suspend fun save(context: Context, url: String, now: JSONObject, history: JSONObject) = withContext(Dispatchers.IO) {
        runCatching {   // a full disk must not look like a lost connection
            val f = File(context.filesDir, FILE_NAME)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(encode(url, now, history))
            tmp.renameTo(f)
        }
    }

    suspend fun load(context: Context, url: String): Pair<NowData, History>? = withContext(Dispatchers.IO) {
        runCatching { File(context.filesDir, FILE_NAME).readText() }.getOrNull()
            ?.let { decode(it, url, System.currentTimeMillis() / 1000) }
    }
}
