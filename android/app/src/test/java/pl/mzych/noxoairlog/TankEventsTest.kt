package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.HowKind
import pl.mzych.noxoairlog.data.Reading
import pl.mzych.noxoairlog.data.TankEvent
import pl.mzych.noxoairlog.data.TankNotes
import pl.mzych.noxoairlog.data.UserNote
import pl.mzych.noxoairlog.data.buildMonthlyReport
import pl.mzych.noxoairlog.data.pendingTankQuestion
import pl.mzych.noxoairlog.data.predictMaintenance
import pl.mzych.noxoairlog.data.tankEvents
import pl.mzych.noxoairlog.data.tankNotes
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.ZonedDateTime

class TankEventsTest {
    private fun at(day: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, ZoneOffset.UTC).toEpochSecond()

    /** (code, from, to inclusive) spans → one reading per minute; [mist] = misting the whole time. */
    private fun rows(vararg spans: Triple<String, Long, Long>, mist: Boolean = false) = spans.flatMap { (code, from, to) ->
        (from..to step 60).map { t -> Reading(t, null, null, null, null, null, null, null, mist, wacd = code) }
    }

    private val flicker = rows(
        Triple("TNKE", at(6, 14, 0), at(6, 14, 0)), Triple("NONE", at(6, 14, 1), at(6, 14, 1)),
        Triple("TNKE", at(6, 14, 2), at(6, 14, 15)), Triple("NONE", at(6, 14, 16), at(6, 14, 16)),
        Triple("TNKP", at(6, 14, 17), at(6, 14, 18)), Triple("NONE", at(6, 14, 19), at(6, 15, 0)),
    )

    private fun tankOut(tail: String = "NONE") = rows(
        Triple("NONE", at(1, 9, 0), at(1, 9, 59)), Triple("TNKP", at(1, 10, 0), at(1, 10, 2)),
        Triple(tail, at(1, 10, 3), at(1, 10, 59)),
    )

    @Test fun flickerIsOneEvent() =
        assertEquals(listOf(TankEvent(at(6, 14, 0), at(6, 14, 19), at(6, 14, 0))), tankEvents(flicker))

    @Test fun monthlyReportCountsTankEventsNotFlickers() {
        fun refills(notes: TankNotes) =
            buildMonthlyReport(flicker, YearMonth.of(2026, 12), AppSettings.DEFAULT_THRESHOLDS, notes).usage.refills
        assertEquals(1, refills(TankNotes()))
        assertEquals(0, refills(TankNotes(checks = listOf(at(6, 14, 19)))))   // "No, just checking"
    }

    @Test fun userNotesBecomeTankNotes() {
        val notes = listOf(UserNote(1, "refill"), UserNote(2, "tank_empty"), UserNote(3, "cooking"), UserNote(4, "tank_checked"))
        assertEquals(TankNotes(listOf(1), listOf(2), listOf(4)), notes.tankNotes())
    }

    @Test fun noWacdNoEvents() {
        val r = rows(Triple("", at(1, 10, 0), at(1, 11, 0)))
        assertEquals(emptyList<TankEvent>(), tankEvents(r))
        assertNull(pendingTankQuestion(r, TankNotes(), at(1, 11, 0)))
    }

    @Test fun questionForTankOutOnly() {
        assertEquals(TankEvent(at(1, 10, 0), at(1, 10, 3), null), pendingTankQuestion(tankOut(), TankNotes(), at(1, 11, 0)))
        val empty = rows(Triple("TNKE", at(1, 10, 0), at(1, 10, 2)), Triple("NONE", at(1, 10, 3), at(1, 10, 59)))
        assertNull(pendingTankQuestion(empty, TankNotes(), at(1, 11, 0)))
        assertNull(pendingTankQuestion(tankOut(), TankNotes(), at(2, 10, 4)))       // 24 h passed
        assertNull(pendingTankQuestion(tankOut("TNKP"), TankNotes(), at(1, 11, 0)))  // still out
        assertNull(pendingTankQuestion(tankOut(), TankNotes(refills = listOf(at(1, 10, 3))), at(1, 11, 0)))
    }

    @Test fun answerNearNewEndStillCounts() {
        val r = rows(
            Triple("TNKP", at(1, 10, 0), at(1, 10, 2)), Triple("NONE", at(1, 10, 3), at(1, 10, 19)),
            Triple("TNKP", at(1, 10, 20), at(1, 10, 21)), Triple("NONE", at(1, 10, 22), at(1, 11, 0)),
        )
        assertNull(pendingTankQuestion(r, TankNotes(checks = listOf(at(1, 10, 3))), at(1, 11, 0)))
    }

    @Test fun checkedRefillIsNotARefill() {
        val day = rows(
            Triple("NONE", at(1, 0, 0), at(1, 11, 59)), Triple("TNKP", at(1, 12, 0), at(1, 12, 2)),
            Triple("NONE", at(1, 12, 3), at(1, 23, 59)), mist = true,
        )
        val asked = predictMaintenance(day)!!.water
        val checked = predictMaintenance(day, TankNotes(checks = listOf(at(1, 12, 3))))!!.water
        assertTrue(asked.detail, asked.detail.contains("11.9h mist used"))   // 12:03–23:59: counted from the tank going back in
        assertTrue(checked.detail, checked.detail.contains("24.0h mist used"))   // whole day: no refill
    }

    @Test fun flickerGivesACalibratedCycle() {
        val r = rows(
            Triple("NONE", at(6, 6, 0), at(6, 7, 59)), Triple("TNKP", at(6, 8, 0), at(6, 8, 1)),
            Triple("NONE", at(6, 8, 2), at(6, 13, 59)), mist = true,
        ) + flicker
        val method = predictMaintenance(r)!!.water.how.first { it.kind == HowKind.METHOD }.text
        assertTrue(method, method.contains("average of 1 full refill → empty cycle"))
    }
}

class TankAnswerTest {
    /** A one-route local server answering POST /api/events with [code]. */
    private fun withServer(code: Int, block: (String) -> Unit) {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> ex.requestBody.readBytes(); ex.sendResponseHeaders(code, -1); ex.close() }
        server.start()
        try { block("http://127.0.0.1:${server.address.port}") } finally { server.stop(0) }
    }

    @Test fun oldCollectorIsToldApart() = withServer(501) { url ->
        val e = runCatching { kotlinx.coroutines.runBlocking { pl.mzych.noxoairlog.data.postTankAnswer(1L, true, url) } }.exceptionOrNull()
        assertTrue(e.toString(), e is pl.mzych.noxoairlog.data.CollectorTooOld)
    }

    @Test fun answerStored() = withServer(200) { url ->
        kotlinx.coroutines.runBlocking { pl.mzych.noxoairlog.data.postTankAnswer(1L, false, url) }
    }

    @Test fun unknownNotesKeepTheQuestion() {
        val prev = TankEvent(1L, 2L, null)
        assertEquals(prev, pl.mzych.noxoairlog.data.nextTankQuestion(prev, emptyList(), null, 3L))
    }
}
