package pl.mzych.noxoairlog

import pl.mzych.noxoairlog.data.manualFan
import pl.mzych.noxoairlog.data.Pollutant
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.ZonedDateTime
import kotlin.math.roundToInt
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.CardTexts
import pl.mzych.noxoairlog.data.ControlState
import pl.mzych.noxoairlog.data.FULL
import pl.mzych.noxoairlog.data.HALF
import pl.mzych.noxoairlog.data.Level
import pl.mzych.noxoairlog.data.NIGHT_MAX
import pl.mzych.noxoairlog.data.NowData
import pl.mzych.noxoairlog.data.Oscillation
import pl.mzych.noxoairlog.data.Setting
import pl.mzych.noxoairlog.data.TIMER_STEPS
import pl.mzych.noxoairlog.data.autoTarget
import pl.mzych.noxoairlog.data.cardTexts
import pl.mzych.noxoairlog.data.customRange
import pl.mzych.noxoairlog.data.fanDrag
import pl.mzych.noxoairlog.data.fanStep
import pl.mzych.noxoairlog.data.humidityStep
import pl.mzych.noxoairlog.data.levelText
import pl.mzych.noxoairlog.data.offAt
import pl.mzych.noxoairlog.data.oscillationText
import pl.mzych.noxoairlog.data.timerIndex
import pl.mzych.noxoairlog.data.timerText

/**
 * The purifier's settings on the State tab, one card open at a time ([open], [onToggle]). With control they show and
 * change what the purifier confirmed; without it they only show /api/now.
 */
@Composable
fun ControlCards(now: NowData?, model: ControlModel, open: String?, onToggle: (String) -> Unit) {
    val s = model.state
    val texts = s?.let(::cardTexts) ?: now?.let(::cardTexts)
    FanCard(now, texts, s, model, open == "fan") { onToggle("fan") }
    NightCard(texts, s, model, open == "night") { onToggle("night") }
    HumidifierCard(now, texts, s, model, open == "humidifier") { onToggle("humidifier") }
    OscillationCard(texts, s, model, open == "oscillation") { onToggle("oscillation") }
    // /api/now does not have the timer.
    if (s != null) TimerCard(s, model, open == "timer") { onToggle("timer") }
}

@Composable
private fun FanCard(now: NowData?, texts: CardTexts?, s: ControlState?, model: ControlModel, expanded: Boolean, onToggle: () -> Unit) {
    val night = s?.night == true
    val shown = (model.pending[ControlKey.FAN] as? Setting.Fan)?.speed ?: s?.fan
    var dragged by remember { mutableStateOf<Int?>(null) }
    var askNight by remember { mutableStateOf(false) }
    LaunchedEffect(expanded, night) { if (!expanded || !night) askNight = false }
    SliderTicks(dragged)

    fun send(speed: Level, delayMs: Long = 0) = model.send(ControlKey.FAN, Setting.Fan(speed), delayMs)
    fun step(delta: Int) {
        val choice = fanStep(shown, model.control.lastFan, delta, night)
        choice.speed?.let { send(Level.Fixed(it), model.stepDelayMs) }
        askNight = choice.askNight
        if (choice.askNight && !expanded) onToggle()
    }

    Pill(expanded, onToggle, details = {
        if (s != null) {
            Choice(listOf("Auto", "Manual"), if (shown == Level.Auto) "Auto" else "Manual", model.usable) {
                if (it == "Auto") send(Level.Auto)
                else fanStep(null, model.control.lastFan, 0, night).speed?.let { v -> send(Level.Fixed(v)) }
            }
            AnimatedVisibility(shown != Level.Auto) {
                Column {
                    val max = if (night) NIGHT_MAX else 10
                    val speed = (dragged ?: (shown as? Level.Fixed)?.value ?: 1).coerceAtMost(max)
                    Slider(
                        value = speed.toFloat(),
                        onValueChange = {
                            val choice = fanDrag(shown, it.roundToInt(), night)
                            if (dragged == null || choice.askNight) askNight = choice.askNight
                            dragged = choice.speed
                        },
                        onValueChangeFinished = {
                            dragged?.takeIf { Level.Fixed(it) != shown }?.let { send(Level.Fixed(it)) }
                            dragged = null
                        },
                        enabled = model.usable,
                        valueRange = 1f..10f,
                        steps = 8,
                        modifier = Modifier.semantics { contentDescription = "Fan speed"; stateDescription = "$speed" },
                    )
                    Ends("1", "10")
                }
            }
            AnimatedVisibility(askNight) {
                NightNote { model.send(ControlKey.NIGHT, Setting.Night(false)) }
            }
            val front = (model.pending[ControlKey.AIRFLOW] as? Setting.Airflow)?.front ?: s.airflowFront
            Text("Airflow", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
            Choice(listOf("Front", "Back"), when (front) { true -> "Front"; false -> "Back"; null -> null }, model.usable) {
                model.send(ControlKey.AIRFLOW, Setting.Airflow(it == "Front"))
            }
            model.failures[ControlKey.AIRFLOW]?.let { Problem(it) }
        } else texts?.airflow?.let { Detail("Airflow: $it") }
        // Needs the room size: hidden when Settings says "I don't know my room's volume".
        if (texts != null && AppSettings.roomVolumeKnown) {
            val (ach, how) = estimateAch(if (texts.power == false) "OFF" else "ON", texts.fan, texts.night == "On")
            Detail("$ach · $how")
        }
        About("Higher speeds clean the air faster, but are louder. In Auto the purifier picks the speed from the air quality. " +
            "Front is a cooling jet, Back spreads the air without a draught.")
    }) {
        Head(Icons.Rounded.Speed, "Fan speed", texts?.fan, model, ControlKey.FAN,
            wanted = dragged?.toString() ?: (model.pending[ControlKey.FAN] as? Setting.Fan)?.let { levelText(it.speed) })
        if (s != null) {
            StepButton(Icons.Rounded.Remove, "Slower", model.usable) { step(-1) }
            StepButton(Icons.Rounded.Add, "Faster", model.usable) { step(+1) }
        }
    }
}

@Composable
private fun NightNote(onTurnOff: () -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.padding(top = 8.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Night mode limits the fan to $NIGHT_MAX. Turn it off to go higher.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onTurnOff) { Text("Turn off night mode") }
        }
    }
}

