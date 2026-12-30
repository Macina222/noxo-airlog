package pl.mzych.noxoairlog.data

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/* Rules and texts of the controls on the State tab. Design: docs/superpowers/specs/2026-12-28-state-controls-design.md */

/** The app's own rule: night mode puts the fan at 4, but the purifier also takes a higher speed in it. */
const val NIGHT_MAX = 4

/** Sleep timer slider, minutes. */
val TIMER_STEPS = listOf(0, 15, 30, 45, 60, 90, 120, 180, 240, 300, 360, 420, 480, 540)

/** 180° and 350° are not presets on this model, so they are sent as ranges. */
val HALF = Oscillation.Range(90, 270)
val FULL = Oscillation.Range(5, 355)

/** [speed] null = send nothing; [askNight] = say that night mode limits the fan. */
data class FanChoice(val speed: Int?, val askNight: Boolean)

private fun fanMax(night: Boolean) = if (night) NIGHT_MAX else 10

/** − or + ([delta]). In Auto the first tap goes to the [last] speed chosen in the app. */
fun fanStep(shown: Level?, last: Int, delta: Int, night: Boolean): FanChoice {
    val from = (shown as? Level.Fixed)?.value ?: return FanChoice(last.coerceAtMost(fanMax(night)), false)
    if (delta > 0 && from >= fanMax(night)) return FanChoice(null, askNight = night)
    val to = (from + delta).coerceIn(1, fanMax(night))
    return FanChoice(to.takeIf { it != from }, false)
}

/** Above the limit it goes to the limit, but never down to it: the purifier can already run faster in night mode. */
fun fanDrag(shown: Level?, wanted: Int, night: Boolean): FanChoice {
    val max = fanMax(night)
    if (wanted <= max) return FanChoice(wanted.coerceAtLeast(1), false)
    return FanChoice(max.takeIf { shown !is Level.Fixed || shown.value < max }, askNight = night)
}

/** − or + (5%). From Auto or off to the [last] target chosen in the app. */
fun humidityStep(shown: Level?, on: Boolean, last: Int, delta: Int): Int =
    if (on && shown is Level.Fixed) (shown.value + 5 * delta).coerceIn(30, 70) else last

/** The first step that is not shorter than what is left. */
fun timerIndex(minutes: Int): Int = TIMER_STEPS.indexOfFirst { it >= minutes }.takeIf { it >= 0 } ?: TIMER_STEPS.lastIndex

/** A sweep from the slider, on its 10° grid; null when it is narrower than the 30° the collector accepts. */
fun customRange(from: Float, to: Float): Oscillation.Range? {
    fun onGrid(v: Float) = (5 + ((v - 5) / 10).roundToInt() * 10).coerceIn(5, 355)
    return Oscillation.Range(onGrid(from), onGrid(to)).takeIf { it.to - it.from >= 30 }
}

/** What the cards say. [timer] null: not known without control (/api/now does not have it). */
data class CardTexts(
    val power: Boolean?,
    val fan: String,
    val night: String,
    val humidifier: String,
    val oscillation: String,
    val timer: String?,
    val airflow: String?,
)

private const val UNKNOWN = "—"

private fun onOff(on: Boolean?) = when (on) { true -> "On"; false -> "Off"; null -> UNKNOWN }
private fun side(front: Boolean?) = when (front) { true -> "Front"; false -> "Back"; null -> null }

fun levelText(l: Level?, unit: String = ""): String = when (l) {
    Level.Auto -> "Auto"
    is Level.Fixed -> "${l.value}$unit"
    null -> UNKNOWN
}

fun oscillationText(o: Oscillation?): String = when (o) {
    null -> UNKNOWN
    Oscillation.Off -> "Off"
    Oscillation.Breeze -> "Breeze"
    is Oscillation.Preset -> "${o.degrees}°"
    HALF -> "180°"
    FULL -> "350°"
    is Oscillation.Range -> if (o.from == o.to) "Facing ${o.from}°" else "${o.from}–${o.to}°"
}

fun timerText(minutes: Int?): String = when {
    minutes == null -> UNKNOWN
    minutes == 0 -> "Off"
    minutes < 60 -> "$minutes min"
    minutes % 60 == 0 -> "${minutes / 60} h"
    else -> "${minutes / 60} h ${minutes % 60} min"
}

private val HM = DateTimeFormatter.ofPattern("HH:mm")

/** When a timer with [minutes] left turns the purifier off, "(23:10)"; null when it is off. */
fun offAt(minutes: Int?, now: ZonedDateTime): String? =
    minutes?.takeIf { it > 0 }?.let { "(${HM.format(now.plusMinutes(it.toLong()))})" }

