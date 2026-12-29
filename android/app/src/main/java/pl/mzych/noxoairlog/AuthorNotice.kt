package pl.mzych.noxoairlog

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler

private const val AUTHOR_TEXT =
    "Noxo AirLog is a hobby project made by one person, with help from Claude (the AI).\n\n" +
        "Your feedback helps a lot: if something looks off or you have an idea, please tell me. " +
        "And feel free to share the app: with the demo, anyone can try it without a purifier.\n\n" +
        "If Uni and my crazy life allow me to, I'll add support for more devices and more features. " +
        "This app will stay free forever.\n\n" +
        "Enjoy :3"

/** Opened from Settings → About. */
@Composable
fun AuthorNoticeDialog(onClose: () -> Unit) {
    val uri = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Notice from Author") },
        text = { Text(AUTHOR_TEXT, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onClose) { Text("OK") } },
        dismissButton = { TextButton(onClick = { uri.openUri(FEEDBACK_URL) }) { Text("Send feedback") } },
    )
}
