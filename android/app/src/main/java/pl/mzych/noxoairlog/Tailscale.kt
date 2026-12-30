package pl.mzych.noxoairlog

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import pl.mzych.noxoairlog.data.AppSettings

/*
 * Settings → Advanced → Tailscale: on when AirLog opens, off again when it closes. Tailscale takes both as broadcasts
 * from other apps (its IPNReceiver). When it can't connect by itself, it shows its own notification.
 */

private const val TURN_OFF = "tailscale-off"

/** AirLog is on the screen. Another VPN that is on stays on: Android runs only one at a time. */
fun tailscaleOnOpen(context: Context) {
    WorkManager.getInstance(context).cancelUniqueWork(TURN_OFF)
    if (!AppSettings.tailscaleOnOpen || AppSettings.demoMode || context.connectivity.vpnOn) return
    context.tellTailscale("CONNECT_VPN")
    AppSettings.updateTailscaleStarted(true)
}

/** AirLog left the screen. Waits a minute, so that a look at another app doesn't end the connection. */
fun tailscaleOnClose(context: Context) {
    if (!AppSettings.tailscaleOffOnClose || !AppSettings.tailscaleStarted) return
    WorkManager.getInstance(context).enqueueUniqueWork(TURN_OFF, ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<TailscaleOffWorker>().setInitialDelay(1, TimeUnit.MINUTES).build())
}

class TailscaleOffWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        applicationContext.tellTailscale("DISCONNECT_VPN")
        AppSettings.updateTailscaleStarted(false)
        return Result.success()
    }
}

private fun Context.tellTailscale(action: String) = sendBroadcast(Intent("com.tailscale.ipn.$action")
    .setClassName("com.tailscale.ipn", "com.tailscale.ipn.IPNReceiver")
    .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES))

private val Context.connectivity get() = getSystemService(ConnectivityManager::class.java)
private val ConnectivityManager.vpnOn get() = getNetworkCapabilities(activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

/** Calls [onConnected] when Wi-Fi, mobile data or a VPN comes up, so the data doesn't wait for the next refresh. */
@Composable
fun WhenNetworkConnects(onConnected: () -> Unit) {
    val connectivity = LocalContext.current.connectivity
    DisposableEffect(Unit) {
        @Suppress("DEPRECATION") val before = connectivity.allNetworks.toSet()   // Android reports these too
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { if (network !in before) onConnected() }
        }
        // Not the default network: with Tailscale on that stays the VPN when Wi-Fi goes and comes back.
        val all = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        connectivity.registerNetworkCallback(all, callback, Handler(Looper.getMainLooper()))
        onDispose { connectivity.unregisterNetworkCallback(callback) }
    }
}
