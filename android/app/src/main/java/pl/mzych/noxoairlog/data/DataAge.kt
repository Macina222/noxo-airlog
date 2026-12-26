package pl.mzych.noxoairlog.data

/** No new reading for this long = the purifier or the logger stopped. Keep in sync with STALE_MIN in collector/notify.py. */
private const val STALE_AFTER_S = 15 * 60

val NowData.isStale: Boolean get() = ageSeconds >= STALE_AFTER_S

/** "45 s", "12 min", "12 h", "3 days". */
fun roughAge(seconds: Int): String = when {
    seconds < 120 -> "${seconds.coerceAtLeast(0)} s"
    seconds < 2 * 3_600 -> "${seconds / 60} min"
    seconds < 48 * 3_600 -> "${seconds / 3_600} h"
    else -> "${seconds / 86_400} days"
}
