package pl.mzych.noxoairlog

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import pl.mzych.noxoairlog.data.ALARM
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.ControlState
import pl.mzych.noxoairlog.data.Level
import pl.mzych.noxoairlog.data.NIGHT_MAX
import pl.mzych.noxoairlog.data.Oscillation
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.SUNRISE
import pl.mzych.noxoairlog.data.SUNSET
import pl.mzych.noxoairlog.data.Schedule
import pl.mzych.noxoairlog.data.daysText
import pl.mzych.noxoairlog.data.missing
import pl.mzych.noxoairlog.data.oscillationText
import pl.mzych.noxoairlog.data.parseSchedule
import pl.mzych.noxoairlog.data.settingsText
import pl.mzych.noxoairlog.data.short
import pl.mzych.noxoairlog.data.statusText
import pl.mzych.noxoairlog.data.timesText
import pl.mzych.noxoairlog.data.toJson
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/** For the open schedule in StateScreen. */
internal val DRAFT = Saver<Schedule?, String>(
    save = { it?.toJson(0.0, 0.0)?.putOpt("alarm_phone", it.alarmPhone)?.toString().orEmpty() },
    restore = { if (it.isEmpty()) null else parseSchedule(JSONObject(it)) },
)

/** The schedules on the State tab. The collector runs them; they can also be changed while the purifier is away. */
@Composable
fun Schedules(all: List<Schedule>, model: ControlModel, onOpen: (Schedule) -> Unit) {
    all.forEach { ScheduleCard(it, model, onOpen = { onOpen(it) }) }
    if (all.isEmpty()) Text("For example, night mode from 23:00 until your alarm. The collector runs schedules, so this phone can be off.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FilledTonalButton(onClick = { onOpen(Schedule()) }) {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
        Text("Add schedule")
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScheduleCard(s: Schedule, model: ControlModel, onOpen: () -> Unit) {
    val scope = rememberCoroutineScope()
    var sending by remember(s.id) { mutableStateOf(false) }
    var problem by remember(s.id) { mutableStateOf<String?>(null) }
    val c = MaterialTheme.colorScheme
    Card(onClick = onOpen, shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = c.surfaceContainer)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Schedule, contentDescription = null, tint = if (s.on) c.primary else c.outline, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(timesText(s), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text("${daysText(s.days)} · ${settingsText(s.settings)}", style = MaterialTheme.typography.bodyMedium)
                statusText(s, System.currentTimeMillis() / 1000, REPORT_ZONE)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = if (s.active) c.primary else c.onSurfaceVariant)
                }
                if (s.end == ALARM && s.alarmPhone == null) Problem("The phone with the alarm is no longer paired, so it ends at ${s.fallback}.")
                (problem ?: s.note?.let { it.replaceFirstChar { c -> c.uppercase() } + "." })?.let { Problem(it) }
            }
            if (sending) LoadingIndicator(Modifier.padding(end = 8.dp).size(24.dp))
            Switch(
                checked = s.on,
                onCheckedChange = {
                    sending = true
                    scope.launch {
                        problem = model.saveSchedule(s.copy(on = it))
                        sending = false
                    }
                },
                enabled = !sending,
                modifier = Modifier.semantics { contentDescription = "Schedule ${timesText(s)}" },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ScheduleSheet(s: Schedule, model: ControlModel, onChange: (Schedule) -> Unit, onClose: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    fun send(request: suspend () -> String?) {
        sending = true
        scope.launch {
            problem = request()
            sending = false
            if (problem == null) {
                sheet.hide()
                onClose()
            }
        }
    }

    // No swiping it away: one flick back to the top would close it and lose what was set.
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet, sheetGesturesEnabled = false, dragHandle = null) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp),
        ) {
            Text(if (s.id == null) "New schedule" else "Edit schedule", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

            Label("Starts")
            Choice(listOf("Time", "Sunset"), if (s.start == SUNSET) "Sunset" else "Time", true) {
                onChange(s.copy(start = if (it == "Sunset") SUNSET else Schedule().start))
            }
            if (s.start != SUNSET) TimeButton("Start", s.start) { onChange(s.copy(start = it)) }

            Label("Ends")
            Choice(listOf("Time", "Sunrise", "Alarm"), when (s.end) { SUNRISE -> "Sunrise"; ALARM -> "Alarm"; else -> "Time" }, true) {
                onChange(s.copy(end = when (it) { "Sunrise" -> SUNRISE; "Alarm" -> ALARM; else -> s.fallback }))
            }
            if (s.end == ALARM) {
                About("With the first alarm on ${s.alarmPhone ?: "this phone"} in the 12 hours after the start. If there is none, it ends at:")
                TimeButton("End without an alarm", s.fallback) { onChange(s.copy(fallback = it)) }
            } else if (s.end != SUNRISE) TimeButton("End", s.end) { onChange(s.copy(end = it, fallback = it)) }
            if (s.start == SUNSET || s.end == SUNRISE) {
                About("Sunset and sunrise are for the home location in Settings" + (if (AppSettings.homeIsDefault) ", now Warsaw." else "."))
            }

            Label("Starts on")
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                DayOfWeek.entries.forEach { day ->
                    ToggleButton(
                        checked = day in s.days,
                        onCheckedChange = { onChange(s.copy(days = if (it) s.days + day else s.days - day)) },
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.weight(1f).semantics { contentDescription = day.getDisplayName(TextStyle.FULL, Locale.ENGLISH) },
                    ) { Text(day.short().take(1)) }
                }
            }

            SettingsEditor(s.settings, model) { onChange(s.copy(settings = it)) }

            About("At the end the purifier goes back to its earlier settings. What you change yourself in the meantime stays.")
            problem?.let { Problem(it) }
            s.missing?.let { Problem(it) }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                if (s.id != null) OutlinedButton(onClick = { send { model.deleteSchedule(s.id) } }, enabled = !sending) { Text("Delete") }
                TextButton(onClick = onClose, enabled = !sending) { Text("Cancel") }
                Button(onClick = { send { model.saveSchedule(s.copy(home = null)) } }, enabled = s.missing == null && !sending, modifier = Modifier.weight(1f)) {
                    if (sending) LoadingIndicator(Modifier.size(20.dp)) else Text("Save")
                }
            }
        }
    }
}

