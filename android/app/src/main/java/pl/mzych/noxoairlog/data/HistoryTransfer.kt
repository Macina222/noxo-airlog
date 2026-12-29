package pl.mzych.noxoairlog.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

/*
 * Moving the history to another collector: export from the old one, import into the new one. The file is made and merged by
 * collector/transfer.py; the names and numbers below are the same there.
 * Design: docs/superpowers/specs/2026-12-29-history-export-import-design.md
 */

private const val EXPORT_FORMAT = "noxo-airlog-export"
private const val EXPORT_VERSION = 1
private const val MAX_EXPORT_BYTES = 100L * 1024 * 1024
private const val MAX_ABOUT_BYTES = 64 * 1024L

/** What an export says about itself. [first] and [last] are epoch seconds. */
data class ExportInfo(val readings: Int, val first: Long, val last: Long, val notes: Int)

/** Readings and notes that the collector did not have yet. */
data class ImportResult(val added: Int, val notes: Int)

/** [message] is for the user. */
class TransferException(message: String) : Exception(message)

/** Reads the export's description and checks that the readings are whole. TransferException for any other file. */
fun readExport(file: File): ExportInfo {
    val notOurs = TransferException("This is not a Noxo AirLog export.")
    try {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("airlog.json")?.takeIf { it.size in 1..MAX_ABOUT_BYTES } ?: throw notOurs
            val about = JSONObject(zip.getInputStream(entry).bufferedReader().use { it.readText() })
            if (about.optString("format") != EXPORT_FORMAT) throw notOurs
            if (about.optInt("version", Int.MAX_VALUE) > EXPORT_VERSION) {
                throw TransferException("This export was made by a newer version. Update the app and the collector first.")
            }
            val readings = zip.getEntry("env.csv")?.let(zip::getInputStream)
            if (readings == null || sha256(readings) != about.getString("sha256")) throw TransferException("This export is damaged.")
            return ExportInfo(about.getInt("readings"), about.getLong("first"), about.getLong("last"), about.getInt("notes"))
        }
    } catch (_: JSONException) {
        throw notOurs
    } catch (_: IOException) {   // not a ZIP, or one that was cut off
        throw notOurs
    } catch (_: IllegalArgumentException) {   // a ZIP with file names in another encoding
        throw notOurs
    }
}

private fun sha256(input: InputStream): String = input.use {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = it.read(buffer)
        if (n < 0) break
        digest.update(buffer, 0, n)
    }
    digest.digest().joinToString("") { b -> "%02x".format(b) }
}

/** Copies a file the user picked. Stops when it is too large to be an export. */
fun copyPicked(from: InputStream, to: File) = to.outputStream().use { out ->
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = from.read(buffer)
        if (n < 0) break
        total += n
        if (total > MAX_EXPORT_BYTES) throw TransferException("This is not a Noxo AirLog export.")
        out.write(buffer, 0, n)
    }
}

/** Downloads the collector's whole history to [to] and checks it. TransferException when it can't be done. */
suspend fun downloadExport(to: File, baseUrl: String = AppSettings.collectorUrl): ExportInfo = withContext(Dispatchers.IO) {
    try {
        val connection = URL("$baseUrl/api/export").openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 5 * 60_000   // the collector packs everything before it answers
        try {
            when (val status = connection.responseCode) {
                200 -> connection.inputStream.use { from -> to.outputStream().use { from.copyTo(it) } }
                404 -> throw TransferException("Update the collector first: this one can't export yet.")
                else -> throw TransferException(errorOf(connection) ?: "The collector answered $status.")
            }
        } finally {
            connection.disconnect()
        }
    } catch (_: IOException) {
        throw TransferException("Can't reach the collector. Check that Tailscale is on.")
    }
    readExport(to)
}

private fun errorOf(connection: HttpURLConnection): String? = try {
    connection.errorStream?.bufferedReader()?.use { JSONObject(it.readText()).optString("error") }?.let(::sentence)
} catch (_: JSONException) {
    null
}

private fun sentence(text: String) = text.replaceFirstChar { it.uppercase() }.removeSuffix(".").ifEmpty { "Something went wrong on the collector" } + "."

/** Why an import failed. */
fun importMessage(e: ControlException): String = when (e.problem) {
    ControlProblem.NOT_PAIRED -> "Pair this phone with this collector first (Control, above)."
    ControlProblem.COLLECTOR_TOO_OLD -> "Update the collector first: this one can't import yet."
    ControlProblem.NO_TAILSCALE -> "Import works only over Tailscale. Turn it on, and use the collector's Tailscale address."
    ControlProblem.COLLECTOR_AWAY -> "Lost the connection to the collector. You can import the same file again: nothing is added twice."
    else -> sentence(e.message.orEmpty())
}
