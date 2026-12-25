package pl.mzych.noxoairlog

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Sanitizer
import androidx.compose.material.icons.rounded.Shower
import androidx.compose.material.icons.rounded.SmokingRooms
import androidx.compose.material.icons.rounded.Window
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import pl.mzych.noxoairlog.data.NOTE_CAUSES
import pl.mzych.noxoairlog.data.canNote
import pl.mzych.noxoairlog.data.confirmType
import pl.mzych.noxoairlog.data.noteLabel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import pl.mzych.noxoairlog.data.CauseKind
import pl.mzych.noxoairlog.data.CausedSpike
import pl.mzych.noxoairlog.data.SpikeStatus
import pl.mzych.noxoairlog.data.spikeStatus
import pl.mzych.noxoairlog.data.POLLUTANT_LABELS
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.fmtMinutes
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Sensor colours of the dashboard's timeline (POLLUTANT_COLORS in app.py). */
internal val SENSOR_COLORS = mapOf(
    "pm25" to "#38BDF8", "pm10" to "#818CF8", "voc" to "#F59E0B", "nox" to "#F43F5E", "hcho" to "#10B981",
)

private const val FIRST_ROWS = 10
private val HM = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
private val DAY_HM = DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.ENGLISH)

/** "Spikes · 24 h": pollution events in the range, newest first, each with its suspected cause. */
@Composable
internal fun SpikesCard(
    items: List<CausedSpike>,
    rangeLabel: String,
    selected: CausedSpike?,
    newestT: Long,
    onSelect: (CausedSpike) -> Unit,
    emptyText: String = "No spikes in the last $rangeLabel ✓",
    notesEnabled: Boolean = false,   // false: no note buttons (demo, Learn more)
    onNote: suspend (CausedSpike, String) -> String? = { _, _ -> null },
) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CardHeader(Icons.Rounded.Bolt, "Spikes · $rangeLabel", Modifier.weight(1f))
                if (items.isNotEmpty()) {
                    Text("${items.size}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (items.isEmpty()) {
                Text(emptyText, style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            val shown = if (showAll) items else items.take(FIRST_ROWS)
            shown.forEachIndexed { i, s ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                val nowT = System.currentTimeMillis() / 1000
                val status = spikeStatus(s.event, newestT, nowT)
                SpikeRow(s, status, selected = selected?.event == s.event, onClick = { onSelect(s) },
                    canNote = notesEnabled && canNote(s.event, nowT), onNote = onNote)
            }
            if (items.size > FIRST_ROWS) {
                TextButton(onClick = { showAll = !showAll }) {
                    Text(if (showAll) "Show less" else "Show all (${items.size})")
                }
            }
        }
    }
}

@Composable
private fun SpikeRow(
    s: CausedSpike,
    status: SpikeStatus,
    selected: Boolean,
    onClick: () -> Unit,
    canNote: Boolean,
    onNote: suspend (CausedSpike, String) -> String?,
) {
    val e = s.event
    val scheme = MaterialTheme.colorScheme
    val rowBg = when {
        selected -> scheme.secondaryContainer
        status == SpikeStatus.ONGOING -> scheme.errorContainer.copy(alpha = 0.45f)
        else -> scheme.surfaceContainer
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(rowBg, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            e.sensors.forEach { m ->
                Spacer(Modifier.size(10.dp).background(hexColor(SENSOR_COLORS[m.key] ?: "#94A3B8"), CircleShape))
                Spacer(Modifier.width(3.dp))
            }
            Spacer(Modifier.width(5.dp))
            val single = e.sensors.size == 1
            Text(
                e.sensors.joinToString(" · ") { m ->
                    "${POLLUTANT_LABELS[m.key] ?: m.key} ${formatPeak(m.key, m.peak)}" +
                        if (single) " ${CHART_METRICS.first { it.key == m.key }.unit}" else ""
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 8.dp)) {
                Text(peakTime(e.lead.peakT), style = MaterialTheme.typography.labelLarge)
                StatusPill(status, fmtMinutes(((e.end - e.start) / 60 + 1).toDouble()))
            }
        }
        val (icon, tint) = causeIcon(s.cause.kind, s.cause.noteType)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = tint(), modifier = Modifier.size(18.dp))
            Text(
                s.cause.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (s.cause.kind == CauseKind.UNKNOWN) scheme.onSurfaceVariant else scheme.onSurface,
                fontWeight = if (s.cause.kind == CauseKind.NOTE) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        if (selected && canNote) NoteActions(s, onNote)
    }
}

