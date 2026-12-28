package pl.mzych.noxoairlog

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.ControlKey.FAN
import pl.mzych.noxoairlog.ControlKey.HUMIDIFIER
import pl.mzych.noxoairlog.ControlKey.NIGHT
import pl.mzych.noxoairlog.ControlKey.POWER
import pl.mzych.noxoairlog.data.Level.Fixed
import pl.mzych.noxoairlog.data.Setting

class ControlModelTest : CollectorTest() {
    private var info = """{"supported": true, "connected": true, "paired": true, "state": {"power": true, "fan": 3, "night": false}}"""

    init {
        pairedWith("abc")
        respond = { if (it.line.startsWith("GET /api/control")) 200 to info else status to answer }
    }

    private val sent get() = requests.filter { it.line.startsWith("POST") }.map { it.body }

    private fun <T> test(block: suspend CoroutineScope.(ControlModel) -> T): T = runBlocking {
        val model = ControlModel(newControl(), this, stepDelayMs = 50)
        model.refresh()
        block(model)
    }

    /** Waits for the commands on their way. */
    private suspend fun CoroutineScope.settle() = coroutineContext.job.children.toList().forEach { it.join() }

    // ── commands ──

    @Test fun confirmedStateReplacesTheOldOne() = test { model ->
        answer = """{"state": {"power": true, "fan": 3, "night": true}}"""
        var during: Pair<Setting?, Boolean?>? = null
        duringRequest = { during = model.pending[NIGHT] to model.state?.night }
        model.send(NIGHT, Setting.Night(true))
        settle()
        assertEquals(Setting.Night(true) to false, during)
        assertEquals(true, model.state?.night)
        assertTrue(model.pending.isEmpty() && model.failures.isEmpty())
    }

    @Test fun failureKeepsTheConfirmedValueAndSaysWhy() = test { model ->
        status = 504
        model.send(NIGHT, Setting.Night(true))
        settle()
        assertEquals(false, model.state?.night)
        assertTrue(model.pending.isEmpty())
        assertEquals(mapOf(NIGHT to "The purifier didn't confirm the change."), model.failures)
        status = 200
        answer = """{"state": {"night": true}}"""
        model.send(NIGHT, Setting.Night(true))
        assertTrue(model.failures.isEmpty())
        settle()
    }

    @Test fun lastTapWins() = test { model ->
        answer = """{"state": {"fan": 6}}"""
        for (v in 4..6) model.send(FAN, Setting.Fan(Fixed(v)), model.stepDelayMs)
        settle()
        assertEquals(listOf("""{"fan":6}"""), sent)
    }

    /** A fan command turns the purifier on, so one still waiting would undo "off". */
    @Test fun powerOffDropsWhatIsWaiting() = test { model ->
        answer = """{"state": {"power": false}}"""
        model.send(FAN, Setting.Fan(Fixed(4)), model.stepDelayMs)
        model.send(POWER, Setting.Power(false))
        settle()
        assertEquals(listOf("""{"power":false}"""), sent)
        assertTrue(model.pending.isEmpty())
    }

    @Test fun humidifierOffReplacesAWaitingTarget() = test { model ->
        answer = """{"state": {"humidifier": false}}"""
        model.send(HUMIDIFIER, Setting.Humidity(Fixed(55)), model.stepDelayMs)
        model.send(HUMIDIFIER, Setting.Humidifier(false))
        settle()
        assertEquals(listOf("""{"humidifier":false}"""), sent)
    }

    @Test fun confirmedChoiceIsRemembered() = test { model ->
        status = 504
        model.send(FAN, Setting.Fan(Fixed(6)))
        settle()
        assertEquals(4, model.control.lastFan)
        status = 200
        answer = """{"state": {"fan": 6}}"""
        model.send(FAN, Setting.Fan(Fixed(6)))
        settle()
        assertEquals(6, model.control.lastFan)
    }

    // ── when there are no controls ──

    @Test fun refusedKeyMeansNotPaired() = test { model ->
        status = 401
        model.send(NIGHT, Setting.Night(true))
        settle()
        assertFalse(model.info!!.paired)
        assertNull(model.state)
    }

    @Test fun awayMeansReadOnly() = test { model ->
        assertNotNull(model.state)
        val good = url
        url = "http://127.0.0.1:1"
        model.refresh()
        assertNull(model.info)
        url = good
        model.refresh()
        assertNotNull(model.state)
        info = info.replace("\"connected\": true", "\"connected\": false")
        model.refresh()
        assertNull(model.state)
    }

    // ── the pairing card ──

    @After fun forgetLater() = ControlModel.forgetLater()

    private val notPaired = """{"supported": true, "connected": true, "paired": false}"""

    @Test fun pairCardShowsOnlyWhenPairingCanWork() {
        assertFalse(test { it.showPairCard })
        info = notPaired
        assertTrue(test { it.showPairCard })
        for (key in listOf("supported", "connected")) {
            info = notPaired.replace("\"$key\": true", "\"$key\": false")
            assertFalse(key, test { it.showPairCard })
        }
        info = notPaired
        demo = true
        assertFalse(test { it.showPairCard })
        demo = false
        url = "http://127.0.0.1:1"
        assertFalse(test { it.showPairCard })
    }

    /** Rotating the phone makes a new model. */
    @Test fun laterLastsUntilTheAppIsStartedAgain() {
        info = notPaired
        val before = saved.toMap()
        assertFalse(test { it.pairLater(); it.showPairCard })
        assertFalse(test { it.showPairCard })
        assertEquals(before, saved)
    }

    @Test fun declinedIsSavedUntilPaired() {
        info = notPaired
        assertFalse(test { it.declinePairing(); it.showPairCard })
        assertFalse(test { it.showPairCard })
        assertTrue(newControl().pairingDeclined)
        test { model ->
            model.pairLater()
            answer = """{"key": "k"}"""
            model.control.finishPairing("p1")
            model.paired()
            info = notPaired   // removed by another phone
            model.refresh()
            assertTrue(model.showPairCard)
        }
    }

    @Test fun phoneRemovedByAnotherSeesTheCardAgain() = test { model ->
        status = 401
        model.send(NIGHT, Setting.Night(true))
        settle()
        assertTrue(model.showPairCard)
    }
}
