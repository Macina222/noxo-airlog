package pl.mzych.noxoairlog

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.ControlProblem
import pl.mzych.noxoairlog.data.PairedPhone
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.controlMessage
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val PAIRED_ON = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** Settings → Advanced: who may control the purifier. Any paired phone can remove any other, e.g. a lost one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PairedPhonesCard(model: ControlModel) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<PairedPhone?>(null) }
    var pairing by rememberSaveable { mutableStateOf(false) }
    val info = model.info
    LaunchedEffect(AppSettings.collectorUrl, AppSettings.demoMode) { model.refresh() }
    LaunchedEffect(info?.paired) { if (info?.paired == true) error = model.loadPhones() }
    if (pairing) PairSheet(model, onClose = { pairing = false })

    // Nothing to pair with: demo mode, no collector, one from before 2.0, or another purifier model.
    if (AppSettings.demoMode || !AppSettings.collectorSet || model.problem?.problem == ControlProblem.COLLECTOR_TOO_OLD ||
        info?.supported == false) return

    SettingsCard(Icons.Rounded.Smartphone, "Paired phones", "Phones that can control the purifier.") {
        val phones = model.phones
        val problem = error ?: model.problem?.let(::controlMessage)
        when {
            info?.paired == false -> FilledTonalButton(onClick = { error = null; pairing = true }) { Text("Pair this phone") }
            phones != null -> phones.forEach { PhoneRow(it, onRemove = { removing = it }) }
            problem == null -> LoadingIndicator(Modifier.size(32.dp))
        }
        problem?.let { Problem(it) }
    }

    removing?.let { phone ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${phone.name}?") },
            text = { Text("It won't be able to control the purifier until it's paired again.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch { error = model.remove(phone) }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PhoneRow(phone: PairedPhone, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(phone.name + if (phone.thisPhone) " · this phone" else "", style = MaterialTheme.typography.bodyLarge)
            Text("Paired ${PAIRED_ON.format(Instant.ofEpochSecond(phone.pairedAt).atZone(REPORT_ZONE))}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onRemove, modifier = Modifier.semantics { contentDescription = "Remove ${phone.name}" }) { Text("Remove") }
    }
}
