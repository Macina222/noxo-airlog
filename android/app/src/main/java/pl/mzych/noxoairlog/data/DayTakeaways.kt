package pl.mzych.noxoairlog.data

import java.time.Instant
import java.time.format.DateTimeFormatter

/* Texts shared by the Reports tab and the Daily report widget, so both always say the same. */

/** Title for a share of time in Good, and the tier whose face goes with it. */
data class DayVerdict(val title: String, val faceTier: String)

/** [noun] is "day", "week" or "month". */
fun dayVerdict(goodPct: Double, noun: String): DayVerdict = when {
    goodPct >= 98 -> DayVerdict("Excellent air", "Good")
    goodPct >= 90 -> DayVerdict("Good $noun", "Moderate")
    goodPct >= 75 -> DayVerdict("Mixed $noun", "Bad")
    else -> DayVerdict("Rough $noun", "Very bad")
}

/** What a takeaway is about (picks its icon and colour). */
enum class TakeawayKind { GOOD, MIXED, PEAK, CLEANEST, MIST, UNDER_LIMITS, ABOVE_LIMITS }

/** [tier] = index in [TIERS], used only by PEAK. */
data class TakeawayLine(val kind: TakeawayKind, val text: String, val tier: Int = 0)

/** "Instant takeaways" of one day. */
fun dayTakeaways(s: DayStats): List<TakeawayLine> = buildList {
    if (s.goodPct >= 98) add(TakeawayLine(TakeawayKind.GOOD, "Good air for ${percent(s.goodPct)} of the day."))
    else add(TakeawayLine(TakeawayKind.MIXED, "Good for ${percent(s.goodPct)} of the day, Moderate or worse during spikes."))
    s.peak?.let { p ->
        add(TakeawayLine(TakeawayKind.PEAK,
            "Peak: ${POLLUTANT_LABELS[p.key]} ${fmtValue(p.key, p.value)} ${POLLUTANT_UNITS[p.key]} (${TIERS[p.tier].first}) at ${hm(p.t)}.", p.tier))
    }
    s.cleanestHour?.let { (v, t) ->
        add(TakeawayLine(TakeawayKind.CLEANEST, "Cleanest hour: PM2.5 %.1f µg/m³ around %s.".format(v, hm(t))))
    }
    s.mistPct?.let { m ->
        val hum = s.avg["humidity_pct"]?.let { ", humidity averaged %.0f%%".format(it) } ?: ""
        add(TakeawayLine(TakeawayKind.MIST, (if (m < 0.5) "The humidifier didn't mist"
            else "Humidifier misted %.0f%% of the time (%.1f h)".format(m, s.mistHours)) + "$hum."))
    }
    val above = s.minutesAbove.filterValues { it >= 1 }
    if (above.isEmpty()) add(TakeawayLine(TakeawayKind.UNDER_LIMITS, "Stayed under all your alert limits."))
    else add(TakeawayLine(TakeawayKind.ABOVE_LIMITS, "Above your limits: " +
        above.entries.joinToString(" · ") { "${POLLUTANT_LABELS[it.key]} ${fmtMinutes(it.value)}" }))
}

/** "92%", but "99.7%": that is not all of it. */
private fun percent(v: Double) = (if (v > 99 && v < 100) "%.1f%%" else "%.0f%%").format(v)

private val HM = DateTimeFormatter.ofPattern("HH:mm")

internal fun hm(t: Long): String = HM.format(Instant.ofEpochSecond(t).atZone(REPORT_ZONE))

internal fun fmtValue(key: String, v: Double): String = when (key) {
    "hcho" -> "%.3f".format(v)
    "voc", "nox" -> "%.1f".format(v)
    else -> "%.0f".format(v)
}