private const val KEEP = "Keep"

/** What the schedule sets. "Keep" = it does not change that. */
@Composable
private fun SettingsEditor(s: ControlState, model: ControlModel, onChange: (ControlState) -> Unit) {
    fun onOff(on: Boolean?) = when (on) { true -> "On"; false -> "Off"; null -> KEEP }
    fun picked(name: String) = when (name) { "On" -> true; "Off" -> false; else -> null }

    Label("Power")
    Choice(listOf(KEEP, "On", "Off"), onOff(s.power), true) { onChange(s.copy(power = picked(it))) }
    if (s.power == null) About("If the purifier is off, it stays off, and the schedule waits until it is on.")
    AnimatedVisibility(s.power != false) {
        Column {
            Label("Night mode")
            Choice(listOf(KEEP, "On", "Off"), onOff(s.night), true) {
                val night = picked(it)
                val fan = s.fan
                onChange(s.copy(night = night, fan = if (night == true && fan is Level.Fixed) Level.Fixed(fan.value.coerceAtMost(NIGHT_MAX)) else fan))
            }

            Label("Fan speed")
            val max = if (s.night == true) NIGHT_MAX else 10
            Choice(listOf(KEEP, "Auto", "Manual"), levelName(s.fan), true) {
                onChange(s.copy(fan = level(it, model.control.lastFan.coerceAtMost(max))))
            }
            (s.fan as? Level.Fixed)?.let { fan ->
                Steps("Fan speed", fan.value, 1..max, 1, "") { onChange(s.copy(fan = Level.Fixed(it))) }
            }

            Label("Humidifier")
            Choice(listOf(KEEP, "Off", "Auto", "Manual"), if (s.humidifier == false) "Off" else levelName(s.humidity), true) {
                onChange(s.copy(humidifier = if (it == "Off") false else null, humidity = level(it, model.control.lastHumidity)))
            }
            (s.humidity as? Level.Fixed)?.let { target ->
                Steps("Target humidity", target.value, 30..70, 5, "%") { onChange(s.copy(humidity = Level.Fixed(it))) }
            }

            Label("Oscillation")
            fun set(o: Oscillation?) = onChange(s.copy(oscillation = o))
            Choice(listOf(KEEP, "Off", "Breeze"), when (s.oscillation) { null -> KEEP; Oscillation.Off -> "Off"; Oscillation.Breeze -> "Breeze"; else -> null }, true) {
                set(when (it) { "Off" -> Oscillation.Off; "Breeze" -> Oscillation.Breeze; else -> null })
            }
            SegmentedChoice<Oscillation?>(PRESETS, s.oscillation, { oscillationText(it) }, ::set, Modifier.padding(top = 4.dp))
        }
    }
}

private fun levelName(l: Level?) = when (l) { null -> KEEP; Level.Auto -> "Auto"; is Level.Fixed -> "Manual" }

private fun level(name: String, last: Int): Level? = when (name) { "Auto" -> Level.Auto; "Manual" -> Level.Fixed(last); else -> null }

@Composable
private fun Steps(name: String, value: Int, range: IntRange, step: Int, unit: String, onChange: (Int) -> Unit) {
    Slider(
        value = value.toFloat(),
        onValueChange = { onChange((it / step).roundToInt() * step) },
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = (range.last - range.first) / step - 1,
        modifier = Modifier.semantics { contentDescription = name; stateDescription = "$value$unit" },
    )
    Text("$value$unit", style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 18.dp))

/** [time] as "HH:mm"; a tap opens the clock. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeButton(name: String, time: String, onPick: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.padding(top = 6.dp).semantics { contentDescription = "$name: $time" }) {
        Text(time, style = MaterialTheme.typography.titleLarge)
    }
    if (open) {
        val (hour, minute) = time.split(":").map { it.toInt() }
        val state = rememberTimePickerState(hour, minute, is24Hour = true)
        TimePickerDialog(
            onDismissRequest = { open = false },
            title = { Text(name) },
            confirmButton = {
                TextButton(onClick = {
                    open = false
                    onPick(LocalTime.of(state.hour, state.minute).toString())
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        ) { TimePicker(state) }
    }
}
