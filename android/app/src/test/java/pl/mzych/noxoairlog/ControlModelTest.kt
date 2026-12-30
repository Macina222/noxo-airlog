package pl.mzych.noxoairlog

import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
import pl.mzych.noxoairlog.data.ControlProblem
import pl.mzych.noxoairlog.data.Level.Fixed
import pl.mzych.noxoairlog.data.PushRule
import pl.mzych.noxoairlog.data.QuickTile
import pl.mzych.noxoairlog.data.Schedule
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

    @Test fun failureGoesAwayAtTheSecondRefresh() = test { model ->
        suspend fun fail() { model.send(NIGHT, Setting.Night(true)); settle() }
        status = 504
        fail()
        model.refresh()
        assertEquals(setOf(NIGHT), model.failures.keys)   // it may have come just before this refresh
        fail()
        model.refresh()
        assertEquals(setOf(NIGHT), model.failures.keys)   // a new one, not the one from before
        model.refresh()
        assertTrue(model.failures.isEmpty())
    }

    @Test fun saysWhyAPairedPhoneHasNoControls() = test { model ->
        assertNull(model.away)
        info = """{"supported": true, "connected": false, "paired": true}"""
        model.refresh()
        assertNull(model.state)
        assertEquals("The collector can't reach the purifier right now.", model.away)
        respond = { 500 to "{}" }
        model.refresh()
        assertEquals("Something went wrong on the collector.", model.away)
        saved.remove("key")
        assertNull(ControlModel(newControl(), this).also { it.refresh() }.away)   // never had them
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

    // ── a schedule that ends with the alarm ──

    private fun withAlarmSchedule(json: String) = json.dropLast(1) +
        """, "schedules": [{"id": "s1", "on": true, "days": [0], "start": "23:00", "end": "alarm", "fallback": "08:00", "settings": {"night": true}}], "alarm": 5}"""

    /** The alarm is sent again at the next refresh; until then everything else works. */
    @Test fun failedAlarmTakesNothingAway() {
        info = withAlarmSchedule(info)
        status = 500
        test { model ->   // the first refresh already failed to send the alarm
            assertEquals(1, sent.size)
            assertNotNull(model.state)
            assertEquals(1, model.schedules?.size)
            assertNull(model.problem)
        }
    }

    @Test fun refusedAlarmMeansNoLongerPaired() {
        info = withAlarmSchedule(info)
        status = 401
        test { model ->
            assertNull(model.state)
            assertNull(model.schedules)
        }
    }

    @Test fun savedScheduleIsNotAFailureWhenTheAlarmFails() = test { model ->
        val saved = withAlarmSchedule("{}").replace("{, ", "{")
        respond = { r -> if (r.line.startsWith("GET")) 200 to info else if ("save" in r.body) 200 to saved else 500 to "{}" }
        assertNull(model.saveSchedule(Schedule()))
        assertEquals(listOf("save", "alarm"), sent.map { JSONObject(it).keys().next() })
        assertEquals(1, model.schedules?.size)
    }

    @Test fun alarmIsSentAgainWhenItCouldNotArrive() {
        val again = ControlProblem.entries.filter { it.passes }
        assertEquals(listOf(ControlProblem.NO_TAILSCALE, ControlProblem.COLLECTOR_AWAY, ControlProblem.PURIFIER_AWAY, ControlProblem.FAILED), again)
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

    // ── paired phones ──

    private val both = """{"phones": [{"id": "a1", "name": "Xperia 1 VI", "paired": 1798700000, "this": false},
        {"id": "b2", "name": "Pixel 11 Pro", "paired": 1798700001, "this": true}]}"""
    private val none = """{"phones": []}"""
    private val onlyOwn = """{"phones": [{"id": "b2", "name": "Pixel 11 Pro", "paired": 1798700001, "this": true}]}"""

    @Test fun removingAnotherPhoneUpdatesTheList() = test { model ->
        answer = both
        assertNull(model.loadPhones())
        assertEquals(listOf("Xperia 1 VI", "Pixel 11 Pro"), model.phones?.map { it.name })
        answer = onlyOwn
        assertNull(model.remove(model.phones!![0]))
        assertEquals(listOf("Pixel 11 Pro"), model.phones?.map { it.name })
        assertNotNull(model.state)
    }

    @Test fun removingThisPhoneEndsControl() = test { model ->
        answer = both
        model.loadPhones()
        answer = none
        assertNull(model.remove(model.phones!![1]))
        assertFalse(model.info!!.paired)
        assertNull(model.state)
        assertNull(model.phones)
        assertFalse(model.showPairCard)   // their own choice: no asking again
    }

    @Test fun failedRemovalKeepsTheList() = test { model ->
        answer = both
        model.loadPhones()
        status = 503
        assertEquals("The collector can't reach the purifier right now.", model.remove(model.phones!![1]))
        assertEquals(2, model.phones?.size)
        assertNotNull(model.state)
    }

    @Test fun listAfterRemovalByAnotherPhone() = test { model ->
        status = 401
        assertEquals("This phone is no longer paired.", model.loadPhones())
        assertFalse(model.info!!.paired)
        assertNull(model.phones)
    }

    @Test fun refreshSaysWhyThereIsNoControl() = test { model ->
        assertNull(model.problem)
        val good = url
        url = "http://192.0.2.1:8000"
        model.refresh()
        assertEquals(ControlProblem.NO_TAILSCALE, model.problem?.problem)
        url = good
        model.refresh()
        assertNull(model.problem)
    }

    // ── a command replaced while its request is on its way ──

    /** The first fan request ends with [first] after [next] was sent; every later one succeeds. */
    private suspend fun CoroutineScope.replaceDuringRequest(model: ControlModel, first: Pair<Int, String>, next: () -> Unit) {
        val arrived = CountDownLatch(1)
        val go = CountDownLatch(1)
        respond = { r ->
            when {
                r.line.startsWith("GET") -> 200 to info
                r.body == """{"fan":4}""" -> { arrived.countDown(); go.await(); first }
                else -> status to answer
            }
        }
        model.send(FAN, Setting.Fan(Fixed(4)))
        while (arrived.count > 0) delay(5)
        next()
        go.countDown()
        settle()
    }

    private val notConfirmed = 504 to """{"error": "not confirmed"}"""

    @Test fun replacedCommandDoesNotReportItsFailure() = test { model ->
        answer = """{"state": {"power": true, "fan": 5}}"""
        var during: Setting? = null
        duringRequest = { if (requests.last().body == """{"fan":5}""") during = model.pending[FAN] }
        replaceDuringRequest(model, notConfirmed) { model.send(FAN, Setting.Fan(Fixed(5))) }
        assertEquals(Setting.Fan(Fixed(5)), during)
        assertEquals(Fixed(5), model.state?.fan)
        assertTrue(model.pending.isEmpty() && model.failures.isEmpty())
    }

    @Test fun powerOffHidesTheFailureOfTheCommandBefore() = test { model ->
        answer = """{"state": {"power": false}}"""
        replaceDuringRequest(model, notConfirmed) { model.send(POWER, Setting.Power(false)) }
        assertEquals(false, model.state?.power)
        assertTrue(model.pending.isEmpty() && model.failures.isEmpty())
    }

    /** The purifier did change to 4, so 3 would be wrong. */
    @Test fun confirmedValueStaysWhenTheNextCommandFails() = test { model ->
        status = 504
        replaceDuringRequest(model, 200 to """{"state": {"power": true, "fan": 4}}""") { model.send(FAN, Setting.Fan(Fixed(5))) }
        assertEquals(Fixed(4), model.state?.fan)
        assertEquals(setOf(FAN), model.failures.keys)
    }

    /** + after "Power off" would turn the purifier on again. */
    @Test fun controlsStopAsSoonAsPowerOffIsSent() = test { model ->
        assertTrue(model.usable)
        answer = """{"state": {"power": false}}"""
        model.send(POWER, Setting.Power(false))
        assertFalse(model.usable)
        settle()
        assertFalse(model.usable)
    }

    @Test fun pairingAgainClearsOldErrors() = test { model ->
        status = 401
        model.send(NIGHT, Setting.Night(true))
        settle()
        assertEquals(setOf(NIGHT), model.failures.keys)
        model.paired()
        assertTrue(model.failures.isEmpty())
    }

    // ── Quick Tiles ──

    @Test fun aTileSwitchesThePurifier_aSecondTapTakesItBack() = test { model ->
        answer = """{"state": {"power": true, "fan": 3, "night": true}}"""
        model.switch(QuickTile.NIGHT_MODE)
        settle()
        model.switch(QuickTile.NIGHT_MODE)
        settle()
        assertEquals(listOf("""{"night":true}""", """{"night":false}"""), sent)
    }

    @Test fun tilesWithControlsOnlyOnAPairedPhone() = test { model ->
        assertTrue(model.hasControls)
        status = 401
        model.switch(QuickTile.NIGHT_MODE)
        settle()
        assertFalse(model.hasControls)
        saved.remove("key")
        assertFalse(ControlModel(newControl(), this).hasControls)
    }

    // ── notification settings ──

    private var stored = JSONObject().put("quiet", true).put("quiet_hours", org.json.JSONArray(listOf(22, 6)))
        .put("enabled", JSONObject(PushRule.entries.associate { it.key to true })).put("topic_set", true).put("location_set", true)

    /** A collector that keeps what it gets. */
    private fun collectorWithNotifications() {
        respond = {
            if (it.line.startsWith("POST /api/notifications") && status == 200) {
                stored = JSONObject(it.body).put("topic_set", true).put("location_set", true)
            }
            if (status != 200) status to "{}"
            else if (it.line.startsWith("GET")) 200 to JSONObject(info).put("notifications", stored).toString()
            else 200 to JSONObject().put("notifications", stored).toString()
        }
    }

    private fun ControlModel.turn(rule: PushRule, on: Boolean) = changeNotifications { it.copy(enabled = it.enabled + (rule.key to on)) }
    private fun ControlModel.isOn(rule: PushRule) = notifications?.enabled?.get(rule.key)

    @Test fun notificationSwitchShowsAtOnceAndIsSaved() {
        collectorWithNotifications()
        test { model ->
            var during: Boolean? = null
            duringRequest = { during = model.isOn(PushRule.FILTER) }
            model.turn(PushRule.FILTER, false)
            settle()
            assertEquals(false, during)
            assertEquals(false, model.isOn(PushRule.FILTER))
            assertNull(model.notificationsError)
        }
    }

    @Test fun failedNotificationChangeGoesBack() {
        collectorWithNotifications()
        test { model ->
            status = 500
            model.turn(PushRule.FILTER, false)
            settle()
            assertEquals(true, model.isOn(PushRule.FILTER))
            assertEquals("Something went wrong on the collector.", model.notificationsError)
        }
    }

    @Test fun notificationErrorGoesAwayAtTheSecondRefresh() {
        collectorWithNotifications()
        test { model ->
            status = 500
            model.turn(PushRule.FILTER, false)
            settle()
            status = 200
            model.refresh()
            assertNotNull(model.notificationsError)   // it may have come just before this refresh
            model.refresh()
            assertNull(model.notificationsError)
        }
    }

    @Test fun quickNotificationTapsAreBothSaved() {
        collectorWithNotifications()
        test { model ->
            model.turn(PushRule.FILTER, false)
            model.turn(PushRule.SMOG, false)
            settle()
            val last = JSONObject(sent.last()).getJSONObject("enabled")
            assertFalse(last.getBoolean("filter") || last.getBoolean("forecast_smog"))
        }
    }

    @Test fun notificationsStayWhenTheCollectorIsAway() {
        collectorWithNotifications()
        test { model ->
            status = 500
            model.refresh()
            assertNull(model.info)
            assertEquals(true, model.isOn(PushRule.FILTER))
        }
    }

    @Test fun quietHoursSurviveTurningOff() {
        collectorWithNotifications()
        test { model ->
            for (on in listOf(false, true)) {
                model.changeNotifications { it.copy(quiet = on) }
                settle()
                assertEquals("[22,6]", JSONObject(sent.last()).getJSONArray("quiet_hours").toString())
            }
            assertEquals(true, model.notifications?.quiet)
        }
    }

    @Test fun olderCollectorHasNoNotifications() = test { model -> assertNull(model.notifications) }
}
