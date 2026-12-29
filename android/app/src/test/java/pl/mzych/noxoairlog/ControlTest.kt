package pl.mzych.noxoairlog

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pl.mzych.noxoairlog.data.CONTROL_PREFS
import pl.mzych.noxoairlog.data.ControlException
import pl.mzych.noxoairlog.data.ControlProblem
import pl.mzych.noxoairlog.data.Level
import pl.mzych.noxoairlog.data.Oscillation
import pl.mzych.noxoairlog.data.PairMethod
import pl.mzych.noxoairlog.data.PairedPhone
import pl.mzych.noxoairlog.data.Setting
import pl.mzych.noxoairlog.data.isTailscale
import pl.mzych.noxoairlog.data.onlyOverTailscale
import pl.mzych.noxoairlog.data.parseControlState
import pl.mzych.noxoairlog.data.toJson
import java.io.File
import java.net.InetAddress

/** data/Control.kt against a small local server that answers like collector/control.py. */
class ControlTest : CollectorTest() {
    private val control = newControl()

    private fun problemOf(block: suspend () -> Unit): ControlException {
        try {
            runBlocking { block() }
        } catch (e: ControlException) {
            return e
        }
        fail("no ControlException")
        error("unreachable")
    }

    // ── commands ──

    private fun assertBody(expected: String, setting: Setting) =
        assertEquals(JSONObject(expected).toString(), setting.toJson().toString())

    /** The same bodies as in collector/test_control.py. */
    @Test fun everySettingHasTheBodyTheCollectorExpects() {
        assertBody("""{"power": true}""", Setting.Power(true))
        assertBody("""{"night": false}""", Setting.Night(false))
        assertBody("""{"humidifier": true}""", Setting.Humidifier(true))
        assertBody("""{"fan": 4}""", Setting.Fan(Level.Fixed(4)))
        assertBody("""{"fan": "auto"}""", Setting.Fan(Level.Auto))
        assertBody("""{"humidity": 50}""", Setting.Humidity(Level.Fixed(50)))
        assertBody("""{"humidity": "auto"}""", Setting.Humidity(Level.Auto))
        assertBody("""{"oscillation": "off"}""", Setting.Oscillate(Oscillation.Off))
        assertBody("""{"oscillation": "breeze"}""", Setting.Oscillate(Oscillation.Breeze))
        assertBody("""{"oscillation": 90}""", Setting.Oscillate(Oscillation.Preset(90)))
        assertBody("""{"oscillation": [90, 180]}""", Setting.Oscillate(Oscillation.Range(90, 180)))
        assertBody("""{"timer": 120}""", Setting.Timer(120))
        assertBody("""{"airflow": "front"}""", Setting.Airflow(front = true))
        assertBody("""{"airflow": "back"}""", Setting.Airflow(front = false))
    }

    @Test fun commandSendsTheKeyAndReturnsTheConfirmedState() {
        pairedWith("abc")
        answer = """{"state": {"night": true}}"""
        val state = runBlocking { control.send(Setting.Night(true)) }
        assertEquals(true, state.night)
        val r = requests.single()
        assertEquals("POST /api/control HTTP/1.1", r.line)
        assertEquals("Bearer abc", r.headers["authorization"])
        assertEquals("application/json", r.headers["content-type"])
        assertEquals("""{"night":true}""", r.body)
    }

    // ── state ──

    @Test fun stateIsRead() {
        val s = parseControlState(JSONObject("""{"power": true, "fan": 4, "night": false, "humidifier": true,
            "humidity": "auto", "oscillation": [90, 180], "timer": 19, "airflow": "back"}"""))
        assertEquals(true, s.power)
        assertEquals(Level.Fixed(4), s.fan)
        assertEquals(false, s.night)
        assertEquals(true, s.humidifier)
        assertEquals(Level.Auto, s.humidity)
        assertEquals(Oscillation.Range(90, 180), s.oscillation)
        assertEquals(19, s.timerMinutes)
        assertEquals(false, s.airflowFront)
        assertEquals(true, parseControlState(JSONObject("""{"airflow": "front"}""")).airflowFront)
    }

    @Test fun everyOscillationIsRead() {
        fun read(v: String) = parseControlState(JSONObject("""{"oscillation": $v}""")).oscillation
        assertEquals(Oscillation.Off, read("\"off\""))
        assertEquals(Oscillation.Breeze, read("\"breeze\""))
        assertEquals(Oscillation.Preset(45), read("45"))
        assertNull(read("[null, null]"))
    }

    @Test fun unknownValuesAreNull() {
        for (json in listOf("{}", """{"power": null, "fan": null, "night": null, "humidifier": null, "humidity": null,
            "oscillation": null, "timer": null, "airflow": null}""")) {
            val s = parseControlState(JSONObject(json))
            assertEquals(List(8) { null },
                listOf(s.power, s.fan, s.night, s.humidifier, s.humidity, s.oscillation, s.timerMinutes, s.airflowFront))
        }
    }

