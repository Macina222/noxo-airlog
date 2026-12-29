package pl.mzych.noxoairlog

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.ForecastHour
import pl.mzych.noxoairlog.data.OutdoorNow
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.dayTemperature
import java.io.IOException
import pl.mzych.noxoairlog.data.fetchForecast
import pl.mzych.noxoairlog.data.fetchOutdoorNow
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime

private const val TIPS_REFRESH_MS = 30 * 60 * 1000L
private const val TIPS_RETRY_MS = 60 * 1000L

/**
 * Outdoor data for the Tips tab. Lives in DysonApp (like NowModel) so it survives tab switches.
 * The outlook itself is computed by the screen from [outdoor] + [forecast], so it follows the
 * indoor reading and the Settings limit without refetching.
 */
class TipsModel(private val loader: suspend (lat: Double, lon: Double) -> Pair<OutdoorNow, List<ForecastHour>>) {
    var outdoor by mutableStateOf<OutdoorNow?>(null)
        private set
    var forecast by mutableStateOf<List<ForecastHour>>(emptyList())
        private set
    /** Last error; null when the last refresh worked. Old data stays on screen. */
    var error by mutableStateOf<String?>(null)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var lastUpdated by mutableStateOf<Instant?>(null)
        private set
    /** Bumped by [refresh] to restart the loop right away. */
    var restartCount by mutableIntStateOf(0)
        private set

    suspend fun refreshOnce(lat: Double, lon: Double) {
        try {
            val (o, f) = loader(lat, lon)
            outdoor = o
            forecast = f
            lastUpdated = Instant.now()
            error = null
        } catch (e: CancellationException) {
            throw e   // restarted (pull / new home location): not a connection problem
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }

    /** Pull-to-refresh. */
    fun refresh() {
        if (refreshing) return
        refreshing = true
        restartCount++
    }

    /** The timer in [refreshForever] stops while the phone sleeps, so the data can be older than it allows. */
    fun isOutdated(now: Instant = Instant.now()): Boolean =
        lastUpdated?.let { Duration.between(it, now).toMillis() > TIPS_REFRESH_MS } ?: (error != null)

    suspend fun refreshForever(lat: Double, lon: Double) {
        while (true) {
            refreshOnce(lat, lon)
            refreshing = false
            delay(if (error == null) TIPS_REFRESH_MS else TIPS_RETRY_MS)
        }
    }
}

/**
 * Outdoor "now" + forecast for one place, fetched in parallel. A failed forecast doesn't throw away a
 * good GIOŚ reading: it comes back empty and the screen says "Forecast unavailable".
 */
suspend fun loadOutdoor(
    lat: Double,
    lon: Double,
    now: suspend (Double, Double) -> OutdoorNow = ::fetchOutdoorNow,
    forecast: suspend (Double, Double) -> List<ForecastHour> = ::fetchForecast,
): Pair<OutdoorNow, List<ForecastHour>> = coroutineScope {
    val f = async {
        try {
            forecast(lat, lon)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }
    val o = async { now(lat, lon) }
    val air = o.await()
    val hours = f.await()
    if (hours.isEmpty() && air.pm25 == null && air.pm10 == null && air.tempC == null) throw IOException("No outdoor data")
    air to hours
}

/** Creates the TipsModel once; reloads every 30 min, on return to the app when older than that, on pull, and when the home location changes. */
@Composable
fun rememberTipsModel(): TipsModel {
    val model = remember { TipsModel { lat, lon -> loadOutdoor(lat, lon) } }
    LaunchedEffect(model.restartCount, AppSettings.homeLat, AppSettings.homeLon) {
        model.refreshForever(AppSettings.homeLat, AppSettings.homeLon)
    }
    LaunchedEffect(model.forecast) {
        dayTemperature(model.forecast, LocalDateTime.now(REPORT_ZONE))?.let(AppSettings::updateOutsideDay)
    }
    // Back in the app, e.g. in the morning: don't show last evening's air as current.
    LifecycleResumeEffect(model) {
        if (model.isOutdated()) model.refresh()
        onPauseOrDispose { }
    }
    return model
}
