package pl.mzych.noxoairlog.data

import android.app.AlarmManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/*
 * Purifier control and pairing: the app's side of collector/control.py (/api/control, /api/pair, /api/phones),
 * and the requests for collector/schedules.py (/api/schedules).
 * Design: docs/superpowers/specs/2026-12-27-purifier-control-design.md and 2026-12-28-state-controls-design.md
 */

/** Fan speed (1–10) or target humidity (30–70 % in steps of 5), or left to the purifier. */
sealed interface Level {
    data object Auto : Level
    data class Fixed(val value: Int) : Level
}

sealed interface Oscillation {
    data object Off : Oscillation
    data object Breeze : Oscillation
    /** 45° or 90°. */
    data class Preset(val degrees: Int) : Oscillation
    /** Both ends within 5–355° and at least 30° apart; equal ends = a fixed direction. */
    data class Range(val from: Int, val to: Int) : Oscillation
}

/** One command. The collector checks the values (command_data in control.py). */
sealed interface Setting {
    data class Power(val on: Boolean) : Setting
    data class Night(val on: Boolean) : Setting
    data class Humidifier(val on: Boolean) : Setting
    data class Fan(val speed: Level) : Setting
    data class Humidity(val target: Level) : Setting
    data class Oscillate(val oscillation: Oscillation) : Setting
    /** 0 (off) or 15–540 minutes. */
    data class Timer(val minutes: Int) : Setting
    /** Front = cooling jet, back = diffused. */
    data class Airflow(val front: Boolean) : Setting
}

internal fun Setting.toJson(): JSONObject = when (this) {
    is Setting.Power -> JSONObject().put("power", on)
    is Setting.Night -> JSONObject().put("night", on)
    is Setting.Humidifier -> JSONObject().put("humidifier", on)
    is Setting.Fan -> JSONObject().put("fan", speed.toJson())
    is Setting.Humidity -> JSONObject().put("humidity", target.toJson())
    is Setting.Oscillate -> JSONObject().put("oscillation", when (oscillation) {
        Oscillation.Off -> "off"
        Oscillation.Breeze -> "breeze"
        is Oscillation.Preset -> oscillation.degrees
        is Oscillation.Range -> JSONArray(listOf(oscillation.from, oscillation.to))
    })
    is Setting.Timer -> JSONObject().put("timer", minutes)
    is Setting.Airflow -> JSONObject().put("airflow", if (front) "front" else "back")
}

private fun Level.toJson(): Any = when (this) {
    Level.Auto -> "auto"
    is Level.Fixed -> value
}

/** What the purifier last reported; null = not known yet. Newer than /api/now, which can be a minute behind.
 *  In a [Schedule]: what it sets; null = not changed. */
data class ControlState(
    val power: Boolean? = null,
    val fan: Level? = null,
    val night: Boolean? = null,
    val humidifier: Boolean? = null,
    val humidity: Level? = null,
    val oscillation: Oscillation? = null,
    val timerMinutes: Int? = null,   // minutes left, 0 = off
    val airflowFront: Boolean? = null,
)

internal fun parseControlState(json: JSONObject): ControlState {
    fun level(name: String): Level? = when (val v = json.opt(name)) {
        "auto" -> Level.Auto
        is Int -> Level.Fixed(v)
        else -> null
    }
    return ControlState(
        power = json.opt("power") as? Boolean,
        fan = level("fan"),
        night = json.opt("night") as? Boolean,
        humidifier = json.opt("humidifier") as? Boolean,
        humidity = level("humidity"),
        oscillation = when (val v = json.opt("oscillation")) {
            "off" -> Oscillation.Off
            "breeze" -> Oscillation.Breeze
            is Int -> Oscillation.Preset(v)
            is JSONArray -> {
                val from = v.opt(0) as? Int
                val to = v.opt(1) as? Int
                if (from != null && to != null) Oscillation.Range(from, to) else null
            }
            else -> null
        },
        timerMinutes = json.opt("timer") as? Int,
        airflowFront = when (json.opt("airflow")) { "front" -> true; "back" -> false; else -> null },
    )
}

private fun parseLimits(json: JSONObject): Map<String, Double> = json.keys().asSequence().associateWith(json::getDouble)

data class ControlInfo(
    val supported: Boolean,     // false: commands for this purifier model were never tried
    val connected: Boolean,     // the collector has a connection to the purifier
    val paired: Boolean,
    val state: ControlState?,   // only for a paired phone
    val schedules: List<Schedule>? = null,   // null also with a collector that can't do them
    val alarm: Long? = null,    // this phone's next alarm as the collector knows it, epoch seconds
    val limits: Map<String, Double>? = null,   // the paired phones' alert limits; empty = none sent yet, null = an older collector
    val notifications: NotificationSettings? = null,   // null also with an older collector
)

