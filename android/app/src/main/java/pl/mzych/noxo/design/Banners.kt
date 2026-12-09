package pl.mzych.noxo.design

import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Banner for a special mode (e.g. demo with sample data), shown on top of every screen while the
 * mode is on, so nobody mistakes it for normal use. [onExit] leaves the mode.
 */
@Composable
fun DemoBanner(
    title: String,
    subtitle: String,
    exitLabel: String,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.Science,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.tertiary,
        contentColor = colors.onTertiary,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Black)
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = onExit,
                colors = ButtonDefaults.buttonColors(containerColor = colors.onTertiary, contentColor = colors.tertiary),
            ) { Text(exitLabel) }
        }
    }
}

/**
 * One-time notice dialog (e.g. "first release" note from the author) with a "Don't show again"
 * checkbox. [onClose] gets the checkbox state; [onSecondary] is the left button (e.g. send feedback).
 */
@Composable
fun NoticeDialog(
    title: String,
    text: String,
    dontShowAgainLabel: String,
    confirmLabel: String,
    secondaryLabel: String,
    onSecondary: () -> Unit,
    onClose: (dontShowAgain: Boolean) -> Unit,
    icon: ImageVector = Icons.Rounded.Science,
) {
    var dontShow by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { onClose(dontShow) },
        icon = { Icon(icon, contentDescription = null) },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .toggleable(value = dontShow, role = Role.Checkbox, onValueChange = { dontShow = it }),
                ) {
                    Checkbox(checked = dontShow, onCheckedChange = null)
                    Text(dontShowAgainLabel, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onClose(dontShow) }) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onSecondary) { Text(secondaryLabel) } },
    )
}

@NoxoPreviews
@Composable
private fun DemoBannerPreview() = NoxoPreview {
    DemoBanner(title = "DEMO MODE", subtitle = "Sample data", exitLabel = "Exit", onExit = {})
}

@NoxoPreviews
@Composable
private fun NoticeDialogPreview() = NoxoPreview {
    NoticeDialog(
        title = "Notice from the author",
        text = "A short note shown once at app start.",
        dontShowAgainLabel = "Don't show again",
        confirmLabel = "OK",
        secondaryLabel = "Send feedback",
        onSecondary = {},
        onClose = {},
    )
}
