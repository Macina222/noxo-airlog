package pl.mzych.noxoairlog

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.HdrAuto
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.HowKind
import pl.mzych.noxoairlog.data.HowLine
import pl.mzych.noxoairlog.data.MaintenanceInfo
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.TankEvent
import pl.mzych.noxoairlog.data.Warning
import pl.mzych.noxoairlog.data.WarningKind
import pl.mzych.noxoairlog.data.isStale
import pl.mzych.noxoairlog.data.quickLook

/** Airflow of the PH2 per fan speed, m³/h (same table as DYSON_PH2_FLOW_M3H in app.py). */
private val FLOW_M3H = mapOf(
    1 to 45.0, 2 to 70.0, 3 to 100.0, 4 to 135.0, 5 to 175.0,
    6 to 215.0, 7 to 255.0, 8 to 290.0, 9 to 325.0, 10 to 360.0,
)


/**
 * The State tab: what the purifier is set to right now, with controls on a paired phone ([ControlModel]), plus
 * filter / water / deep-clean status. Uses the same cached [NowModel] as the Now tab.
 */
@Composable
fun StateScreen(
    model: NowModel,
    controls: ControlModel,
    visible: Boolean,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
) {
    RefreshControls(controls, visible, model.retryCount)
    var pairing by rememberSaveable { mutableStateOf(false) }
    if (pairing) PairSheet(controls, onClose = { pairing = false })
    // Not in Schedules: the list goes away when a refresh fails, and what was typed would go with it.
    var schedule by rememberSaveable(stateSaver = DRAFT) { mutableStateOf(null) }
    schedule?.let { ScheduleSheet(it, controls, onChange = { new -> schedule = new }, onClose = { schedule = null }) }
    val data = model.data
    val error = model.error
    if (data == null && error != null) {
        ErrorMessage(message = error, onRetry = model::retry, onOpenSettings = onOpenSettings, modifier = modifier)
        return
    }

    RefreshBox(isRefreshing = model.refreshing, onRefresh = model::refresh, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ScreenTitle("Purifier state")
            DataAgeHeader(data, model.live, error)
            if (controls.showPairCard) PairCard(controls, onPair = { pairing = true })
            model.tankQuestion?.let { TankQuestionCard(it, model::answerTank) }
            if (data != null) {
                val warnings = quickLook(data, model.maintenance)
                // Old readings can't say "All good".
                if (warnings.isNotEmpty() || model.live && !data.isStale) QuickLookPill(warnings)
            }

            SectionTitle("Settings")
            // One open card at a time on the whole tab, like on Now.
            var open by rememberSaveable { mutableStateOf<String?>(null) }
            fun toggle(k: String) { open = if (open == k) null else k }
            // Without the collector the header already says what to do.
            if (error == null) controls.away?.let { Problem(it) }
            PowerPill(data, controls)
            ControlCards(data, controls, open, ::toggle)

            controls.schedules?.let {
                SectionTitle("Schedules")
                Schedules(it, controls, onOpen = { s -> schedule = s })
            }

            SectionTitle("Maintenance")
            // Same predictions as the dashboard (data/Predictions.kt), computed from the local history.
            val m = model.maintenance
            // Tap a card to see where its numbers come from.
            MaintenanceCard(Icons.Rounded.FilterAlt, "HEPA + Carbon + De-NOx filter", m?.let { it.filter ?: NOT_LOGGED },
                expanded = open == "filter", onToggle = { toggle("filter") })
            MaintenanceCard(Icons.Rounded.WaterDrop, "Water tank", m?.water,
                expanded = open == "water", onToggle = { toggle("water") })
            MaintenanceCard(Icons.Rounded.CleaningServices, "Deep clean cycle", m?.deepClean,
                expanded = open == "clean", onToggle = { toggle("clean") })
            BottomBarSpacer()
        }
    }
}

/** "Water tank filled?" after the tank was taken out and put back (answer stored on the collector). */
@Composable
private fun TankQuestionCard(event: TankEvent, onAnswer: suspend (filled: Boolean) -> String?) {
    val scope = rememberCoroutineScope()
    var posting by remember(event) { mutableStateOf(false) }
    var problem by remember(event) { mutableStateOf<String?>(null) }
    fun answer(filled: Boolean) {
        posting = true
        scope.launch {
            problem = onAnswer(filled)
            posting = false
        }
    }
    val c = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(24.dp), color = c.secondaryContainer, modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.WaterDrop, contentDescription = null, tint = c.onSecondaryContainer)
                Text("Water tank filled?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            Text("The tank was out ${HM.format(Instant.ofEpochSecond(event.start).atZone(REPORT_ZONE))}–" +
                "${HM.format(Instant.ofEpochSecond(event.end ?: event.start).atZone(REPORT_ZONE))}.",
                style = MaterialTheme.typography.bodyMedium)
            problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = c.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { answer(true) }, enabled = !posting, modifier = Modifier.weight(1f)) { Text("Yes, new full tank") }
                OutlinedButton(onClick = { answer(false) }, enabled = !posting, modifier = Modifier.weight(1f)) { Text("No, just checking") }
            }
        }
    }
}

private val HM = DateTimeFormatter.ofPattern("HH:mm")

