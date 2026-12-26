package pl.mzych.noxoairlog.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Newest GitHub Release. Release tags must be "v" + versionName (e.g. v1.1) and published as a full release: `releases/latest` skips drafts and pre-releases. */
data class LatestRelease(val version: String, val url: String)

private const val RELEASES_API = "https://api.github.com/repos/Macina222/noxo-airlog/releases"

suspend fun fetchLatestRelease(): LatestRelease = withContext(Dispatchers.IO) {
    val j = JSONObject(httpGet("$RELEASES_API/latest"))
    LatestRelease(j.getString("tag_name").removePrefix("v"), j.getString("html_url"))
}

/** The description of one GitHub Release: the text of "What's changed". */
data class ReleaseNotes(val version: String, val body: String)

suspend fun fetchReleases(): List<ReleaseNotes> = withContext(Dispatchers.IO) { parseReleases(httpGet(RELEASES_API)) }

/** Published releases that have a description. */
internal fun parseReleases(json: String): List<ReleaseNotes> {
    val all = JSONArray(json)
    return List(all.length()) { all.getJSONObject(it) }
        .filter { !it.optBoolean("draft") && !it.optBoolean("prerelease") && !it.isNull("body") }
        .map { ReleaseNotes(it.getString("tag_name").removePrefix("v"), it.getString("body")) }
        .filter { it.body.isNotBlank() }
}

/** Is this the first start after an update? [seen] = the last version whose notes were closed; null before 1.3 and on a new install. */
fun whatsChangedDue(seen: String?, installed: String, freshInstall: Boolean): Boolean =
    if (seen == null) !freshInstall else isNewerVersion(installed, seen)

/** Notes of every version up to [installed], newest first. Empty until [installed] itself is published. */
fun notesToShow(all: List<ReleaseNotes>, installed: String): List<ReleaseNotes> {
    val upToNow = all.filter { !isNewerVersion(it.version, installed) }
        .sortedWith { a, b -> if (isNewerVersion(a.version, b.version)) -1 else if (isNewerVersion(b.version, a.version)) 1 else 0 }
    return if (upToNow.isEmpty() || isNewerVersion(installed, upToNow.first().version)) emptyList() else upToNow
}

/** True when [latest] ("1.10") is a higher dotted version than [current] ("1.9"); missing parts count as 0. */
fun isNewerVersion(latest: String, current: String): Boolean {
    val a = latest.split('.').map { it.toIntOrNull() ?: 0 }
    val b = current.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(a.size, b.size)) {
        val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}
