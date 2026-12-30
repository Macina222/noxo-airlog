package pl.mzych.noxoairlog.data

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.exp
import kotlin.math.roundToInt
import java.time.LocalDateTime

/** Pressure of water vapour in saturated air, relative to 0 °C (Magnus formula). */
internal fun vapour(tempC: Double): Double = exp(17.62 * tempC / (243.12 + tempC))

/**
 * Indoor humidity at which the air on a cold wall reaches 80 %, where mould starts to grow. The wall is a weak corner:
 * 70 % of the way from the outdoor to the indoor temperature, the least that building rules usually allow (fRsi 0.7).
 */
fun wallHumidityLimit(indoorC: Double, outsideC: Double): Double =
    80.0 * vapour(outsideC + 0.7 * (indoorC - outsideC)) / vapour(indoorC)

/**
 * Word and colour for [value] on the climate cards and widgets. Compared as shown, with [decimals]: 52 % must not be above
 * "37–52 %" because the limit is really 51.8.
 */
fun comfortStatus(value: Double, comfort: ClosedFloatingPointRange<Double>, decimals: Int): Pair<String, String> {
    fun shown(v: Double) = BigDecimal.valueOf(v).setScale(decimals, RoundingMode.HALF_UP)   // as String.format does
    return when {
        shown(value) < shown(comfort.start) -> "Below comfort" to "#38BDF8"
        shown(value) > shown(comfort.endInclusive) -> "Above comfort" to "#F59E0B"
        else -> "Optimal" to "#22C55E"
    }
}

/** Walls follow the day, not the hour. Null when less than half a day is known. */
fun dayTemperature(forecast: List<ForecastHour>, now: LocalDateTime): Double? =
    upcomingHours(forecast, now).take(24).mapNotNull { it.tempC }.takeIf { it.size >= 12 }?.average()

/** The highest humidifier target (steps of 5 %) for [limit], when the one set now is higher; null = nothing to change. */
fun lowerTarget(data: NowData, limit: Double): Int? {
    val best = (limit / 5).roundToInt() * 5
    return best.takeIf { data.device.humidifierOn && (data.targetHumidityPct ?: 0.0) > best }
}