    @Test fun unpairedPhoneGetsNoStateAndSendsNoKey() {
        answer = """{"supported": true, "connected": false, "paired": false}"""
        val info = runBlocking { control.fetch() }
        assertTrue(info.supported)
        assertFalse(info.connected)
        assertFalse(info.paired)
        assertNull(info.state)
        assertEquals("GET /api/control HTTP/1.1", requests.single().line)
        assertNull(requests.single().headers["authorization"])
    }

    // ── errors ──

    @Test fun everyStatusHasItsProblem() {
        val expected = mapOf(
            400 to ControlProblem.REFUSED, 401 to ControlProblem.NOT_PAIRED, 403 to ControlProblem.NO_TAILSCALE,
            404 to ControlProblem.COLLECTOR_TOO_OLD, 409 to ControlProblem.CANT_PAIR_NOW,
            410 to ControlProblem.PAIRING_EXPIRED, 429 to ControlProblem.TOO_MANY, 500 to ControlProblem.FAILED,
            503 to ControlProblem.PURIFIER_AWAY, 504 to ControlProblem.NOT_CONFIRMED,
        )
        answer = """{"error": "why"}"""
        for ((code, problem) in expected) {
            status = code
            val e = problemOf { control.send(Setting.Night(true)) }
            assertEquals("$code", problem, e.problem)
            assertEquals("why", e.message)
        }
    }

    @Test fun answerThatIsNotFromTheCollectorIsAFailure() {
        for (text in listOf("<html>", "{}")) {
            answer = text
            assertEquals(ControlProblem.FAILED, problemOf { control.send(Setting.Night(true)) }.problem)
        }
    }

    @Test fun collectorThatDoesNotAnswerIsAway() {
        server.close()
        assertEquals(ControlProblem.COLLECTOR_AWAY, problemOf { control.fetch() }.problem)
    }

    @Test fun demoSendsNothing() {
        demo = true
        assertEquals(ControlProblem.DEMO, problemOf { control.send(Setting.Night(true)) }.problem)
        assertEquals(ControlProblem.DEMO, problemOf { control.startPairing(PairMethod.REMOTE) }.problem)
        assertTrue(requests.isEmpty())
    }

    // ── the key ──

    /** 192.0.2.1 is a documentation address: a request to it would time out as COLLECTOR_AWAY. */
    @Test fun keyIsNotSentOutsideTailscale() {
        pairedWith("abc")
        url = "http://192.0.2.1:8000"
        assertEquals(ControlProblem.NO_TAILSCALE, problemOf { control.send(Setting.Night(true)) }.problem)
    }

    @Test fun tailscaleAddresses() {
        fun check(ip: String) = isTailscale(InetAddress.getByName(ip))
        for (ip in listOf("100.64.0.1", "100.127.255.254", "fd7a:115c:a1e0::1")) assertTrue(ip, check(ip))
        for (ip in listOf("100.63.0.1", "100.128.0.1", "192.168.1.5", "fd00::1")) assertFalse(ip, check(ip))
    }

    /** Mobile operators use 100.64.0.0/10 too, so with Tailscale off the key would go to a stranger's device. */
    @Test fun tailscaleAddressCountsOnlyWhileThisPhoneIsInTailscale() {
        fun check(to: String, vararg own: String) = onlyOverTailscale(InetAddress.getByName(to), own.map(InetAddress::getByName))
        assertTrue(check("100.64.0.1", "10.0.0.7", "100.70.0.2", "fd7a:115c:a1e0::2"))
        assertFalse(check("100.64.0.1", "100.70.0.2", "fd00::1"))
        assertFalse(check("192.168.1.5", "fd7a:115c:a1e0::2"))
        assertTrue(check("127.0.0.1"))   // nothing leaves the phone
    }

    @Test fun refusedKeyIsRemoved() {
        pairedWith("abc")
        status = 401
        problemOf { control.send(Setting.Night(true)) }
        assertTrue(saved.isEmpty())
    }

    @Test fun otherErrorsKeepTheKey() {
        pairedWith("abc")
        status = 503
        problemOf { control.send(Setting.Night(true)) }
        assertEquals(mapOf("key" to "abc"), saved)
    }

    @Test fun lateRefusalDoesNotRemoveANewerKey() {
        pairedWith("old")
        status = 401
        duringRequest = { pairedWith("new") }
        problemOf { control.send(Setting.Night(true)) }
        assertEquals(mapOf("key" to "new"), saved)
    }

