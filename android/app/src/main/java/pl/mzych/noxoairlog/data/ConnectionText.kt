package pl.mzych.noxoairlog.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException

/* What to do when the collector can't be read. The technical details are in Settings → Advanced → Diagnose setup. */

/** Nothing answered, so asking for more only waits for another timeout. */
fun isUnreachable(e: Throwable): Boolean = e is SocketException || e is SocketTimeoutException || e is UnknownHostException

/** 100.64.0.0/10 or a *.ts.net name. */
internal fun isTailscaleAddress(url: String): Boolean {
    val host = runCatching { URI(url).host }.getOrNull() ?: return false
    val parts = host.split(".").map { it.toIntOrNull() }
    return host.endsWith(".ts.net") || parts.size == 4 && parts[0] == 100 && parts[1] in 64..127
}

internal fun connectionMessage(e: Throwable, online: Boolean, vpn: Boolean, url: String): String {
    val tailscale = isTailscaleAddress(url)
    return when {
        !isUnreachable(e) -> "The collector's answer can't be read. Check its address and that it is up to date."
        !online -> "This phone is offline. Turn on Wi-Fi or mobile data."
        tailscale && !vpn -> "Tailscale is off on this phone. Turn it on and connect."
        tailscale -> "Check that the collector is on and that Tailscale is connected on it."
        else -> "Check that the collector is on and that this phone is on the same network."
    }
}

fun connectionMessage(context: Context, e: Throwable, url: String = AppSettings.collectorUrl): String {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
    return connectionMessage(e, online = caps != null, vpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true, url = url)
}