enum class PairMethod { REMOTE, CODE }

/** A started pairing; finish it with [PurifierControl.finishPairing] within [expiresInS]. */
data class Pairing(val id: String, val expiresInS: Int)

/** A phone that may control the purifier. [name] is its model, [pairedAt] epoch seconds. */
data class PairedPhone(val id: String, val name: String, val pairedAt: Long, val thisPhone: Boolean)

enum class ControlProblem {
    NOT_PAIRED,          // pair (again)
    NO_TAILSCALE,        // Tailscale is off on this phone, or the collector's address is not a Tailscale one
    COLLECTOR_AWAY,      // no answer from the collector
    COLLECTOR_TOO_OLD,   // from before 2.0: hide control
    PURIFIER_AWAY,
    NOT_CONFIRMED,       // sent, but the purifier did not report the change
    CANT_PAIR_NOW,       // the purifier is off, or another phone is pairing (the message says which)
    PAIRING_EXPIRED,
    TOO_MANY,            // commands or wrong codes (the message says how long to wait)
    REFUSED,             // wrong value, or a wrong pairing code (the message has the tries left)
    DEMO,
    FAILED;

    /** May pass by itself: worth sending the same again later. PURIFIER_AWAY is also a logger that is restarting. */
    val passes: Boolean get() = this == NO_TAILSCALE || this == COLLECTOR_AWAY || this == PURIFIER_AWAY || this == FAILED
}

/** [message] is the collector's own explanation when it sent one. */
class ControlException(val problem: ControlProblem, message: String) : Exception(message)

/** Its own file: settings.xml goes to the Google backup, the key must not. */
internal const val CONTROL_PREFS = "control"
private const val KEY = "key"
private const val DECLINED = "pairing_declined"
/** This phone's last started pairing: a new one replaces it, instead of waiting until it runs out. */
private const val PAIRING = "pairing"
private const val LIMITS = "limits"
private const val LAST_FAN = "last_fan"
private const val LAST_HUMIDITY = "last_humidity"
private const val LAST_OSCILLATION = "last_oscillation"

