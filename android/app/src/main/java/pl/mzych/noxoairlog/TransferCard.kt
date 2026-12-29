package pl.mzych.noxoairlog

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.ImportExport
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.ControlException
import pl.mzych.noxoairlog.data.ExportInfo
import pl.mzych.noxoairlog.data.HistoryStore
import pl.mzych.noxoairlog.data.NotesStore
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.TransferException
import pl.mzych.noxoairlog.data.copyPicked
import pl.mzych.noxoairlog.data.downloadExport
import pl.mzych.noxoairlog.data.importMessage
import pl.mzych.noxoairlog.data.readExport
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

private fun ExportInfo.text(): String {
    fun day(t: Long) = DAY.format(Instant.ofEpochSecond(t).atZone(REPORT_ZONE))
    return "%,d readings, %s – %s".format(Locale.ENGLISH, readings, day(first), day(last))
}

private fun count(n: Int, one: String) = "%,d %s".format(Locale.ENGLISH, n, if (n == 1) one else one + "s")

/** Settings → History: the whole history as a file, to move it to another collector (data/HistoryTransfer.kt). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HistoryCard(nowModel: NowModel, controlModel: ControlModel) {
    if (AppSettings.demoMode || !AppSettings.collectorSet) return
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<ExportInfo?>(null) }
    val exportFile = remember { File(context.cacheDir, "export.zip") }
    val importFile = remember { File(context.cacheDir, "import.zip") }

    /** One thing at a time, with its text on the card. */
    fun run(text: String, block: suspend () -> Unit) {
        busy = text
        done = null
        problem = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: TransferException) {
                problem = e.message
            } catch (e: ControlException) {
                problem = importMessage(e)
            } finally {
                busy = null
            }
        }
    }

    fun save(uri: Uri) = run("Saving…") {
        withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openOutputStream(uri, "wt")!!.use { out -> exportFile.inputStream().use { it.copyTo(out) } }
            } catch (_: Exception) {   // whatever the app that keeps the file throws
                throw TransferException("Couldn't save the file.")
            } finally {
                exportFile.delete()
            }
        }
        done = "Export saved."
    }

    fun check(uri: Uri) = run("Checking the file…") {
        picked = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(uri)!!.use { copyPicked(it, importFile) }
            } catch (e: TransferException) {
                throw e
            } catch (_: Exception) {
                throw TransferException("Couldn't open the file.")
            }
            readExport(importFile)
        }
    }

    // Leaving Settings doesn't stop it: the collector would finish anyway, and this phone would miss the older readings.
    fun import() = run("Importing… this can take a few minutes") {
        withContext(NonCancellable) {
            val result = controlModel.control.importHistory(importFile)
            picked = null
            importFile.delete()
            busy = "Downloading the history to this phone…"
            NotesStore.refresh(context)
            try {
                HistoryStore.addOlder(context)
            } catch (_: Exception) {
                throw TransferException("Imported, but this phone couldn't download the history. Import the same file again to retry.")
            } finally {
                nowModel.refresh()
            }
            done = if (result.added == 0 && result.notes == 0) "This collector already had everything from this export."
                else "Added ${count(result.added, "reading")} and ${count(result.notes, "note")}."
        }
    }

    val saveAs = rememberLauncherForActivityResult(CreateDocument("application/zip")) { uri ->
        if (uri != null) save(uri) else exportFile.delete()
    }
    val open = rememberLauncherForActivityResult(OpenDocument()) { uri -> if (uri != null) check(uri) }

    SettingsCard(Icons.Rounded.ImportExport, "History",
        "Export saves all your readings and notes in one file, as a backup or to move them to another collector. " +
            "Import adds them to the collector this phone is connected to. Nothing is added twice.") {
        val chosen = picked
        if (busy != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LoadingIndicator(Modifier.size(24.dp))
                Text(busy.orEmpty(), style = MaterialTheme.typography.bodyMedium)
            }
        } else if (chosen != null) {
            Text(chosen.text(), style = MaterialTheme.typography.titleSmall)
            Text("They will be added to ${AppSettings.collectorUrl.substringAfter("://")}. Readings it already has stay as they are.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = ::import) { Text("Add to this collector") }
                TextButton(onClick = { picked = null; importFile.delete() }) { Text("Cancel") }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    run("Preparing the export…") {
                        downloadExport(exportFile)
                        saveAs.launch("noxo-airlog-${LocalDate.now()}.zip")
                    }
                }) { ButtonLabel(Icons.Rounded.FileUpload, "Export") }
                // Some file apps don't know a ZIP's type; readExport refuses everything else.
                FilledTonalButton(onClick = { open.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) {
                    ButtonLabel(Icons.Rounded.FileDownload, "Import")
                }
            }
        }
        done?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        problem?.let { Problem(it) }
    }
}

@Composable
private fun ButtonLabel(icon: ImageVector, text: String) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
    Text(text, modifier = Modifier.padding(start = 8.dp))
}
