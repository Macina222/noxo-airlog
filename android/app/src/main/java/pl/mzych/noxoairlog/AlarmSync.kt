package pl.mzych.noxoairlog

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import pl.mzych.noxoairlog.data.ControlException
import pl.mzych.noxoairlog.data.ControlProblem
import pl.mzych.noxoairlog.data.PurifierControl

/** The phone's next alarm changed (set, moved, or it just rang): schedules on the collector can end with it. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED || !PurifierControl(context).hasKey) return
        WorkManager.getInstance(context).enqueueUniqueWork("alarm", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AlarmWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build())
    }
}

class AlarmWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val control = PurifierControl(applicationContext)
        control.syncAlarm(control.fetch())
        Result.success()
    } catch (e: ControlException) {
        // Tailscale may be off for a while. The waits get longer, about 4 hours together.
        if (e.problem == ControlProblem.COLLECTOR_AWAY && runAttemptCount < 9) Result.retry() else Result.success()
    }
}