@Composable
private fun NightCard(texts: CardTexts?, s: ControlState?, model: ControlModel, expanded: Boolean, onToggle: () -> Unit) {
    val wanted = (model.pending[ControlKey.NIGHT] as? Setting.Night)?.on
    Pill(expanded, onToggle, details = {
        About("Runs quieter and dims the display. The fan stays at $NIGHT_MAX or below.")
    }) {
        Head(Icons.Rounded.Bedtime, "Night mode", texts?.night, model, ControlKey.NIGHT, wanted?.let { if (it) "On" else "Off" })
        if (s != null) Switch(
            checked = wanted ?: (s.night == true),
            onCheckedChange = { model.send(ControlKey.NIGHT, Setting.Night(it)) },
            enabled = model.usable,
            modifier = Modifier.semantics { contentDescription = "Night mode" },
        )
    }
}

@Composable
private fun HumidifierCard(now: NowData?, texts: CardTexts?, s: ControlState?, model: ControlModel, expanded: Boolean, onToggle: () -> Unit) {
    val pending = model.pending[ControlKey.HUMIDIFIER]
    val on = when (pending) {
        is Setting.Humidifier -> pending.on
        is Setting.Humidity -> true
        else -> s?.humidifier == true
    }
    val shown = (pending as? Setting.Humidity)?.target ?: s?.humidity
    var dragged by remember { mutableStateOf<Int?>(null) }
    SliderTicks(dragged)

    fun send(target: Level, delayMs: Long = 0) = model.send(ControlKey.HUMIDIFIER, Setting.Humidity(target), delayMs)
    fun step(delta: Int) = send(Level.Fixed(humidityStep(shown, on, model.control.lastHumidity, delta)), model.stepDelayMs)

    Pill(expanded, onToggle, details = {
        if (s != null) {
            Choice(listOf("Off", "Auto", "Manual"), if (!on) "Off" else if (shown == Level.Auto) "Auto" else "Manual", model.usable) {
                when (it) {
                    "Off" -> model.send(ControlKey.HUMIDIFIER, Setting.Humidifier(false))
                    "Auto" -> send(Level.Auto)
                    else -> send(Level.Fixed(model.control.lastHumidity))
                }
            }
            AnimatedVisibility(on && shown != Level.Auto) {
                Column {
                    val target = dragged ?: (shown as? Level.Fixed)?.value ?: 30
                    Slider(
                        value = target.toFloat(),
                        onValueChange = { dragged = (it / 5).roundToInt() * 5 },
                        onValueChangeFinished = {
                            dragged?.takeIf { Level.Fixed(it) != shown }?.let { send(Level.Fixed(it)) }
                            dragged = null
                        },
                        enabled = model.usable,
                        valueRange = 30f..70f,
                        steps = 7,
                        modifier = Modifier.semantics { contentDescription = "Target humidity"; stateDescription = "$target%" },
                    )
                    Ends("30%", "70%")
                }
            }
        }
        if (now != null && texts != null && texts.humidifier != "Off") {
            Detail(if (now.device.mistActive) "Misting now" else "Not misting now")
        }
        About("Adds moisture until the room reaches the target. In Auto the purifier picks the target.")
    }) {
        Head(Icons.Rounded.WaterDrop, "Humidifier", texts?.humidifier, model, ControlKey.HUMIDIFIER,
            wanted = dragged?.let { "$it%" } ?: when (pending) {
                is Setting.Humidity -> levelText(pending.target, "%")
                is Setting.Humidifier -> "Off"
                else -> null
            }, note = autoTarget(texts?.humidifier, now)?.let { "· $it" })
        if (s != null) {
            StepButton(Icons.Rounded.Remove, "Lower target", model.usable) { step(-1) }
            StepButton(Icons.Rounded.Add, "Higher target", model.usable) { step(+1) }
        }
    }
}

