package pl.mzych.noxoairlog.data

import java.time.Instant
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/* Where the labels on a chart's axes go. */

/** Round values (steps of 1, 2 or 5) between [lo] and [hi], at most 6. Labels with [decimals] places are never the same twice. */
fun valueTicks(lo: Double, hi: Double, decimals: Int): List<Double> {
    val raw = maxOf((hi - lo) / 5, 10.0.pow(-decimals))
    val mag = 10.0.pow(floor(log10(raw) + 1e-9))
    val step = mag * listOf(1, 2, 5, 10).first { it * mag >= raw * (1 - 1e-9) }
    return (ceil(lo / step - 1e-6).toLong()..floor(hi / step + 1e-6).toLong()).map { it * step }
}

/** Times on the time axis, epoch s. [wholeDays] = each is a midnight, so its label is a day. */
data class TimeTicks(val times: List<Long>, val wholeDays: Boolean)

/** Full hours up to 2 days, midnights above. */
fun timeTicks(start: Long, end: Long, zone: ZoneId): TimeTicks {
    val hours = (end - start) / 3600.0
    val from = Instant.ofEpochSecond(start).atZone(zone).toLocalDate()
    val to = Instant.ofEpochSecond(end).atZone(zone).toLocalDate()
    val days = generateSequence(from) { it.plusDays(1) }.takeWhile { it <= to }
    val hourStep = listOf(1, 2, 3, 6, 12).firstOrNull { hours / it <= 4 }
    val times = if (hourStep != null) days.flatMap { d -> (0 until 24 step hourStep).map { d.atTime(it, 0) } }
    else {
        val every = if (hours <= 8 * 24) 1 else ceil(hours / 24 / 5).toInt()
        days.filter { it.toEpochDay() % every == 0L }.map { it.atStartOfDay() }
    }
    return TimeTicks(times.map { it.atZone(zone).toEpochSecond() }.filter { it in start..end }.distinct().toList(), hourStep == null)
}
