package pl.mzych.noxoairlog.data

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The stretch of time the Charts tab shows, epoch seconds, both ends included. */
data class ChartWindow(val start: Long, val end: Long)

/** The last [hours] up to the [newest] reading. */
fun lastHours(hours: Int, newest: Long) = ChartWindow(newest - hours * 3600L + 1, newest)

/** Whole local days [from]..[to]; a range reaching today ends at the [newest] reading, so the chart has no empty tail. */
fun dayWindow(from: LocalDate, to: LocalDate, newest: Long, zone: ZoneId): ChartWindow {
    val start = from.atStartOfDay(zone).toEpochSecond()
    val end = to.plusDays(1).atStartOfDay(zone).toEpochSecond() - 1
    return ChartWindow(start, if (newest > start) minOf(end, newest) else end)
}

/** The readings inside [w], as a view: rows are built only when read, so a long range costs no memory. */
fun List<Reading>.inWindow(w: ChartWindow): List<Reading> {
    val first = firstAtOrAfter(w.start)
    val last = lastAtOrBefore(w.end)
    return if (first < 0 || last < first) emptyList() else subList(first, last + 1)
}

private val DAY_MONTH = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
private val DAY_MONTH_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** "14 Dec 2026", "1–14 Dec 2026", "28 Nov – 3 Dec 2026" or "30 Dec 2026 – 2 Jan 2027". */
fun dayRangeText(from: LocalDate, to: LocalDate): String = when {
    from == to -> DAY_MONTH_YEAR.format(to)
    from.year != to.year -> "${DAY_MONTH_YEAR.format(from)} – ${DAY_MONTH_YEAR.format(to)}"
    from.month != to.month -> "${DAY_MONTH.format(from)} – ${DAY_MONTH_YEAR.format(to)}"
    else -> "${from.dayOfMonth}–${DAY_MONTH_YEAR.format(to)}"
}
