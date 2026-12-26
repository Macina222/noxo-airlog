package pl.mzych.noxoairlog

import android.content.Context
import android.content.pm.PackageInfo
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.ReleaseNotes
import pl.mzych.noxoairlog.data.fetchReleases
import pl.mzych.noxoairlog.data.notesToShow
import pl.mzych.noxoairlog.data.whatsChangedDue

private fun packageInfo(context: Context): PackageInfo = context.packageManager.getPackageInfo(context.packageName, 0)

/** versionName in app/build.gradle.kts. */
fun installedVersion(context: Context): String = packageInfo(context).versionName ?: "?"

/** Notes to show on this start: only the first one after an update. Empty offline too: the next start tries again. */
suspend fun notesAfterUpdate(context: Context): List<ReleaseNotes> {
    val info = packageInfo(context)
    val installed = installedVersion(context)
    val fresh = info.firstInstallTime == info.lastUpdateTime
    val seen = AppSettings.whatsChangedSeen
    val due = whatsChangedDue(seen, installed, fresh)
    if (!due || !AppSettings.showWhatsChanged) {
        // Switched off counts as seen: switching it on again is about the next update.
        if (due || seen == null) AppSettings.updateWhatsChangedSeen(installed)
        return emptyList()
    }
    return try {
        notesToShow(fetchReleases(), installed)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }
}

/** "What's changed": the release notes from GitHub, after an update or from Settings → About. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhatsChangedSheet(releases: List<ReleaseNotes>, onClose: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onClose, sheetState = state) {
        Column(
            Modifier.navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("What's changed", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) { releases.forEachIndexed { i, r -> ReleaseCard(r, openAtFirst = i == 0) } }
            Button(
                onClick = { scope.launch { state.hide() }.invokeOnCompletion { onClose() } },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Got it") }
        }
    }
}

/** One version; only the header opens and closes it, so a tap in the text can't fold it while reading. */
@Composable
private fun ReleaseCard(r: ReleaseNotes, openAtFirst: Boolean) {
    var open by rememberSaveable(r.version) { mutableStateOf(openAtFirst) }
    Card(
        modifier = Modifier.fillMaxWidth().animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Version ${r.version}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            ExpandArrow(open)
        }
        if (open) Column(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            r.body.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
                if (line.startsWith("- ")) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("•")
                    Text(noteText(line.drop(2)))
                } else Text(noteText(line))
            }
        }
    }
}

private val MARKDOWN = Regex("""\*\*(.+?)\*\*|\[([^]]+)]\((https://[^)\s]+)\)""")

/** One line of release notes. shortcut: only **bold**, [text](https://…) links and whole _italic_ lines, extend when a release needs more Markdown. */
internal fun noteText(line: String): AnnotatedString = buildAnnotatedString {
    if (line.length > 2 && line.startsWith("_") && line.endsWith("_")) {
        withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(noteText(line.substring(1, line.length - 1))) }
        return@buildAnnotatedString
    }
    var at = 0
    for (m in MARKDOWN.findAll(line)) {
        append(line.substring(at, m.range.first))
        val (bold, label, url) = m.destructured
        if (bold.isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
        else withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline)))) { append(label) }
        at = m.range.last + 1
    }
    append(line.substring(at))
}