/** Under the selected spike: confirm the guess / pick another cause (sheet). Posting disables the buttons. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteActions(s: CausedSpike, onNote: suspend (CausedSpike, String) -> String?) {
    val scope = rememberCoroutineScope()
    var posting by remember(s.event) { mutableStateOf(false) }
    var problem by remember(s.event) { mutableStateOf<String?>(null) }
    var picking by remember(s.event) { mutableStateOf(false) }
    fun send(type: String) {
        posting = true
        scope.launch {
            problem = onNote(s, type)
            posting = false
        }
    }
    val confirm = s.cause.confirmType()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
        if (confirm != null) {
            // Filled: a tonal button would vanish into the selected row (both secondaryContainer).
            Button(onClick = { send(confirm) }, enabled = !posting) {
                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("Confirm", modifier = Modifier.padding(start = 6.dp))
            }
        }
        OutlinedButton(onClick = { picking = true }, enabled = !posting) {
            Text(when {
                confirm != null -> "Something else"
                s.cause.kind == CauseKind.NOTE -> "Change"
                else -> "Add cause"
            })
        }
    }
    problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
    if (picking) {
        ModalBottomSheet(onDismissRequest = { picking = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
                Text("What caused this spike?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                NOTE_CAUSES.forEach { type ->
                    val current = s.cause.kind == CauseKind.NOTE && s.cause.noteType == type
                    ListItem(
                        headlineContent = { Text(noteLabel(type)) },
                        leadingContent = { Icon(noteIcon(type), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                        trailingContent = if (current) {
                            { Icon(Icons.Rounded.Check, contentDescription = "Current") }
                        } else null,
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier.clickable { picking = false; send(type) }.padding(horizontal = 8.dp),
                    )
                }
            }
        }
    }
}

/** Icon of each note type (NOTE_CAUSES); unknown types → "Other". */
private fun noteIcon(type: String?): ImageVector = when (type) {
    "cooking" -> Icons.Rounded.Restaurant
    "cleaning" -> Icons.Rounded.CleaningServices
    "window" -> Icons.Rounded.Window
    "spray" -> Icons.Rounded.Sanitizer
    "candles" -> Icons.Rounded.LocalFireDepartment
    "smoking" -> Icons.Rounded.SmokingRooms
    "shower" -> Icons.Rounded.Shower
    "pets" -> Icons.Rounded.Pets
    else -> Icons.Rounded.MoreHoriz
}

private fun causeIcon(kind: CauseKind, noteType: String?): Pair<ImageVector, @Composable () -> androidx.compose.ui.graphics.Color> = when (kind) {
    CauseKind.NOTE -> noteIcon(noteType) to { MaterialTheme.colorScheme.primary }
    CauseKind.COOKING -> Icons.Rounded.Restaurant to { MaterialTheme.colorScheme.tertiary }
    CauseKind.CLEANING -> Icons.Rounded.CleaningServices to { MaterialTheme.colorScheme.tertiary }
    CauseKind.WINDOW -> Icons.Rounded.Window to { MaterialTheme.colorScheme.tertiary }
    CauseKind.CHEMICAL -> Icons.Rounded.Sanitizer to { MaterialTheme.colorScheme.tertiary }
    CauseKind.UNKNOWN -> Icons.AutoMirrored.Rounded.HelpOutline to { MaterialTheme.colorScheme.outline }
}

/** Peak value with the chart's decimals for that sensor. */
internal fun formatPeak(key: String, v: Double): String =
    "%.${CHART_METRICS.firstOrNull { it.key == key }?.decimals ?: 1}f".format(v)

private fun peakTime(t: Long): String {
    val z = Instant.ofEpochSecond(t).atZone(REPORT_ZONE)
    return if (z.toLocalDate() == LocalDate.now(REPORT_ZONE)) HM.format(z) else DAY_HM.format(z)
}

/** "● Ongoing · 25 min" (red, pulsing dot) / "Past · 45 min" (grey) / "No new data" (grey). */
@Composable
private fun StatusPill(status: SpikeStatus, duration: String) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (status) {
        SpikeStatus.ONGOING -> scheme.error to scheme.onError
        else -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 4.dp).background(bg, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        if (status == SpikeStatus.ONGOING) {
            val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
                initialValue = 1f, targetValue = 0.3f,
                animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dot",
            )
            Spacer(Modifier.size(7.dp).alpha(pulse).background(fg, CircleShape))
            Spacer(Modifier.width(5.dp))
        }
        Text(
            when (status) {
                SpikeStatus.ONGOING -> "Ongoing · $duration"
                SpikeStatus.PAST -> "Past · $duration"
                SpikeStatus.NO_DATA -> "No new data"
            },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = fg,
        )
    }
}
