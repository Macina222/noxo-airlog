package pl.mzych.noxoairlog.data

/**
 * Pollution spikes for the Charts timeline: per-sensor episodes (above the user's limit) merged into
 * events when they overlap in time, each later given one suspected cause.
 */
val SPIKE_KEYS = listOf("pm25", "pm10", "voc", "nox", "hcho")

/** Overlapping per-sensor spikes. [lead] = member with the highest peak ÷ limit; members start with it. */
data class SpikeEvent(
    val members: List<Episode>,
    val lead: Episode,
    val start: Long,
    val end: Long,
    val ongoing: Boolean,
) {
    /** One episode per sensor (its highest-ratio one), lead first — for display. */
    val sensors: List<Episode> get() = members.distinctBy { it.key }
}

/** Merges episodes that overlap or are at most [toleranceS] apart. Newest first. */
fun groupSpikes(episodes: List<Episode>, thresholds: Map<String, Double>, toleranceS: Long = 300): List<SpikeEvent> {
    fun ratio(e: Episode) = e.peak / (thresholds[e.key] ?: 1.0)
    val groups = mutableListOf<MutableList<Episode>>()
    var groupEnd = Long.MIN_VALUE
    for (ep in episodes.sortedBy { it.start }) {
        if (groups.isNotEmpty() && ep.start <= groupEnd + toleranceS) {
            groups.last() += ep
            groupEnd = maxOf(groupEnd, ep.end)
        } else {
            groups += mutableListOf(ep)
            groupEnd = ep.end
        }
    }
    return groups.map { g ->
        val members = g.sortedByDescending(::ratio)
        SpikeEvent(members, members.first(), g.minOf { it.start }, g.maxOf { it.end }, g.any { it.ongoing })
    }.sortedByDescending { it.start }
}

// --- Suspected cause --------------------------------------------------------------------------

/** A note from the dashboard or the phone (/api/events): when and which note type. */
data class UserNote(val t: Long, val type: String)

enum class CauseKind { NOTE, COOKING, CLEANING, WINDOW, CHEMICAL, UNKNOWN }

/** Note types that can explain a spike, in picker order; same list as PHONE_EVENT_TYPES in collector/api.py. */
private val NOTE_LABELS = linkedMapOf(
    "cooking" to "Cooking",
    "cleaning" to "Cleaning / vacuuming",
    "window" to "Window opened",
    "spray" to "Spray / cosmetics / chemicals",
    "candles" to "Candles / incense",
    "smoking" to "Smoking",
    "shower" to "Showering",
    "pets" to "Animals",
    "other" to "Other",
)

val NOTE_CAUSES: List<String> = NOTE_LABELS.keys.toList()

fun noteLabel(type: String?): String = NOTE_LABELS[type] ?: "Other"

data class SpikeCause(val kind: CauseKind, val noteType: String? = null) {
    val text: String
        get() = when (kind) {
            CauseKind.NOTE -> "You noted: ${noteLabel(noteType)}"
            CauseKind.COOKING -> "Likely cooking"
            CauseKind.CLEANING -> "Likely cleaning / dust"
            CauseKind.WINDOW -> "Likely an open window"
            CauseKind.CHEMICAL -> "Likely spray / cosmetics / chemicals"
            CauseKind.UNKNOWN -> "Cause unknown"
        }
}

/** The note type "Confirm" stores for a guessed cause; null when there is nothing to confirm. */
fun SpikeCause.confirmType(): String? = when (kind) {
    CauseKind.COOKING -> "cooking"
    CauseKind.CLEANING -> "cleaning"
    CauseKind.WINDOW -> "window"
    CauseKind.CHEMICAL -> "spray"
    CauseKind.NOTE, CauseKind.UNKNOWN -> null
}

/** The collector takes notes up to 7 days old; 10 min spare for the request. */
fun canNote(e: SpikeEvent, nowT: Long): Boolean = e.start >= nowT - 7 * 86400 + 600

private const val NOTE_BEFORE_S = 30 * 60L
private const val OVERLAP_TOLERANCE_S = 5 * 60L

/**
 * First match wins: the user's own note (30 min before the start … the lead peak; the latest, and of equal
 * times the last sent, so a changed note replaces the earlier one), then an overlapping
 * inferred activity (cooking → cleaning → window), then a VOC-only burst (only with a VOC member).
 */
fun assignCause(e: SpikeEvent, activities: List<Activity>, notes: List<UserNote>): SpikeCause {
    notes.sortedBy { it.t }   // stable: notes of equal time keep the order they were sent in
        .lastOrNull { it.type in NOTE_LABELS && it.t in (e.start - NOTE_BEFORE_S)..e.lead.peakT }
        ?.let { return SpikeCause(CauseKind.NOTE, it.type) }

    fun overlaps(kind: ActivityKind) = activities.any {
        it.kind == kind && it.start <= e.end + OVERLAP_TOLERANCE_S && it.end >= e.start - OVERLAP_TOLERANCE_S
    }
    return when {
        overlaps(ActivityKind.COOKING) -> SpikeCause(CauseKind.COOKING)
        overlaps(ActivityKind.CLEANING) -> SpikeCause(CauseKind.CLEANING)
        overlaps(ActivityKind.WINDOW) -> SpikeCause(CauseKind.WINDOW)
        e.members.any { it.key == "voc" } && overlaps(ActivityKind.VOC_ONLY) -> SpikeCause(CauseKind.CHEMICAL)
        else -> SpikeCause(CauseKind.UNKNOWN)
    }
}

data class CausedSpike(val event: SpikeEvent, val cause: SpikeCause)

private const val ACTIVITY_WARMUP_S = 2 * 3600L

/**
 * Events overlapping [fromT] … [toT] (default: now), newest first, each with its cause. Pass the whole history: a spike
 * already running at [fromT] is then seen from its real start (spike detection is a cheap single pass);
 * the costlier activity detectors only get the rows from 2 h before the earliest listed event.
 */
fun spikeTimeline(rows: List<Reading>, thresholds: Map<String, Double>, notes: List<UserNote>, fromT: Long,
                  toT: Long = Long.MAX_VALUE): List<CausedSpike> {
    val events = groupSpikes(findEpisodes(rows, thresholds, SPIKE_KEYS), thresholds).filter { it.end >= fromT && it.start <= toT }
    if (events.isEmpty()) return emptyList()
    val from = events.minOf { it.start } - ACTIVITY_WARMUP_S
    val to = if (toT == Long.MAX_VALUE) toT else events.maxOf { it.end } + ACTIVITY_WARMUP_S
    val activities = detectActivities(rows.between(from, to))
    return events.map { CausedSpike(it, assignCause(it, activities, notes)) }
}

// --- Ongoing or past -------------------------------------------------------------------------

enum class SpikeStatus { ONGOING, PAST, NO_DATA }

/** Older than this, the newest reading can't tell whether a spike is still going. */
private const val FRESH_DATA_S = 10 * 60L

/** Ongoing only while the data is fresh; an "ongoing" spike in stale data is NO_DATA (unknown). */
fun spikeStatus(e: SpikeEvent, newestT: Long, nowT: Long): SpikeStatus = when {
    !e.ongoing -> SpikeStatus.PAST
    nowT - newestT <= FRESH_DATA_S -> SpikeStatus.ONGOING
    else -> SpikeStatus.NO_DATA
}
