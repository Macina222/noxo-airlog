package pl.mzych.noxoairlog

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.ControlProblem
import pl.mzych.noxoairlog.data.PushGroup
import pl.mzych.noxoairlog.data.PushRule
import pl.mzych.noxoairlog.data.controlMessage
import pl.mzych.noxoairlog.data.summary

/** Settings → Notifications: a summary; the switches are on [NotificationsScreen]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NotificationsCard(model: ControlModel, onManage: () -> Unit, onSetUp: () -> Unit) {
    val info = model.info
    val settings = model.notifications
    if (AppSettings.demoMode || !AppSettings.collectorSet || info?.supported == false && !info.paired) return

    SettingsCard(Icons.Rounded.Notifications, "Notifications", "Push notifications from your collector, in the ntfy app.") {
        when {
            model.problem?.problem == ControlProblem.COLLECTOR_TOO_OLD || info?.paired == true && settings == null ->
                Text("Update the collector to manage notifications here.", style = MaterialTheme.typography.bodyMedium)
            info?.paired == false ->
                Text("Pair this phone (Control, below) to manage notifications here.", style = MaterialTheme.typography.bodyMedium)
            settings?.topicSet == false -> FilledTonalButton(onClick = onSetUp) { Text("Set up notifications") }
            settings != null -> {
                Text(settings.summary(), style = MaterialTheme.typography.bodyMedium)
                FilledTonalButton(onClick = onManage) { Text("Manage notifications") }
            }
            else -> model.problem?.let { Problem(controlMessage(it)) } ?: LoadingIndicator(Modifier.size(32.dp))
        }
    }
}

private val PushGroup.icon: ImageVector get() = when (this) {
    PushGroup.AIR -> Icons.Rounded.Home
    PushGroup.PURIFIER -> Icons.Rounded.Air
    PushGroup.OUTSIDE -> Icons.Rounded.Cloud
    PushGroup.COLLECTOR -> Icons.Rounded.Router
}

/** Full page over Settings. Changes save at once, on the collector. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NotificationsScreen(model: ControlModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val settings = model.notifications
    RefreshControls(model, visible = true, retryCount = 0)
    // Removed from the paired phones meanwhile. Without info it is only not known yet, e.g. after a rotation.
    val gone = model.info != null && settings == null
    LaunchedEffect(gone) { if (gone) onBack() }
    Surface(modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                ScreenTitle("Manage notifications", Modifier.padding(start = 4.dp))
            }
            if (settings == null) {
                Box(Modifier.padding(16.dp)) {
                    model.problem?.let { Problem(controlMessage(it)) } ?: LoadingIndicator(Modifier.size(32.dp))
                }
                return@Column
            }
            val online = model.info != null
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Note("Shared by all paired phones. Changes work within about 2 minutes.")
                (if (online) model.notificationsError else model.problem?.let(::controlMessage))?.let { Problem(it) }

                SettingsCard(Icons.Rounded.Bedtime, "Quiet hours") {
                    SwitchRow("Hold notifications", null, settings.quiet, { on -> model.changeNotifications { it.copy(quiet = on) } }, online)
                    if (settings.quiet) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HourButton("From", settings.from, settings.to, online) { h -> model.changeNotifications { it.copy(from = h) } }
                            HourButton("To", settings.to, settings.from, online) { h -> model.changeNotifications { it.copy(to = h) } }
                        }
                        // QUIET_BYPASS in collector/notify.py
                        Note("Water tank, storm, collector power and new phone alerts still come through.")
                    }
                }

                PushGroup.entries.forEach { group ->
                    val usable = group != PushGroup.OUTSIDE || settings.locationSet
                    SettingsCard(group.icon, group.label, when {
                        group == PushGroup.AIR -> "Uses your alert thresholds."
                        !usable -> "Needs your home's location: run setup.py --notify on the collector."
                        else -> null
                    }) {
                        PushRule.entries.filter { it.group == group }.forEach { rule ->
                            SwitchRow(rule.label, null, settings.enabled[rule.key] == true,
                                { on -> model.changeNotifications { it.copy(enabled = it.enabled + (rule.key to on)) } }, online && usable)
                        }
                        if (group == PushGroup.COLLECTOR) AlwaysOnRow()
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun AlwaysOnRow() =
    Row(verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {}) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("New phone paired", style = MaterialTheme.typography.bodyLarge)
            Note("So nobody can pair unnoticed.")
        }
        Text("Always on", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

/** Without the [other] end: equal hours would mean no quiet hours at all. */
@Composable
private fun HourButton(name: String, hour: Int, other: Int, enabled: Boolean, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled) { Text("$name $hour:00") }
        val hours = (0..23).filter { it != other }
        // Opens at the chosen hour, with two before it. 48 dp = the height of one item.
        val top = with(LocalDensity.current) { (48.dp * (hours.indexOf(hour) - 2).coerceAtLeast(0)).roundToPx() }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, scrollState = remember(open, top) { ScrollState(top) }) {
            hours.forEach { h ->
                DropdownMenuItem(text = { Text("$h:00") }, onClick = { open = false; if (h != hour) onPick(h) })
            }
        }
    }
}

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