/** Small summary on top of State: "All good", or one line per warning (hard = red, soft = amber-ish tertiary). */
@Composable
private fun QuickLookPill(warnings: List<Warning>) {
    val hard = warnings.any { it.hard }
    val c = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = when {
            hard -> c.errorContainer
            warnings.isNotEmpty() -> c.tertiaryContainer
            else -> c.surfaceContainerHigh
        },
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (warnings.isEmpty()) {
                QuickLookLine(Icons.Rounded.CheckCircle, "Quick look · All good", c.primary)
            } else {
                Text("Quick look", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                warnings.forEach {
                    QuickLookLine(
                        icon = if (it.hard) Icons.Rounded.Error else when (it.kind) {
                            WarningKind.WATER -> Icons.Rounded.WaterDrop
                            WarningKind.FILTER -> Icons.Rounded.FilterAlt
                            WarningKind.DEEP_CLEAN -> Icons.Rounded.CleaningServices
                            WarningKind.AUTO -> Icons.Rounded.HdrAuto
                        },
                        text = it.text,
                        tint = if (it.hard) c.error else c.onTertiaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickLookLine(icon: ImageVector, text: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Air changes per hour from fan speed and room volume (port of estimate_ach in app.py). */
internal fun estimateAch(power: String, fan: String, night: Boolean): Pair<String, String> {
    if (!power.equals("ON", ignoreCase = true)) return "0.0 ACH" to "Purifier standby (OFF)"
    val vol = AppSettings.roomVolumeM3   // from Settings
    if (fan.equals("AUTO", ignoreCase = true)) {
        val maxSpeed = if (night) 4 else 10
        val lo = FLOW_M3H.getValue(1) / vol
        val hi = FLOW_M3H.getValue(maxSpeed) / vol
        val mode = if (night) "AUTO · Night (max 4)" else "AUTO speed"
        return "%.1f–%.1f ACH".format(lo, hi) to "$mode · %.0f m³ room".format(vol)
    }
    val speed = fan.toIntOrNull()?.coerceIn(1, 10) ?: return "—" to "Speed unknown"
    val flow = FLOW_M3H.getValue(speed)
    val ach = flow / vol
    return "%.1f ACH".format(ach) to "%.0f m³/h · ~%.0f min/exchange".format(flow, 60.0 / ach)
}

/** Wide card: wavy progress ring on the left, title / headline / detail on the right. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RingCard(
    icon: ImageVector,
    title: String,
    progress: Float?,          // 0..1; null → still loading
    ringText: String,
    ringSub: String?,
    color: Color,
    headline: String,
    detail: String,
    how: List<HowLine> = emptyList(),
    expanded: Boolean = false,
    onToggle: () -> Unit = {},
) {
    val motion = MaterialTheme.motionScheme
    val canOpen = progress != null && how.isNotEmpty()
    Card(
        onClick = { if (canOpen) onToggle() },
        modifier = Modifier.fillMaxWidth().animateContentSize(motion.defaultSpatialSpec()),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
      Column(Modifier.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) {
                if (progress == null) {
                    ShimmerBox(Modifier.size(68.dp), RoundedCornerShape(50))
                } else {
                    CircularWavyProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        color = color,
                        modifier = Modifier.size(76.dp),
                    )
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(ringText, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        if (ringSub != null) {
                            Text(ringSub, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 6.dp))
                }
                if (progress == null) {
                    ShimmerBox(Modifier.padding(top = 8.dp, bottom = 6.dp).width(140.dp).height(20.dp))
                    ShimmerBox(Modifier.width(180.dp).height(12.dp))
                } else {
                    Text(headline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 4.dp))
                    Text(detail, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (canOpen) ExpandArrow(expanded)
        }
        // "How is this worked out?" — where the data comes from and the calculation with its numbers.
        AnimatedVisibility(
            visible = expanded && canOpen,
            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
            exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
        ) {
            Column(Modifier.padding(top = 12.dp)) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                how.forEach { line ->
                    DetailRow(
                        when (line.kind) {
                            HowKind.SOURCE -> Icons.Rounded.Sensors
                            HowKind.METHOD -> Icons.Rounded.Calculate
                            HowKind.NUMBERS -> Icons.Rounded.Functions
                            HowKind.NOTE -> Icons.Rounded.Info
                        },
                        line.text,
                    )
                }
            }
        }
      }
    }
}

private val NOT_LOGGED = MaintenanceInfo("", 0f, "—", null, "#94A3B8", "Not logged", "")

/** One maintenance prediction as a ring card; [info] == null → still loading (shimmer). */
@Composable
private fun MaintenanceCard(
    icon: ImageVector,
    loadingTitle: String,
    info: MaintenanceInfo?,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    RingCard(
        icon = icon,
        title = info?.title?.ifEmpty { loadingTitle } ?: loadingTitle,
        progress = info?.progress,
        ringText = info?.ringMain.orEmpty(),
        ringSub = info?.ringSub,
        color = info?.let { hexColor(it.colorHex) } ?: MaterialTheme.colorScheme.outline,
        headline = info?.headline.orEmpty(),
        detail = info?.detail.orEmpty(),
        how = info?.how.orEmpty(),
        expanded = expanded,
        onToggle = onToggle,
    )
}
