package pl.mzych.noxoairlog.data

/** What a Quick look line is about (picks its icon). */
enum class WarningKind { WATER, FILTER, DEEP_CLEAN, AUTO }

/** One Quick look line. [hard] = the purifier can't keep working properly until you act. */
data class Warning(val kind: WarningKind, val hard: Boolean, val text: String)

/** Auto mode off at least this long → a soft warning. */
const val AUTO_OFF_WARN_HOURS = 12.0

/** Warnings for the State tab's Quick look, hard ones first. Empty → all good. */
fun quickLook(now: NowData?, m: Maintenance?): List<Warning> {
    val d = now?.device ?: return emptyList()
    val out = mutableListOf<Warning>()
    when (d.waterAlertCode.uppercase()) {
        "TNKE" -> out += Warning(WarningKind.WATER, true, "Water tank is empty — refill it")
        "TNKP" -> out += Warning(WarningKind.WATER, true, "Water tank is out — put it back")
        else -> if (m?.water?.dueSoon == true) out += Warning(WarningKind.WATER, false, "Water running low · ${m.water.headline}")
    }
    val filter = now.filterPct
    if (filter != null && filter <= 0.0) out += Warning(WarningKind.FILTER, true, "Filter used up — replace it")
    else if (m?.filter?.dueSoon == true) out += Warning(WarningKind.FILTER, false, "Filter running low · ${m.filter.headline}")
    val clean = d.deepCleanHoursLeft
    if (!d.deepCleanActive && clean != null && clean <= 0.0) out += Warning(WarningKind.DEEP_CLEAN, true, "Deep clean needed — run it now")
    else if (!d.deepCleanActive && m?.deepClean?.dueSoon == true) out += Warning(WarningKind.DEEP_CLEAN, false, "Deep clean soon · ${m.deepClean.headline}")
    val off = d.autoOffHours
    if (now.power.uppercase() == "ON" && off != null && off >= AUTO_OFF_WARN_HOURS)
        out += Warning(WarningKind.AUTO, false, "Auto mode off for ${off.toInt()} h")
    return out.sortedByDescending { it.hard }
}
