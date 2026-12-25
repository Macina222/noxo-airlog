package pl.mzych.noxoairlog

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import pl.mzych.noxoairlog.data.UPDATE_ANCHOR
import pl.mzych.noxoairlog.data.githubLink

/** Shown when the collector runs older files than this app needs (NowData.collectorTooOld). */
@Composable
fun CollectorUpdateDialog(onClose: () -> Unit) {
    val uri = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onClose,
        icon = { Icon(Icons.Rounded.Sync, contentDescription = null) },
        title = { Text("Update the collector") },
        text = {
            Text(
                "Your collector runs an older version than this app expects, so some features may not work. " +
                    "Updating takes a few commands on the collector. Your history and settings stay.",
            )
        },
        confirmButton = {
            TextButton(onClick = {
                uri.openUri(githubLink(UPDATE_ANCHOR))
                onClose()
            }) { Text("How to update") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Later") } },
    )
}
