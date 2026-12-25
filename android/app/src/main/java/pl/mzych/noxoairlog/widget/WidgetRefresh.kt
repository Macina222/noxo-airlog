package pl.mzych.noxoairlog.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.annotation.Keep
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.DailyReport
import pl.mzych.noxoairlog.data.History
import pl.mzych.noxoairlog.data.HistoryStore
import pl.mzych.noxoairlog.data.Maintenance
import pl.mzych.noxoairlog.data.NowData
import pl.mzych.noxoairlog.data.REPORT_ZONE
import pl.mzych.noxoairlog.data.TankNotes
import pl.mzych.noxoairlog.data.buildDailyReport
import pl.mzych.noxoairlog.data.fetchHistory
import pl.mzych.noxoairlog.data.fetchNow
import pl.mzych.noxoairlog.data.fetchTankNotes
import pl.mzych.noxoairlog.data.predictMaintenance
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** The widgets' last values. Compose state, so a widget that is being drawn picks up changes. */
object WidgetStore {
    var snapshot by mutableStateOf<WidgetSnapshot?>(null)
        private set
    var refreshing by mutableStateOf(false)

    private fun file(context: Context) = File(context.filesDir, "widgets.json")

    /** Reads the saved values once per process. */
    suspend fun load(context: Context) {
        if (snapshot != null) return
        val saved = withContext(Dispatchers.IO) { file(context).takeIf { it.exists() }?.readText()?.let(::parseSnapshot) }
        if (snapshot == null) snapshot = saved
    }

    /** Stores new values and redraws the widgets. Null [maintenance] / [report] keep the old ones. */
    suspend fun save(context: Context, now: NowData, history: History, maintenance: Maintenance?, report: DailyReport?) {
        load(context)
        val new = buildSnapshot(now, history, maintenance, report, snapshot, AppSettings.demoMode, System.currentTimeMillis() / 1000,
            AppSettings.tempComfort, now.temperatureC?.let { AppSettings.optimalHumidity(it) } ?: AppSettings.humBand)
        snapshot = new
        withContext(Dispatchers.IO) { file(context).writeText(new.toJson()) }
        redraw(context)
    }

    suspend fun redraw(context: Context) = WIDGETS.forEach { it.updateAll(context) }
}

private val RECEIVERS = listOf(NowWidgetReceiver::class.java, StateWidgetReceiver::class.java,
    GoodTodayWidgetReceiver::class.java, ReportWidgetReceiver::class.java)

private fun placed(context: Context): List<Class<*>> =
    RECEIVERS.filter { AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, it)).isNotEmpty() }

private const val PERIODIC = "widgets"
private const val ONCE = "widgets-once"

/** Refresh every 30 min while any widget is on the home screen ([WidgetWorker] stops itself after the last one). */
fun scheduleWidgetRefresh(context: Context) {
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<WidgetWorker>(30, TimeUnit.MINUTES).build())
}

/** Refresh right now: the button, or a widget just added. */
fun refreshWidgetsNow(context: Context) {
    WorkManager.getInstance(context).enqueueUniqueWork(ONCE, ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<WidgetWorker>().addTag(ONCE).setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build())
}

/** Downloads the readings once for all widgets. */
class WidgetWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val widgets = placed(applicationContext)
        if (widgets.isEmpty()) {
            WorkManager.getInstance(applicationContext).cancelUniqueWork(PERIODIC)
            return Result.success()
        }
        val ok = try {
            if (AppSettings.collectorSet) fetch(needHistory = widgets.any { it != NowWidgetReceiver::class.java })
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false   // unreachable collector: the old values stay
        } finally {
            withContext(NonCancellable) {
                WidgetStore.refreshing = false
                WidgetStore.redraw(applicationContext)   // also on failure: old values turn grey
            }
        }
        // A phone just waking up may not have its network yet: one more try. The button's user can tap again.
        return if (!ok && ONCE !in tags && runAttemptCount == 0) Result.retry() else Result.success()
    }

    private suspend fun fetch(needHistory: Boolean) {
        val now = fetchNow()
        // The small charts are a bonus, like on Now.
        val history = runCatching { fetchHistory() }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
        if (!needHistory) return WidgetStore.save(applicationContext, now, history, null, null)
        HistoryStore.sync(applicationContext)
        val rows = HistoryStore.readings(applicationContext)
        val notes = runCatching { fetchTankNotes() }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        val (maintenance, report) = withContext(Dispatchers.Default) {
            predictMaintenance(rows, notes ?: TankNotes()) to buildDailyReport(rows, LocalDate.now(REPORT_ZONE), AppSettings.thresholds)
        }
        WidgetStore.save(applicationContext, now, history, maintenance, report)
    }
}

/** The refresh button on every widget. Glance creates it by name; without @Keep the release build drops its constructor. */
@Keep
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetStore.refreshing = true
        WidgetStore.redraw(context)
        refreshWidgetsNow(context)
    }
}
