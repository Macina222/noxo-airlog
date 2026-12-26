package pl.mzych.noxoairlog.data

import kotlin.math.abs

/*
 * Tank events: the purifier's water alerts (TNKE empty, TNKP tank out) grouped so that flickering
 * warnings count once. Same rules as tank_events() in collector/api.py (used by notify.py's push).
 */

/** Alerts less than this apart are one event. */
const val TANK_MERGE_S = 30 * 60L
private const val QUESTION_EXPIRES_S = 24 * 3600L

/** [end] = last alert → NONE (null while the alert is on); [firstEmpty] = first TNKE (null = only taken out). */
data class TankEvent(val start: Long, val end: Long?, val firstEmpty: Long?)

fun tankEvents(rows: List<Reading>): List<TankEvent> {
    val out = mutableListOf<TankEvent>()
    for (r in rows) {
        val code = r.wacd.trim().uppercase()
        if (code.isEmpty() || code == "NAN") continue
        val last = out.lastOrNull()
        if (code == "NONE") {
            if (last != null && last.end == null) out[out.lastIndex] = last.copy(end = r.t)
            continue
        }
        val merged = last != null && (last.end == null || r.t - last.end < TANK_MERGE_S)
        val ev = if (merged) last!!.copy(end = null) else TankEvent(r.t, null, null)
        val withEmpty = if (code == "TNKE" && ev.firstEmpty == null) ev.copy(firstEmpty = r.t) else ev
        if (merged) out[out.lastIndex] = withEmpty else out += withEmpty
    }
    return out
}

/** When the tank was refilled: every event's end, unless answered "No, just checking". */
fun tankRefills(rows: List<Reading>, notes: TankNotes): List<Long> =
    tankEvents(rows).mapNotNull { it.end }.filter { r -> notes.checks.none { abs(it - r) <= TANK_MERGE_S } }

/** The question to show after a refresh: [notes] null = answers unknown (collector unreachable) → keep [previous]. */
fun nextTankQuestion(previous: TankEvent?, rows: List<Reading>, notes: TankNotes?, now: Long): TankEvent? =
    if (notes == null) previous else pendingTankQuestion(rows, notes, now)

/**
 * The event the State tab should ask "Water tank filled?" about: the tank was taken out (not empty),
 * is back in now, less than 24 h ago, and no refill / check note is near its end. Unanswered = a refill.
 */
fun pendingTankQuestion(rows: List<Reading>, notes: TankNotes, now: Long): TankEvent? {
    val ev = tankEvents(rows).lastOrNull() ?: return null
    val end = ev.end ?: return null
    if (ev.firstEmpty != null || rows.last().wacd.trim().uppercase() != "NONE") return null
    if (now - end >= QUESTION_EXPIRES_S) return null
    if ((notes.refills + notes.checks).any { abs(it - end) <= TANK_MERGE_S }) return null
    return ev
}
