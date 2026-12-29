package pl.mzych.noxoairlog

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pl.mzych.noxoairlog.data.ControlException
import pl.mzych.noxoairlog.data.ControlProblem
import pl.mzych.noxoairlog.data.ExportInfo
import pl.mzych.noxoairlog.data.HistoryStore
import pl.mzych.noxoairlog.data.ImportResult
import pl.mzych.noxoairlog.data.Reading
import pl.mzych.noxoairlog.data.TransferException
import pl.mzych.noxoairlog.data.downloadExport
import pl.mzych.noxoairlog.data.readExport
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** data/HistoryTransfer.kt: which files the app takes, and the import. The collector's side is in collector/test_transfer.py. */
class HistoryTransferTest : CollectorTest() {
    private val csv = "timestamp_utc,temp_c\r\n2026-12-01T10:00:00Z,21.05\r\n"
    private val sha = MessageDigest.getInstance("SHA-256").digest(csv.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun about() = JSONObject().put("format", "noxo-airlog-export").put("version", 1).put("readings", 1)
        .put("first", 1_796_119_200L).put("last", 1_796_119_200L).put("notes", 2).put("sha256", sha)

    private fun temp(bytes: ByteArray) = File.createTempFile("export", ".zip").apply { deleteOnExit(); writeBytes(bytes) }

    private fun zip(vararg files: Pair<String, String>): File = temp(ByteArray(0)).also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            files.forEach { (name, text) -> zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()) }
        }
    }

    private fun refused(file: File): String {
        try {
            readExport(file)
        } catch (e: TransferException) {
            return e.message!!
        }
        fail("taken")
        error("unreachable")
    }

    @Test fun anExportIsRead() =
        assertEquals(ExportInfo(1, 1_796_119_200L, 1_796_119_200L, 2), readExport(zip("env.csv" to csv, "airlog.json" to about().toString())))

    @Test fun otherFilesAreRefused() {
        val notOurs = "This is not a Noxo AirLog export."
        val whole = zip("env.csv" to csv, "airlog.json" to about().toString()).readBytes()
        for (file in listOf(temp(csv.toByteArray()), temp(ByteArray(0)), temp(whole.copyOf(whole.size - 30)), zip("env.csv" to csv),
            zip("env.csv" to csv, "airlog.json" to "{"), zip("env.csv" to csv, "airlog.json" to """{"format": "x"}"""))) {
            assertEquals(notOurs, refused(file))
        }
    }

    @Test fun damagedAndNewerExportsAreRefused() {
        assertEquals("This export is damaged.", refused(zip("env.csv" to csv.replace("21", "22"), "airlog.json" to about().toString())))
        assertEquals("This export is damaged.", refused(zip("airlog.json" to about().toString())))
        assertTrue("newer version" in refused(zip("env.csv" to csv, "airlog.json" to about().put("version", 2).toString())))
    }

    @Test fun exportFromAnOldOrEmptyCollector() = runBlocking {
        val to = temp(ByteArray(0))
        suspend fun message() = (runCatching { downloadExport(to, url) }.exceptionOrNull() as TransferException).message
        respond = { 404 to "" }
        assertTrue("Update the collector" in message()!!)
        respond = { 500 to """{"error": "there are no readings to export yet"}""" }
        assertEquals("There are no readings to export yet.", message())
    }

    @Test fun importAsksFirstAndSendsTheFileWithTheKey() {
        pairedWith("abc")
        respond = { if (it.line.startsWith("GET")) 200 to "{}" else 200 to """{"added": 5, "readings": 9, "notes": 1}""" }
        val file = temp("zip".toByteArray())
        assertEquals(ImportResult(5, 1), runBlocking { newControl().importHistory(file) })
        assertEquals(listOf("GET /api/import HTTP/1.1", "POST /api/import HTTP/1.1"), requests.map { it.line })
        assertEquals(listOf("Bearer abc", "application/zip", "zip"), requests.last().let { listOf(it.headers["authorization"], it.headers["content-type"], it.body) })
    }

    @Test fun nothingIsSentWhenTheCollectorCantImport() {
        for ((status, problem) in listOf(401 to ControlProblem.NOT_PAIRED, 404 to ControlProblem.COLLECTOR_TOO_OLD)) {
            requests.clear()
            respond = { status to "" }
            val e = runCatching { runBlocking { newControl().importHistory(temp("zip".toByteArray())) } }.exceptionOrNull()
            assertEquals(problem, (e as ControlException).problem)
            assertEquals(1, requests.size)
        }
    }

    /** After an import, readings that only the phone has must not get lost: their collector may be gone. */
    @Test fun readingsOnlyOnThePhoneStay() = runBlocking {
        fun reading(t: Long, pm: Double) = Reading(t, pm, null, null, null, null, null, null, misting = false)
        val file = temp(ByteArray(0))
        respond = { 200 to """{"columns": ["t", "pm25"], "rows": [[2, 7.0], [4, 7.0], [6, 7.0]], "more": false, "next_since": 6}""" }
        val phone = listOf(reading(1, 1.0), reading(4, 1.0), reading(5, 1.0), reading(8, 1.0), reading(9, 1.0))
        val expected = listOf(1L to 1.0, 2L to 7.0, 4L to 7.0, 5L to 1.0, 6L to 7.0, 8L to 1.0, 9L to 1.0)
        assertEquals(expected, HistoryStore.replaceCopy(url, file, phone) {}.snapshot().map { it.t to it.pm25 })
        assertEquals(expected, file.readLines().map { HistoryStore.parseCsvLine(it)!! }.map { it.t to it.pm25 })
    }
}
