package pl.mzych.noxoairlog

import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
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
import pl.mzych.noxoairlog.data.PurifierControl
import pl.mzych.noxoairlog.data.Setting
import pl.mzych.noxoairlog.data.isTailscale
import pl.mzych.noxoairlog.data.parseControlState
import pl.mzych.noxoairlog.data.toJson
import java.io.File
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** data/Control.kt against a small local server that answers like collector/control.py. */
class ControlTest {
    private class Request(val line: String, val headers: Map<String, String>, val body: String)

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val requests = CopyOnWriteArrayList<Request>()
    private var status = 200
    private var answer = "{}"
    private var duringRequest = {}

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    val line = input.readLine()
                    val headers = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }
                        .associate { it.substringBefore(":").lowercase() to it.substringAfter(":").trim() }
                    val body = CharArray(headers["content-length"]?.toInt() ?: 0)
                    var read = 0
                    while (read < body.size) read += input.read(body, read, body.size - read)
                    requests += Request(line, headers, String(body))
                    duringRequest()
                    socket.getOutputStream().write(
                        "HTTP/1.1 $status X\r\nContent-Length: ${answer.length}\r\nConnection: close\r\n\r\n$answer".toByteArray())
                }
            }
        }
    }

    @After fun close() = server.close()

    /** SharedPreferences that keeps its strings in [saved]. */
    private val saved = mutableMapOf<String, String>()
    private val prefs: SharedPreferences = fake { name, args ->
        when (name) {
            "getString" -> saved[args[0]] ?: args[1]
            "edit" -> editor
            else -> error(name)
        }
    }
    private val editor: SharedPreferences.Editor by lazy {
        fake { name, args ->
            when (name) {
                "putString" -> editor.also { saved[args[0] as String] = args[1] as String }
                "remove" -> editor.also { saved.remove(args[0]) }
                "commit" -> true
                "apply" -> null
                else -> error(name)
            }
        }
    }

    private inline fun <reified T> fake(crossinline call: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T

    private var demo = false
    private var url = "http://127.0.0.1:${server.localPort}"
    private val control = PurifierControl(prefs, { url }, { demo })

    private fun pairedWith(key: String) = prefs.edit().putString("key", key).commit()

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
            "humidity": "auto", "oscillation": [90, 180], "timer": 19}"""))
        assertEquals(true, s.power)
        assertEquals(Level.Fixed(4), s.fan)
        assertEquals(false, s.night)
        assertEquals(true, s.humidifier)
        assertEquals(Level.Auto, s.humidity)
        assertEquals(Oscillation.Range(90, 180), s.oscillation)
        assertEquals(19, s.timerMinutes)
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
            "oscillation": null, "timer": null}""")) {
            val s = parseControlState(JSONObject(json))
            assertEquals(List(7) { null },
                listOf(s.power, s.fan, s.night, s.humidifier, s.humidity, s.oscillation, s.timerMinutes))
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

    @Test fun pairingStarts() {
        answer = """{"id": "p1", "expires_in": 60}"""
        val p = runBlocking { control.startPairing(PairMethod.REMOTE) }
        assertEquals("p1", p.id)
        assertEquals(60, p.expiresInS)
        assertEquals("POST /api/pair HTTP/1.1", requests.single().line)
        assertEquals("""{"method":"remote"}""", requests.single().body)
    }

    @Test fun codeCanReplaceTheRemote() {
        answer = """{"id": "p2", "expires_in": 120}"""
        runBlocking { control.startPairing(PairMethod.CODE, replaces = "p1") }
        val body = JSONObject(requests.single().body)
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
}