internal val PRESETS = listOf(Oscillation.Preset(45), Oscillation.Preset(90), HALF, FULL)

@Composable
private fun OscillationCard(texts: CardTexts?, s: ControlState?, model: ControlModel, expanded: Boolean, onToggle: () -> Unit) {
    val pending = (model.pending[ControlKey.OSCILLATION] as? Setting.Oscillate)?.oscillation
    val shown = pending ?: s?.oscillation
    var customOpen by remember(expanded) { mutableStateOf(false) }   // "Custom" was tapped; nothing is sent until a thumb is moved
    var dragged by remember { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    SliderTicks(dragged?.let { customRange(it.start, it.endInclusive) })
    val custom = customOpen || shown is Oscillation.Range && shown !in PRESETS

    fun send(o: Oscillation) {
        customOpen = false
        model.send(ControlKey.OSCILLATION, Setting.Oscillate(o))
    }

    Pill(expanded, onToggle, details = {
        if (s != null) {
            SegmentedChoice(PRESETS, shown.takeIf { !custom }, { oscillationText(it) }, { it?.let(::send) },
                Modifier.padding(top = 10.dp), model.usable)
            Choice(listOf("Breeze", "Custom"), if (custom) "Custom" else if (shown == Oscillation.Breeze) "Breeze" else null, model.usable) {
                if (it == "Custom") customOpen = true else send(Oscillation.Breeze)
            }
            AnimatedVisibility(custom) {
                Column {
                    val range = dragged ?: (shown as? Oscillation.Range)?.let { it.from.toFloat()..it.to.toFloat() } ?: 95f..265f
                    RangeSlider(
                        value = range,
                        onValueChange = { if (customRange(it.start, it.endInclusive) != null) dragged = it },
                        onValueChangeFinished = {
                            dragged?.let { customRange(it.start, it.endInclusive) }?.takeIf { it != shown }?.let(::send)
                            dragged = null
                        },
                        enabled = model.usable,
                        valueRange = 5f..355f,
                        steps = 34,
                        modifier = Modifier.semantics { contentDescription = "Oscillation range" },
                    )
                    Ends("${range.start.roundToInt()}°", "${range.endInclusive.roundToInt()}°")
                }
            }
        }
        About("Turns the purifier from side to side. Breeze changes the airflow like a natural breeze.")
    }) {
        Head(Icons.Rounded.SwapHoriz, "Oscillation", texts?.oscillation, model, ControlKey.OSCILLATION, pending?.let(::oscillationText))
        if (s != null) Switch(
            checked = shown != null && shown != Oscillation.Off,
            onCheckedChange = { send(if (it) model.control.lastOscillation else Oscillation.Off) },
            enabled = model.usable,
            modifier = Modifier.semantics { contentDescription = "Oscillation" },
        )
    }
}

@Composable
private fun TimerCard(s: ControlState, model: ControlModel, expanded: Boolean, onToggle: () -> Unit) {
    val pending = (model.pending[ControlKey.TIMER] as? Setting.Timer)?.minutes
    val shown = pending ?: s.timerMinutes ?: 0
    var dragged by remember { mutableStateOf<Int?>(null) }   // index in TIMER_STEPS
    SliderTicks(dragged)

    fun send(minutes: Int) = model.send(ControlKey.TIMER, Setting.Timer(minutes))
    fun withEnd(minutes: Int) = listOfNotNull(timerText(minutes), offAt(minutes, ZonedDateTime.now())).joinToString(" ")

    Pill(expanded, onToggle, details = {
        val index = dragged ?: timerIndex(shown)
        Slider(
            value = index.toFloat(),
            onValueChange = { dragged = it.roundToInt() },
            onValueChangeFinished = {
                dragged?.takeIf { it != timerIndex(shown) }?.let { send(TIMER_STEPS[it]) }
                dragged = null
            },
            enabled = model.usable,
            valueRange = 0f..TIMER_STEPS.lastIndex.toFloat(),
            steps = TIMER_STEPS.size - 2,
            modifier = Modifier.padding(top = 10.dp).semantics {
                contentDescription = "Sleep timer"
                stateDescription = timerText(TIMER_STEPS[index])   // the default is a percentage
            },
        )
        Ends("Off", timerText(TIMER_STEPS.last()))
        About("The purifier turns itself off when the time is up.")
    }) {
        Head(Icons.Rounded.Timer, "Sleep timer", timerText(s.timerMinutes), model, ControlKey.TIMER,
            wanted = dragged?.let { withEnd(TIMER_STEPS[it]) } ?: pending?.let(::withEnd),
            note = offAt(s.timerMinutes, ZonedDateTime.now()))
        if ((s.timerMinutes ?: 0) > 0) TextButton(onClick = { send(0) }, enabled = model.usable) { Text("Turn off") }
    }
}

// --- Parts of a card ---------------------------------------------------------------------------

/** Icon, label and the confirmed [value] (null = loading) with a [note]; [wanted] is the value on its way to the purifier. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RowScope.Head(icon: ImageVector, label: String, value: String?, model: ControlModel, key: ControlKey, wanted: String?, note: String? = null) {
    val c = MaterialTheme.colorScheme
    Icon(icon, contentDescription = null, tint = c.primary, modifier = Modifier.size(24.dp))
    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant)
        if (value == null) ShimmerBox(Modifier.padding(vertical = 4.dp).width(72.dp).height(20.dp))
        else FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            (wanted?.let { "→ $it" } ?: note)?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = c.onSurfaceVariant) }
            if (key in model.pending) LoadingIndicator(Modifier.size(20.dp))
        }
        model.failures[key]?.let { Problem(it) }
    }
}

/** On Now during a [spike] while the fan is on a manual speed: one tap switches it to Auto. Hidden by "Not now" until the next spike. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AutoOffer(spike: Pollutant?, model: ControlModel) {
    var hidden by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(spike == null) { if (spike == null) hidden = false }
    val speed = manualFan(model.state)
    if (spike == null || speed == null || hidden) return
    val c = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(24.dp), color = c.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${spike.label} is above your limit", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("The fan is set to $speed by hand. In Auto the purifier speeds up by itself until the air is clean.",
                style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { model.send(ControlKey.FAN, Setting.Fan(Level.Auto)) },
                    enabled = model.usable && ControlKey.FAN !in model.pending) { Text("Switch to Auto") }
                TextButton(onClick = { hidden = true }) { Text("Not now") }
                if (ControlKey.FAN in model.pending) LoadingIndicator(Modifier.size(24.dp))
            }
            model.failures[ControlKey.FAN]?.let { Problem(it) }
        }
    }
}

@Composable
internal fun Problem(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)

@Composable
private fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) =
    FilledTonalIconButton(onClick = onClick, enabled = enabled) { Icon(icon, contentDescription = description) }

@Composable
internal fun Choice(options: List<String>, selected: String?, enabled: Boolean, onSelect: (String) -> Unit) =
    SegmentedChoice(options, selected, { it.orEmpty() }, { if (it != null && it != selected) onSelect(it) }, Modifier.padding(top = 10.dp), enabled)

@Composable
internal fun Ends(start: String, end: String) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    for (t in listOf(start, end)) Text(t, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Detail(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp))

@Composable
internal fun About(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
