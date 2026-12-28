package pl.mzych.noxoairlog

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pl.mzych.noxoairlog.data.ControlException
import pl.mzych.noxoairlog.data.ControlProblem
import pl.mzych.noxoairlog.data.PairMethod
import pl.mzych.noxoairlog.data.PurifierControl
import pl.mzych.noxoairlog.data.controlMessage

sealed interface PairStep {
    data object Starting : PairStep
    /** Until [endsAt] (epoch ms); [problem]: the last code was wrong. */
    data class Waiting(val method: PairMethod, val endsAt: Long, val problem: String? = null) : PairStep
    /** [useRemote]: codes are paused after too many wrong ones. */
    data class Failed(val method: PairMethod, val message: String, val useRemote: Boolean) : PairStep
    data object Paired : PairStep
}

/** One pairing, from the start to the key. Cancelling the caller stops it; the collector then lets it run out. */
class PairingFlow(private val control: PurifierControl, private val pollMs: Long = 1_000) {
    var step by mutableStateOf<PairStep>(PairStep.Starting)
        private set
    private var id = ""

    /** For the remote it also waits for the press; a code comes through [enter]. */
    suspend fun start(method: PairMethod) {
        step = PairStep.Starting
        try {
            val pairing = control.startPairing(method)
            id = pairing.id
            val endsAt = System.currentTimeMillis() + pairing.expiresInS * 1000L
            step = PairStep.Waiting(method, endsAt)
            if (method == PairMethod.REMOTE) {
                while (!pressed(endsAt)) delay(pollMs)
                step = PairStep.Paired
            }
        } catch (e: ControlException) {
            fail(method, e)
        }
    }

    private suspend fun pressed(endsAt: Long): Boolean = try {
        control.finishPairing(id)
    } catch (e: ControlException) {
        // The press may still come: the phone changed networks, or Tailscale is waking up.
        if (!e.away || System.currentTimeMillis() >= endsAt) throw e
        false
    }

    suspend fun enter(code: String) {
        val waiting = step as? PairStep.Waiting ?: return
        try {
            if (control.finishPairing(id, code)) step = PairStep.Paired
        } catch (e: ControlException) {
            if (e.problem == ControlProblem.REFUSED || e.away) {
                step = waiting.copy(problem = controlMessage(e))
            } else fail(waiting.method, e)
        }
    }

    /** The time for the code is over; the remote finds out by asking. */
    fun expire() {
        val waiting = step as? PairStep.Waiting ?: return
        fail(waiting.method, ControlException(ControlProblem.PAIRING_EXPIRED, ""))
    }

    private fun fail(method: PairMethod, e: ControlException) {
        step = PairStep.Failed(method, controlMessage(e), useRemote = e.problem == ControlProblem.TOO_MANY && method == PairMethod.CODE)
    }

    private val ControlException.away get() = problem == ControlProblem.COLLECTOR_AWAY || problem == ControlProblem.NO_TAILSCALE
}

/** Top of State on a phone that could be paired. */
@Composable
fun PairCard(model: ControlModel, onPair: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(24.dp), color = c.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.SettingsRemote, contentDescription = null, tint = c.onSecondaryContainer)
                Text("Control the purifier from this phone", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            Text("Pair it once to change the settings here. You can also do it later in Settings → Advanced.",
                style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onPair) { Text("Pair now") }
                TextButton(onClick = model::pairLater) { Text("Pair later") }
                TextButton(onClick = model::declinePairing) { Text("Don't pair") }
            }
        }
    }
}