    @Test fun keyStaysOutOfTheGoogleBackup() {
        val rules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        val backedUp = Regex("""<include[^>]*path="([^"]+)"""").findAll(rules).map { it.groupValues[1] }.toList()
        assertEquals(listOf("settings.xml"), backedUp)
        assertFalse("$CONTROL_PREFS.xml" in backedUp)
    }

    // ── pairing ──

    @Test fun pairingSendsTheModelName() {
        answer = """{"id": "p1", "expires_in": 60}"""
        val p = runBlocking { control.startPairing(PairMethod.REMOTE) }
        assertEquals("p1", p.id)
        assertEquals(60, p.expiresInS)
        assertEquals("POST /api/pair HTTP/1.1", requests.single().line)
        assertEquals(JSONObject("""{"method": "remote", "name": "Pixel 11 Pro"}""").toString(), JSONObject(requests.single().body).toString())
    }

    /** From the remote to the code, or after closing the sheet: otherwise the collector says that another phone is pairing. */
    @Test fun newPairingReplacesThisPhonesLastOne() {
        answer = """{"id": "p1", "expires_in": 60}"""
        runBlocking { control.startPairing(PairMethod.REMOTE) }
        runBlocking { control.startPairing(PairMethod.CODE) }
        val body = JSONObject(requests.last().body)
        assertEquals("code", body.getString("method"))
        assertEquals("p1", body.getString("id"))
    }

    @Test fun waitingForTheRemoteSavesNothing() {
        status = 202
        answer = """{"waiting": true}"""
        assertFalse(runBlocking { control.finishPairing("p1") })
        assertEquals("""{"id":"p1"}""", requests.single().body)
        assertTrue(saved.isEmpty())
    }

    @Test fun finishedPairingSavesTheKey() {
        answer = """{"key": "k"}"""
        assertTrue(runBlocking { control.finishPairing("p1", code = "012345") })
        assertEquals("012345", JSONObject(requests.single().body).getString("code"))
        assertEquals(mapOf("key" to "k"), saved)
    }

    @Test fun pairingClearsDeclined() {
        control.pairingDeclined = true
        assertTrue(newControl().pairingDeclined)
        answer = """{"key": "k"}"""
        runBlocking { control.finishPairing("p1") }
        assertFalse(newControl().pairingDeclined)
    }

    // ── paired phones ──

    private val other = PairedPhone("a1", "Xperia 1 VI", 1_798_700_000, thisPhone = false)
    private val own = PairedPhone("b2", "Pixel 11 Pro", 1_798_700_001, thisPhone = true)

    @Test fun phonesAreRead() {
        pairedWith("abc")
        answer = """{"phones": [{"id": "a1", "name": "Xperia 1 VI", "paired": 1798700000, "this": false},
            {"id": "b2", "name": "Pixel 11 Pro", "paired": 1798700001, "this": true}]}"""
        assertEquals(listOf(other, own), runBlocking { control.phones() })
        assertEquals("GET /api/phones HTTP/1.1", requests.single().line)
        assertEquals("Bearer abc", requests.single().headers["authorization"])
    }

    @Test fun removingAnotherPhoneKeepsTheKey() {
        pairedWith("abc")
        answer = """{"phones": [{"id": "b2", "name": "Pixel 11 Pro", "paired": 1798700001, "this": true}]}"""
        assertEquals(listOf(own), runBlocking { control.removePhone(other) })
        assertEquals("POST /api/phones HTTP/1.1", requests.single().line)
        assertEquals("""{"remove":"a1"}""", requests.single().body)
        assertEquals(mapOf("key" to "abc"), saved)
        assertFalse(control.pairingDeclined)
    }

    @Test fun removingThisPhoneDropsTheKeyAndAsksNoMore() {
        pairedWith("abc")
        status = 503
        problemOf { control.removePhone(own) }
        assertEquals(mapOf("key" to "abc"), saved)
        assertFalse(control.pairingDeclined)
        status = 200
        answer = """{"phones": []}"""
        runBlocking { control.removePhone(own) }
        assertNull(saved["key"])
        assertTrue(control.pairingDeclined)
    }

    // ── last choices ──

    @Test fun lastChoices() {
        fun last() = newControl().run { Triple(lastFan, lastHumidity, lastOscillation) }
        assertEquals(Triple(4, 50, Oscillation.Preset(90)), last())
        val breeze = parseControlState(JSONObject("""{"oscillation": "breeze"}"""))
        control.remember(breeze, Setting.Fan(Level.Fixed(6)))
        control.remember(breeze, Setting.Fan(Level.Auto))
        control.remember(breeze, Setting.Humidity(Level.Fixed(65)))
        control.remember(breeze, Setting.Humidity(Level.Auto))
        control.remember(breeze, Setting.Night(true))
        assertEquals(Triple(6, 65, Oscillation.Preset(90)), last())
        control.remember(breeze, Setting.Oscillate(Oscillation.Off))   // set with the remote or MyDyson
        assertEquals(Oscillation.Breeze, last().third)
        control.remember(breeze, Setting.Oscillate(Oscillation.Range(5, 355)))
        assertEquals(Oscillation.Range(5, 355), last().third)
        control.remember(null, Setting.Oscillate(Oscillation.Off))
        assertEquals(Oscillation.Range(5, 355), last().third)
    }

    @Test fun limitsAreSentAndRemembered() = runBlocking {
        pairedWith("abc")
        val limits = mapOf("pm25" to 10.0, "hcho" to 0.1)
        respond = { 200 to if (it.line.startsWith("GET")) """{"supported": true, "connected": true, "paired": true, "limits": {}}""" else """{"limits": ${it.body}}""" }
        val control = newControl()
        assertEquals(emptyMap<String, Double>(), control.fetch().limits)
        assertEquals(null, control.agreedLimits)
        assertEquals(limits, control.sendLimits(limits))
        control.agreedLimits = limits
        assertEquals(limits, control.agreedLimits)
    }
}
