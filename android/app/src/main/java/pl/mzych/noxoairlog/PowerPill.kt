package pl.mzych.noxoairlog

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import pl.mzych.noxoairlog.data.NowData
import pl.mzych.noxoairlog.data.Setting

/** State tab: big pill "Power ON" in the light accent colour. Its round icon is a button on a paired phone, greyed out while it can't control. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PowerPill(data: NowData?, model: ControlModel, modifier: Modifier = Modifier) {
    val state = model.state
    if (data == null && state == null) {
        ShimmerBox(modifier.fillMaxWidth().height(96.dp), RoundedCornerShape(48.dp))
        return
    }
    val on = state?.power ?: data?.power.equals("ON", ignoreCase = true)
    val wanted = (model.pending[ControlKey.POWER] as? Setting.Power)?.on
    val container = MaterialTheme.colorScheme.primaryContainer
    val content = MaterialTheme.colorScheme.onPrimaryContainer

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(48.dp),
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state != null || model.away != null) FilledIconToggleButton(
                checked = wanted ?: on,
                onCheckedChange = { model.send(ControlKey.POWER, Setting.Power(it)) },
                enabled = state != null && wanted == null,
                modifier = Modifier.size(56.dp),
            ) { Icon(Icons.Rounded.PowerSettingsNew, contentDescription = "Power", modifier = Modifier.size(28.dp)) }
            else Box(
                Modifier.size(56.dp).background(if (on) MaterialTheme.colorScheme.primary else content.copy(alpha = 0.15f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(28.dp),
                    tint = if (on) MaterialTheme.colorScheme.onPrimary else content)
            }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text("Power", style = MaterialTheme.typography.labelLarge)
                Text(if (on) "ON" else "OFF", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                model.failures[ControlKey.POWER]?.let { Problem(it) }
            }
            if (wanted != null) LoadingIndicator(Modifier.size(32.dp), color = content)
        }
    }
}