/** Pairing: night mode on the purifier's remote, or a 6-digit code. Opened from State and from Settings. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PairSheet(model: ControlModel, onClose: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val flow = remember { PairingFlow(model.control) }
    var method by rememberSaveable { mutableStateOf(PairMethod.REMOTE) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(method, attempt) { flow.start(method) }
    val step = flow.step
    LaunchedEffect(step == PairStep.Paired) {
        if (step == PairStep.Paired) {
            model.paired()
            delay(1_500)   // time to see that it worked
            sheet.hide()
            onClose()
        }
    }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Pair this phone", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            when (step) {
                PairStep.Starting -> LoadingIndicator(Modifier.size(48.dp).align(Alignment.CenterHorizontally))
                is PairStep.Waiting -> {
                    if (step.method == PairMethod.REMOTE) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            Remote()
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Press night mode on the purifier's remote, once.", style = MaterialTheme.typography.titleMedium)
                                Text("Night mode goes back to how it was by itself.", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    } else CodeEntry(step.problem, flow::enter)
                    TimeLeft(step.endsAt, onOver = { if (step.method == PairMethod.CODE) flow.expire() })
                }
                is PairStep.Failed -> {
                    Text(step.message, style = MaterialTheme.typography.bodyLarge)
                    Button(
                        onClick = { if (step.useRemote) method = PairMethod.REMOTE else attempt++ },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (step.useRemote) "Use the remote" else "Try again") }
                }
                PairStep.Paired -> PairedCheck()
            }
            if (method == PairMethod.REMOTE && step != PairStep.Paired) {
                TextButton(onClick = { method = PairMethod.CODE }) { Text("No remote? Use a code") }
            }
        }
    }
}

@Composable
private fun PairedCheck() {
    val scale = remember { Animatable(0.4f) }
    LaunchedEffect(Unit) { scale.animateTo(1f, spring(Spring.DampingRatioMediumBouncy)) }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 24.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(96.dp).scale(scale.value))
        Text("Paired. You can control the purifier now.", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** A simple drawing of the remote with the button to press marked. */
@Composable
private fun Remote() {
    val c = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = c.surfaceContainerHighest,
        border = BorderStroke(1.dp, c.outlineVariant),
        modifier = Modifier.clearAndSetSemantics { contentDescription = "Remote: night mode is the bottom right button, with a moon" },
    ) {
        Column(Modifier.padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            RemoteRow { RemoteButton(Icons.Rounded.PowerSettingsNew); RemoteButton(Icons.Rounded.Info) }
            RemoteRow { RemoteButton(Icons.Rounded.Air); RemoteButton(Icons.Rounded.WaterDrop) }
            RemoteRow { repeat(2) { RemoteButton(Icons.Rounded.Add, Icons.Rounded.Remove) } }
            RemoteRow { RemoteButton(Icons.Rounded.SwapHoriz); RemoteButton(Icons.AutoMirrored.Rounded.CompareArrows) }
            RemoteRow { RemoteButton(Icons.Rounded.Timer); RemoteButton(Icons.Rounded.Bedtime, marked = true) }
        }
    }
}

@Composable
private fun RemoteRow(buttons: @Composable RowScope.() -> Unit) =
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = buttons)

/** Two [icons] = the long + and − button. */
@Composable
private fun RemoteButton(vararg icons: ImageVector, marked: Boolean = false) {
    val c = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = if (marked) c.primary else Color.Transparent,
        contentColor = if (marked) c.onPrimary else c.onSurfaceVariant.copy(alpha = 0.6f),
        border = if (marked) null else BorderStroke(1.dp, c.outlineVariant),
    ) {
        Column(Modifier.width(28.dp).height(28.dp * icons.size), Arrangement.SpaceEvenly, Alignment.CenterHorizontally) {
            icons.forEach { Icon(it, contentDescription = null, modifier = Modifier.size(if (marked) 18.dp else 14.dp)) }
        }
    }
}

@Composable
private fun CodeEntry(problem: String?, onCode: suspend (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    Text("The code is in a notification on the collector phone. On any collector, python setup.py --code shows it.",
        style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        value = code,
        onValueChange = { text ->
            if (!checking) code = text.filter { it in '0'..'9' }.take(6)
            if (code.length == 6 && !checking) {
                checking = true
                scope.launch {
                    onCode(code)
                    code = ""
                    checking = false
                }
            }
        },
        label = { Text("6-digit code") },
        isError = problem != null,
        supportingText = problem?.let { { Text(it) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun TimeLeft(endsAt: Long, onOver: () -> Unit) {
    fun left() = ((endsAt - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0)
    val seconds by produceState(left(), endsAt) {
        while (left() > 0) {
            value = left()
            delay(500)
        }
        value = 0
        onOver()
    }
    Text("$seconds s left", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