class PurifierControl internal constructor(
    private val prefs: SharedPreferences,
    private val collectorUrl: () -> String,
    private val demo: () -> Boolean,
    private val phoneName: String,
    private val nextAlarm: () -> Long?,
) {
    constructor(context: Context) : this(
        context.getSharedPreferences(CONTROL_PREFS, Context.MODE_PRIVATE),
        // The model, not the name set in Android, which often has a person's name in it.
        { AppSettings.collectorUrl }, { AppSettings.demoMode }, Build.MODEL,
        { context.getSystemService(AlarmManager::class.java).nextAlarmClock?.let { it.triggerTime / 1000 } },
    )

    suspend fun fetch(): ControlInfo = request("/api/control") { _, json ->
        ControlInfo(
            supported = json.getBoolean("supported"),
            connected = json.getBoolean("connected"),
            paired = json.getBoolean("paired"),
            state = json.optJSONObject("state")?.let(::parseControlState),
            limits = json.optJSONObject("limits")?.let(::parseLimits),
            notifications = json.optJSONObject("notifications")?.let(::parseNotifications),
        ).withSchedules(json)
    }

    /** Returns only when the purifier confirmed the change (up to about 10 s). */
    suspend fun send(setting: Setting): ControlState = request("/api/control", setting.toJson()) { _, json ->
        parseControlState(json.getJSONObject("state"))
    }

    suspend fun startPairing(method: PairMethod): Pairing = oneStart.withLock {
        val body = JSONObject().put("method", method.name.lowercase()).put("name", phoneName)
            .putOpt("id", prefs.getString(PAIRING, null))
        request("/api/pair", body) { _, json ->
            // Saved here, so also when the caller is gone: the collector has started it anyway.
            Pairing(json.getString("id"), json.getInt("expires_in")).also { prefs.edit().putString(PAIRING, it.id).apply() }
        }
    }

    /** true = paired and the key is saved; false = night mode was not pressed on the remote yet, ask again. */
    suspend fun finishPairing(id: String, code: String? = null): Boolean =
        request("/api/pair", JSONObject().put("id", id).putOpt("code", code)) { status, json ->
            if (status == HttpURLConnection.HTTP_ACCEPTED) return@request false
            // The key is sent only once, so not apply().
            prefs.edit().putString(KEY, json.getString("key")).remove(DECLINED).commit()
            true
        }

    suspend fun phones(): List<PairedPhone> = request("/api/phones") { _, json -> parsePhones(json) }

    /** Returns the phones that are left. Removing this phone counts as "Don't pair": it was a choice, so no asking again. */
    suspend fun removePhone(phone: PairedPhone): List<PairedPhone> =
        request("/api/phones", JSONObject().put("remove", phone.id)) { _, json ->
            val left = parsePhones(json)
            if (phone.thisPhone) prefs.edit().remove(KEY).putString(DECLINED, "1").commit()
            left
        }

    val hasKey: Boolean get() = prefs.getString(KEY, null) != null

    suspend fun saveSchedule(info: ControlInfo, schedule: Schedule): ControlInfo =
        changeSchedules(info, JSONObject().put("save", schedule.toJson(AppSettings.homeLat, AppSettings.homeLon)))

    suspend fun deleteSchedule(info: ControlInfo, id: String): ControlInfo = changeSchedules(info, JSONObject().put("delete", id))

    /** Tells the collector this phone's next alarm, when a schedule ends with one and it is not the one in [info]. */
    suspend fun syncAlarm(info: ControlInfo): ControlInfo {
        val next = nextAlarm()
        if (next == info.alarm || info.schedules.orEmpty().none { it.end == ALARM }) return info
        return changeSchedules(info, JSONObject().put("alarm", next ?: JSONObject.NULL))
    }

    private suspend fun changeSchedules(info: ControlInfo, body: JSONObject): ControlInfo =
        request("/api/schedules", body) { _, json -> info.withSchedules(json) }

    /** The alert limits that this phone and the collector last agreed on. */
    var agreedLimits: Map<String, Double>?
        get() = prefs.getString(LIMITS, null)?.let { parseLimits(JSONObject(it)) }
        set(limits) = prefs.edit().putString(LIMITS, JSONObject(limits!!).toString()).apply()

    suspend fun sendLimits(limits: Map<String, Double>): Map<String, Double> =
        request("/api/limits", JSONObject(limits)) { _, json -> parseLimits(json.getJSONObject("limits")) }

    suspend fun sendNotifications(settings: NotificationSettings): NotificationSettings =
        request("/api/notifications", settings.toJson()) { _, json -> parseNotifications(json.getJSONObject("notifications")) }

    /** Adds an export (checked with [readExport]) to the collector's history; only new readings and notes are counted. */
    suspend fun importHistory(export: File): ImportResult {
        // Asked first: when the collector refuses halfway through an upload, its answer gets lost.
        request("/api/import") { _, _ -> }
        return request("/api/import", file = export) { _, json -> ImportResult(json.getInt("added"), json.getInt("notes")) }
    }

    /** "Don't pair" on the State tab: pairing only from Settings. Kept here and not in settings.xml, so a new phone asks again. */
    var pairingDeclined: Boolean
        get() = prefs.getString(DECLINED, null) != null
        set(on) = prefs.edit().run { if (on) putString(DECLINED, "1") else remove(DECLINED) }.apply()

    /** What the controls go back to when Auto or "off" ends: the purifier does not report it then. */
    val lastFan: Int get() = (last(LAST_FAN)?.fan as? Level.Fixed)?.value ?: 4
    val lastHumidity: Int get() = (last(LAST_HUMIDITY)?.humidity as? Level.Fixed)?.value ?: 50
    val lastOscillation: Oscillation get() = last(LAST_OSCILLATION)?.oscillation ?: Oscillation.Preset(90)

    private fun last(name: String): ControlState? = prefs.getString(name, null)?.let { parseControlState(JSONObject(it)) }

    /** After a confirmed [sent]; [before] is the state it changed. */
    fun remember(before: ControlState?, sent: Setting) {
        val (name, keep) = when (sent) {
            is Setting.Fan -> LAST_FAN to sent.takeIf { it.speed is Level.Fixed }
            is Setting.Humidity -> LAST_HUMIDITY to sent.takeIf { it.target is Level.Fixed }
            is Setting.Oscillate -> LAST_OSCILLATION to
                if (sent.oscillation != Oscillation.Off) sent
                else before?.oscillation?.takeIf { it != Oscillation.Off }?.let(Setting::Oscillate)
            else -> return
        }
        if (keep != null) prefs.edit().putString(name, keep.toJson().toString()).apply()
    }

    private suspend fun <T> request(path: String, body: JSONObject? = null, file: File? = null, read: (Int, JSONObject) -> T): T = try {
        withContext(Dispatchers.IO) {
            if (demo()) throw ControlException(ControlProblem.DEMO, "Demo mode has no purifier to control")
            val key = prefs.getString(KEY, null)
            val (status, text) = try {
                exchange(URL(collectorUrl() + path), key, body, file)
            } catch (e: IOException) {
                throw ControlException(ControlProblem.COLLECTOR_AWAY, e.message ?: e.javaClass.simpleName)
            }
            if (status !in 200..299) {
                // A newer key may have been saved while this request was on its way.
                if (status == 401 && prefs.getString(KEY, null) == key) prefs.edit().remove(KEY).commit()
                val why = try { JSONObject(text).optString("error") } catch (_: JSONException) { "" }
                throw ControlException(problemFor(status), why.ifEmpty { "Collector answered $status" })
            }
            try {
                read(status, JSONObject(text))
            } catch (_: JSONException) {
                throw ControlException(ControlProblem.FAILED, "Unexpected answer from the collector")
            }
        }
    } catch (e: ControlException) {
        // A cancelled request still ends with its own error, and nobody waits for that one any more.
        currentCoroutineContext().ensureActive()
        throw e
    }

    private fun exchange(url: URL, key: String?, body: JSONObject?, file: File?): Pair<Int, String> {
        // api.py refuses other addresses too, but by then the key has crossed the network unencrypted.
        val own = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { it.inetAddresses.toList() }
        if (!InetAddress.getAllByName(url.host).all { onlyOverTailscale(it, own) }) {
            throw ControlException(ControlProblem.NO_TAILSCALE, "Control works only over Tailscale")
        }
        val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection   // a proxy would get the key
        connection.connectTimeout = 5_000
        connection.readTimeout = if (file == null) 16_000 else 16 * 60_000   // api.py waits up to 15 s for the logger, 15 min for an import
        connection.instanceFollowRedirects = false   // never take the key to another address
        try {
            if (key != null) connection.setRequestProperty("Authorization", "Bearer $key")
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            } else if (file != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/zip")
                connection.setFixedLengthStreamingMode(file.length())
                connection.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
            }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            return status to (stream?.bufferedReader()?.use { it.readText() } ?: "")
        } finally {
            connection.disconnect()
        }
    }
}

