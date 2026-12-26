package pl.mzych.noxoairlog.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/*
 * "Diagnose setup" — the phone's version of diagnose.py: checks every link from this phone to the
 * purifier and says what to fix. Same thresholds and wording as diagnose.py where the check exists
 * there (desktop-only checks like Syncthing and Streamlit are replaced by the app's own local copy).
 */

enum class CheckStatus { OK, WARN, FAIL, SKIP }

data class CheckResult(val name: String, val status: CheckStatus, val detail: String, val fix: String? = null)

suspend fun runDiagnose(context: Context): List<CheckResult> = if (AppSettings.demoMode) {
    listOf(CheckResult("Demo mode", CheckStatus.SKIP, "Sample data from a real purifier — no collector is connected",
        "Exit the demo and set up a collector to check your own."))
} else withContext(Dispatchers.IO) {
    val results = mutableListOf<CheckResult>()
    results += checkVpn(context)
    val (api, payload) = checkCollectorApi()
    results += api
    results += checkCollectorPower(payload)
    results += checkLocalCopy(context, payload)
    results
}

private fun checkVpn(context: Context): CheckResult {
    val name = "Tailscale (VPN)"
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        ?: return CheckResult(name, CheckStatus.FAIL, "No network connection", "Turn on Wi-Fi or mobile data.")
    return if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
        CheckResult(name, CheckStatus.OK, "VPN active")
    } else {
        CheckResult(name, CheckStatus.WARN, "No VPN active — the collector's 100.x address needs Tailscale",
            "Open the Tailscale app and connect.")
    }
}

private fun checkCollectorApi(): Pair<CheckResult, JSONObject?> {
    val url = "${AppSettings.collectorUrl}/api/now"
    val t0 = System.nanoTime()
    val payload = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5_000
        c.readTimeout = 8_000
        try { JSONObject(c.inputStream.bufferedReader().use { it.readText() }) } finally { c.disconnect() }
    } catch (e: Exception) {
        return CheckResult("Collector API", CheckStatus.FAIL, "Unreachable (${e.message ?: e.javaClass.simpleName})",
            "Check that the collector is on and running, and that Tailscale is connected on it. Restarting it often helps.") to null
    }
    val ms = (System.nanoTime() - t0) / 1_000_000
    if (payload.has("error")) {
        return CheckResult("Collector API", CheckStatus.FAIL, "API error: ${payload.getString("error")}",
            "Check on the collector that logger.py is running and env.csv is in the DysonData folder.") to null
    }

    val age = payload.optInt("age_seconds", 99999)
    val aqi = payload.optJSONObject("aqi")
    val st = payload.optJSONObject("state") ?: JSONObject()
    val alerts = buildList {
        if (st.has("water_tank_ok") && !st.isNull("water_tank_ok") && !st.getBoolean("water_tank_ok"))
            add("WATER TANK ALERT (${st.optString("water_alert_code")})")
        st.optDouble("filter_life_pct").takeIf { !it.isNaN() && it <= 15 }?.let { add("Filter low (%.0f%%)".format(it)) }
        st.optDouble("deep_clean_hours_left").takeIf { !it.isNaN() && it <= 24 }?.let { add("Deep clean due soon (%.0fh)".format(it)) }
    }
    val detail = "HTTP 200 ($ms ms) · last sample ${age}s ago · AQI ${aqi?.optString("tier") ?: "?"} " +
        "(${aqi?.optString("dominant_label") ?: "?"})" + if (alerts.isNotEmpty()) " · " + alerts.joinToString(" | ") else ""
    val name = "Collector API & MQTT"
    val result = when {
        age > 300 -> CheckResult(name, CheckStatus.FAIL,
            "API up, but data is STALE (${age / 60} min old) — logger.py or the purifier stopped sending",
            "Restart the purifier (unplug it for 30 seconds), then check that the collector is on your home network.")
        age > 120 || alerts.isNotEmpty() -> CheckResult(name, CheckStatus.WARN, detail,
            if (alerts.isNotEmpty()) "Check the water tank, filter or deep clean." else "Verify the 1-minute logger interval.")
        else -> CheckResult(name, CheckStatus.OK, detail)
    }
    return result to payload
}

/** Same rules as check_collector_power in diagnose.py. */
internal fun checkCollectorPower(payload: JSONObject?): CheckResult {
    val name = "Collector battery"
    if (payload == null) return CheckResult(name, CheckStatus.SKIP, "Skipped (collector API unreachable)")
    val bat = payload.optJSONObject("collector")
        ?: return CheckResult(name, CheckStatus.WARN, "Collector API does not report battery yet", "Update the collector (see the setup guide on GitHub).")
    // Raspberry Pi or desktop computer (read_battery in api.py): nothing to check.
    if (bat.optString("error") == "no battery on this collector") return CheckResult(name, CheckStatus.SKIP, "The collector has no battery")
    if (bat.has("error")) {
        return CheckResult(name, CheckStatus.WARN, bat.getString("error"),
            "On an Android collector: install the Termux:API app and run `pkg install termux-api` in Termux.")
    }
    val pct = if (bat.isNull("battery_pct")) null else bat.optInt("battery_pct")
    val plugged = bat.optBoolean("plugged")
    val temp = bat.optDouble("temperature_c").takeIf { !it.isNaN() }
    val status = bat.optString("status").lowercase()
    val tempS = temp?.let { " · %.0f °C".format(it) } ?: ""
    val detail = if (plugged) "$pct% · charging via ${bat.optString("plugged_raw", "?")} ($status)$tempS"
    else "$pct% · UNPLUGGED ($status)$tempS"
    return when {
        temp != null && temp >= 45 -> CheckResult(name, CheckStatus.WARN, "$detail — running hot", "Move the phone somewhere cooler / out of direct sun.")
        pct == null -> CheckResult(name, CheckStatus.WARN, detail)
        !plugged && pct < 20 -> CheckResult(name, CheckStatus.FAIL, "$detail — collector will die soon", "Plug the collector phone into its charger now.")
        !plugged -> CheckResult(name, CheckStatus.WARN, detail, "Plug the collector phone into its charger.")
        pct < 20 -> CheckResult(name, CheckStatus.WARN, "$detail — charging too slowly?", "Check the cable/charger (use a ≥ 1 A adapter).")
        else -> CheckResult(name, CheckStatus.OK, detail)
    }
}

/** The app's local history (Charts + predictions) vs the collector's newest reading. */
private suspend fun checkLocalCopy(context: Context, payload: JSONObject?): CheckResult {
    val name = "Local history copy"
    val rows = HistoryStore.readings(context)
    if (rows.isEmpty()) {
        return CheckResult(name, CheckStatus.WARN, "Nothing stored yet", "Open Charts or pull to refresh to download the history.")
    }
    val lastT = rows.last().t
    val apiT = payload?.optString("timestamp")?.let {
        runCatching { java.time.OffsetDateTime.parse(it).toEpochSecond() }.getOrNull()
    }
    val base = "%,d readings".format(rows.size)
    if (apiT == null) return CheckResult(name, CheckStatus.OK, base)
    val lag = apiT - lastT
    return if (lag > 300) {
        CheckResult(name, CheckStatus.WARN, "$base · ${lag / 60} min behind the collector", "Pull down on Charts to sync.")
    } else {
        CheckResult(name, CheckStatus.OK, "$base · up to date (lag ${maxOf(lag, 0)} s)")
    }
}
