package pl.mzych.noxoairlog.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The notes from /api/events (dashboard + phone), kept on the phone (filesDir/user_notes.json) so the spike causes still say
 * "You noted …" and the water forecast keeps your answers when the collector can't be reached after a restart.
 */
object NotesStore {
    private const val FILE_NAME = "user_notes.json"

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    private val mutex = Mutex()   // Now, Charts and the widgets may save at the same time

    /** Fetches the notes and saves them; when that fails, returns the saved copy. */
    suspend fun refresh(context: Context): List<UserNote> = fetch(context) ?: cached(context)

    /** Fetches the notes and saves them; null = the collector can't be reached. */
    suspend fun fetch(context: Context): List<UserNote>? {
        if (AppSettings.demoMode) return fetchUserNotes()   // demo notes are never saved
        val notes = try {
            fetchUserNotes()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        save(context, notes)
        return notes
    }

    /** Replaces the saved copy (after a note sent from the phone); demo notes are never saved. */
    suspend fun save(context: Context, notes: List<UserNote>) {
        if (AppSettings.demoMode) return
        mutex.withLock { withContext(Dispatchers.IO) {
            val arr = JSONArray()
            notes.forEach { arr.put(JSONObject().put("t", it.t).put("type", it.type)) }
            val f = file(context)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(f)
        } }
    }

    /** The saved copy; missing or unreadable → no notes. */
    suspend fun cached(context: Context): List<UserNote> = if (AppSettings.demoMode) fetchUserNotes() else withContext(Dispatchers.IO) {
        runCatching {
            val arr = JSONArray(file(context).readText())
            List(arr.length()) { arr.getJSONObject(it) }.map { UserNote(it.getLong("t"), it.optString("type")) }
        }.getOrDefault(emptyList())
    }
}
