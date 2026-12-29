package pl.mzych.noxoairlog.data

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** No new reading for this long = the purifier or the logger stopped. Keep in sync with STALE_MIN in collector/notify.py. */
private const val STALE_AFTER_S = 15 * 60

val NowData.isStale: Boolean get() = ageSeconds >= STALE_AFTER_S

/** "16:39" for a reading from [today], otherwise "28 Dec 2026, 16:39" as the collector writes it. */
fun NowData.readAt(today: LocalDate): String =
    updatedAt.removePrefix(DateTimeFormatter.ofPattern("dd MMM yyyy, ", Locale.ENGLISH).format(today))

/** "45 s", "12 min", "12 h", "3 days". */
fun roughAge(seconds: Int): String = when {
    seconds < 120 -> "${seconds.coerceAtLeast(0)} s"
    seconds < 2 * 3_600 -> "${seconds / 60} min"
    seconds < 48 * 3_600 -> "${seconds / 3_600} h"
    else -> "${seconds / 86_400} days"
}