/** For the whole app: after a rotation the new sheet has to wait for the id of the start before it. */
private val oneStart = Mutex()

private fun ControlInfo.withSchedules(json: JSONObject): ControlInfo {
    val list = json.optJSONArray("schedules") ?: return this
    return copy(schedules = List(list.length()) { parseSchedule(list.getJSONObject(it)) }, alarm = (json.opt("alarm") as? Number)?.toLong())
}

private fun parsePhones(json: JSONObject): List<PairedPhone> {
    val phones = json.getJSONArray("phones")
    return List(phones.length()) { phones.getJSONObject(it) }
        .map { PairedPhone(it.getString("id"), it.getString("name"), it.getLong("paired"), it.getBoolean("this")) }
}

private fun problemFor(status: Int): ControlProblem = when (status) {
    400 -> ControlProblem.REFUSED
    401 -> ControlProblem.NOT_PAIRED
    403 -> ControlProblem.NO_TAILSCALE
    404, 405, 501 -> ControlProblem.COLLECTOR_TOO_OLD   // like postUserNote
    409 -> ControlProblem.CANT_PAIR_NOW
    410 -> ControlProblem.PAIRING_EXPIRED
    429 -> ControlProblem.TOO_MANY
    503 -> ControlProblem.PURIFIER_AWAY
    504 -> ControlProblem.NOT_CONFIRMED
    else -> ControlProblem.FAILED
}

/**
 * Does a request to [to] stay inside Tailscale? [own]: this phone's addresses. Mobile operators use 100.64.0.0/10 too, so
 * the address alone says nothing while Tailscale is off; only Tailscale gives the phone one from its own IPv6 range.
 */
internal fun onlyOverTailscale(to: InetAddress, own: List<InetAddress>): Boolean =
    to.isLoopbackAddress || isTailscale(to) && (own.any { it is Inet6Address && isTailscale(it) && !it.isLoopbackAddress } || EMULATOR)

/** The emulator has no Tailscale: it uses the one on its computer. */
private val EMULATOR = Build.HARDWARE == "ranchu"

/** 100.64.0.0/10 or fd7a:115c:a1e0::/48. This device itself also counts: nothing leaves it. */
internal fun isTailscale(address: InetAddress): Boolean {
    val b = address.address.map { it.toInt() and 0xFF }
    return address.isLoopbackAddress ||
        (b.size == 4 && b[0] == 100 && b[1] in 64..127) ||
        b.take(6) == listOf(0xfd, 0x7a, 0x11, 0x5c, 0xa1, 0xe0)
}