/** The target the purifier picked in Auto: only /api/now has it, and right after a change to Auto still the manual one. */
fun autoTarget(humidifier: String?, now: NowData?): String? =
    now?.targetHumidityPct?.takeIf { humidifier == "Auto" && now.device.autoHumidity }?.let { "Target: %.0f%%".format(it) }

fun cardTexts(s: ControlState) = CardTexts(
    power = s.power,
    fan = levelText(s.fan),
    night = onOff(s.night),
    humidifier = if (s.humidifier == false) "Off" else levelText(s.humidity, "%"),
    oscillation = oscillationText(s.oscillation),
    timer = timerText(s.timerMinutes),
    airflow = side(s.airflowFront),
)

/** Without control: the same cards from /api/now. */
fun cardTexts(d: NowData): CardTexts = CardTexts(
    power = d.power.equals("ON", ignoreCase = true),
    fan = if (d.fanSpeed.equals("AUTO", ignoreCase = true)) "Auto" else d.fanSpeed.toIntOrNull()?.toString() ?: UNKNOWN,
    night = onOff(d.device.nightMode.takeIf { d.device.nightModeKnown }),
    humidifier = when {
        !d.device.humidifierOn -> "Off"
        d.device.autoHumidity -> "Auto"
        else -> d.targetHumidityPct?.let { "%.0f%%".format(it) } ?: UNKNOWN
    },
    // "off", "breeze", "45°", "custom 120°", "on" (oscillation_label in api.py)
    oscillation = d.device.oscillation?.removePrefix("custom ")?.replaceFirstChar { it.uppercase() } ?: UNKNOWN,
    timer = null,
    airflow = d.device.airflow?.replaceFirstChar { it.uppercase() },
)

enum class LimitsStep { SEND, ADOPT, NONE }

/**
 * Alert limits are the same on all paired phones and in the push notifications. [mine] are this phone's, [agreed] what it and
 * the collector last had in common (null = never), [shared] what the collector has now (empty = nothing).
 * The last change wins. A phone that joins takes the shared ones; the first one sends its own if they were ever changed,
 * so that defaults don't replace limits written by hand in notify_config.json.
 */
fun limitsStep(mine: Map<String, Double>, agreed: Map<String, Double>?, shared: Map<String, Double>): LimitsStep = when {
    mine == shared -> LimitsStep.NONE
    agreed != null && mine != agreed -> LimitsStep.SEND
    shared.isNotEmpty() -> LimitsStep.ADOPT
    agreed != null || mine != AppSettings.DEFAULT_THRESHOLDS -> LimitsStep.SEND
    else -> LimitsStep.NONE
}

/**
 * The sensor above its limit in every one of the last 3 points (10–15 min), the worst one when there are more. Null when the
 * reading is old: the air may be fine by now.
 */
fun ongoingSpike(data: NowData?, history: History, thresholds: Map<String, Double>): Pollutant? {
    if (data == null || data.isStale) return null
    fun over(p: Pollutant) = (p.value ?: 0.0) / (thresholds[p.key] ?: Double.MAX_VALUE)
    return data.pollutants.filter { p ->
        val last = history[p.key].orEmpty().takeLast(3)
        over(p) > 1 && last.size == 3 && last.all { it != null && it > thresholds.getValue(p.key) }
    }.maxByOrNull(::over)
}

/** The manual fan speed to propose Auto for during a spike; null = already Auto, off, or 10, which cleans as fast as it can. */
fun manualFan(s: ControlState?): Int? = (s?.fan as? Level.Fixed)?.value?.takeIf { s.power == true && it < 10 }

fun controlMessage(e: ControlException): String = when (e.problem) {
    ControlProblem.COLLECTOR_AWAY -> "Can't reach the collector. Check that Tailscale is on."
    ControlProblem.NO_TAILSCALE -> "Control works only over Tailscale. Turn it on, and use the collector's Tailscale address in Settings."
    ControlProblem.PURIFIER_AWAY -> "The collector can't reach the purifier right now."
    ControlProblem.NOT_CONFIRMED -> "The purifier didn't confirm the change."
    ControlProblem.NOT_PAIRED -> "This phone is no longer paired."
    ControlProblem.PAIRING_EXPIRED -> "The time ran out."
    ControlProblem.COLLECTOR_TOO_OLD -> "Update the collector to control the purifier."
    ControlProblem.DEMO -> "Demo mode has no purifier to control."
    ControlProblem.FAILED -> "Something went wrong on the collector."
    // The collector says which: the purifier is off or another phone is pairing, how long to wait, the tries left.
    ControlProblem.CANT_PAIR_NOW, ControlProblem.TOO_MANY, ControlProblem.REFUSED ->
        e.message.orEmpty().replaceFirstChar { it.uppercase() }.removeSuffix(".") + "."
}
