package pl.mzych.noxoairlog

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.ControlException
import pl.mzych.noxoairlog.data.ControlInfo
import pl.mzych.noxoairlog.data.ControlProblem
import pl.mzych.noxoairlog.data.ControlState
import pl.mzych.noxoairlog.data.LimitsStep
import pl.mzych.noxoairlog.data.NotificationSettings
import pl.mzych.noxoairlog.data.PairedPhone
import pl.mzych.noxoairlog.data.PurifierControl
import pl.mzych.noxoairlog.data.QuickTile
import pl.mzych.noxoairlog.data.Schedule
import pl.mzych.noxoairlog.data.Setting
import pl.mzych.noxoairlog.data.controlMessage
import pl.mzych.noxoairlog.data.isOn
import pl.mzych.noxoairlog.data.limitsStep
import pl.mzych.noxoairlog.data.switchSetting

/** One command at a time per key: a new one replaces the last. */
enum class ControlKey { POWER, FAN, AIRFLOW, NIGHT, HUMIDIFIER, OSCILLATION, TIMER }

/** What a tile that controls switches; null for the others. */
val QuickTile.key: ControlKey? get() = when (this) {
    QuickTile.POWER -> ControlKey.POWER
    QuickTile.FAN_AUTO -> ControlKey.FAN
    QuickTile.NIGHT_MODE -> ControlKey.NIGHT
    QuickTile.HUMIDIFIER_SWITCH -> ControlKey.HUMIDIFIER
    QuickTile.OSCILLATION -> ControlKey.OSCILLATION
    else -> null
}

/** Purifier control as the State tab and Settings see it. Lives in [DysonApp], like [NowModel]. */
class ControlModel(val control: PurifierControl, private val scope: CoroutineScope, val stepDelayMs: Long = 600) {
    /** null = not known (yet), or the collector can't be reached. */
    var info by mutableStateOf<ControlInfo?>(null)
        private set
    /** Why [info] is null; null while it is not known yet. */
    var problem by mutableStateOf<ControlException?>(null)
        private set
    /** Phones that may control the purifier; null until [loadPhones]. */
    var phones by mutableStateOf<List<PairedPhone>?>(null)
        private set
    /** Sent or about to be, not confirmed yet. */
    var pending by mutableStateOf<Map<ControlKey, Setting>>(emptyMap())
        private set
    /** Why the last command on a key failed. */
    var failures by mutableStateOf<Map<ControlKey, String>>(emptyMap())
        private set

    /** What the purifier confirmed; null = no control right now, so the cards only show /api/now. */
    val state: ControlState? get() = info?.takeIf { it.supported && it.connected && it.paired }?.state

    /** Why a phone that could control the purifier can't right now. */
    val away: String?
        get() = when {
            !control.hasKey -> null
            info?.connected == false -> controlMessage(ControlException(ControlProblem.PURIFIER_AWAY, ""))
            else -> problem?.let(::controlMessage)
        }

    /** Fan and oscillation commands turn the purifier on by themselves, so while it is off, or about to be, only the power button works. */
    val usable: Boolean get() = state?.power != false && pending[ControlKey.POWER] != Setting.Power(false)

    /** Shown since the last refresh or longer: gone at the next one. */
    private var oldFailures = emptySet<ControlKey>()
    private val jobs = mutableMapOf<ControlKey, Job>()
    /** Around every request, so that an older answer can't overwrite a newer state. */
    private val oneRequest = Mutex()

    suspend fun refresh() = oneRequest.withLock {
        try {
            info = control.fetch()
            problem = null
            savedNotifications = info?.notifications
            failures = failures - oldFailures
            oldFailures = failures.keys
            if (oldNotificationsError) notificationsError = null
            oldNotificationsError = notificationsError != null
            syncAlarm()
        } catch (e: ControlException) {
            info = null
            problem = e
        }
        declined = control.pairingDeclined
    }

    /** When this fails, nothing else has to: the next refresh sends the alarm again. */
    private suspend fun syncAlarm() {
        try {
            info = control.syncAlarm(info!!)
        } catch (e: ControlException) {
            if (e.problem == ControlProblem.NOT_PAIRED) unpaired()
        }
    }

    private var declined by mutableStateOf(control.pairingDeclined)

    /** Only when pairing can work: not in demo mode, with an old collector, another model, or a purifier that is away. */
    val showPairCard: Boolean
        get() = info?.let { it.supported && it.connected && !it.paired } == true && !declined && !later

    /** Until the app is started again. */
    fun pairLater() { later = true }

    /** Pairing is then only in Settings. */
    fun declinePairing() {
        control.pairingDeclined = true
        declined = true
    }

    suspend fun paired() {
        later = false
        failures = emptyMap()   // "no longer paired"
        refresh()
    }

    /** [delayMs]: wait for more taps on − and + first, and send only the last value. */
    fun send(key: ControlKey, setting: Setting, delayMs: Long = 0) {
        if (setting == Setting.Power(false)) {   // the other commands would turn the purifier on again
            jobs.values.forEach { it.cancel() }
            pending = emptyMap()
        }
        jobs[key]?.cancel()
        failures = failures - key
        oldFailures = oldFailures - key
        pending = pending + (key to setting)
        jobs[key] = scope.launch {
            delay(delayMs)
            // On its way it can't be taken back, so what the purifier confirms counts even when a newer command replaced this one.
            val failure = oneRequest.withLock { withContext(NonCancellable) { sendNow(setting) } }
            ensureActive()   // replaced: the newer command reports its own result
            pending = pending - key
            if (failure != null) failures = failures + (key to failure)
        }
    }

    /** Tiles that control are only offered and shown on a paired phone. */
    val hasControls: Boolean get() = control.hasKey && info?.paired != false && !AppSettings.demoMode

    /** A tap on a tile that controls. */
    fun switch(tile: QuickTile) {
        val key = tile.key ?: return
        val on = !isOn(tile, state, pending[key])
        switchSetting(tile, on, state?.night == true, control.lastFan, control.lastOscillation)?.let { send(key, it) }
    }

    /** Returns the problem to show, or null. */
    private suspend fun sendNow(setting: Setting): String? = try {
        val before = state
        val after = control.send(setting)
        control.remember(before, setting)
        info = info?.copy(state = after)
        null
    } catch (e: ControlException) {
        if (e.problem == ControlProblem.NOT_PAIRED) unpaired()
        controlMessage(e)
    }

    private fun unpaired() {
        info = info?.copy(paired = false, state = null)
        phones = null
        savedNotifications = null
    }

    /** true = the limits are the same here and on the collector, or can't be; false = try again later. */
    suspend fun syncLimits(): Boolean = oneRequest.withLock {
        val shared = info?.takeIf { it.paired }?.limits ?: return true
        val mine = AppSettings.thresholds
        val agreed = when (limitsStep(mine, control.agreedLimits, shared)) {
            LimitsStep.SEND -> try {
                control.sendLimits(mine).also { info = info?.copy(limits = it) }
            } catch (e: ControlException) {
                if (e.problem == ControlProblem.NOT_PAIRED) unpaired()
                return e.problem == ControlProblem.NOT_PAIRED
            }
            LimitsStep.ADOPT -> shared.also(AppSettings::adoptThresholds)
            LimitsStep.NONE -> mine.takeIf { it == shared }
        }
        if (agreed != null) control.agreedLimits = agreed
        true
    }

    /** As the collector has them; kept while it can't be reached. */
    private var savedNotifications by mutableStateOf<NotificationSettings?>(null)
    /** On their way, in order. */
    private var notificationChanges by mutableStateOf<List<(NotificationSettings) -> NotificationSettings>>(emptyList())

    /** With the changes on their way; null = not known yet, not paired, or an older collector. */
    val notifications: NotificationSettings? get() = savedNotifications?.let { notificationChanges.fold(it) { s, change -> change(s) } }
    /** Why the last change was not saved. */
    var notificationsError by mutableStateOf<String?>(null)
        private set
    /** Shown since the last refresh or longer, as in [oldFailures]. */
    private var oldNotificationsError = false

    fun changeNotifications(change: (NotificationSettings) -> NotificationSettings) {
        notificationsError = null
        oldNotificationsError = false
        notificationChanges = notificationChanges + change
        scope.launch {
            oneRequest.withLock {
                withContext(NonCancellable) {
                    try {
                        savedNotifications?.let { savedNotifications = control.sendNotifications(change(it)) }
                    } catch (e: ControlException) {
                        if (e.problem == ControlProblem.NOT_PAIRED) unpaired()
                        notificationsError = controlMessage(e)
                    }
                    notificationChanges = notificationChanges - change
                }
            }
        }
    }

    /** null = none can be made: not paired, or the collector is older or can't be reached. */
    val schedules: List<Schedule>? get() = info?.takeIf { it.paired }?.schedules

    /** Returns the problem to show, or null. */
    suspend fun saveSchedule(schedule: Schedule): String? = changeSchedules { control.saveSchedule(it, schedule) }

    /** Returns the problem to show, or null. */
    suspend fun deleteSchedule(id: String): String? = changeSchedules { control.deleteSchedule(it, id) }

    private suspend fun changeSchedules(request: suspend (ControlInfo) -> ControlInfo): String? = oneRequest.withLock {
        val before = info ?: return@withLock "The collector can't be reached."
        try {
            info = request(before)
            syncAlarm()
            null
        } catch (e: ControlException) {
            if (e.problem == ControlProblem.NOT_PAIRED) unpaired()
            controlMessage(e)
        }
    }

    /** Returns the problem to show, or null. */
    suspend fun loadPhones(): String? = changePhones { control.phones() }

    /** Returns the problem to show, or null. */
    suspend fun remove(phone: PairedPhone): String? = changePhones { control.removePhone(phone) }.also {
        if (it == null && phone.thisPhone) {
            unpaired()
            declined = true
        }
    }

    private suspend fun changePhones(request: suspend () -> List<PairedPhone>): String? = oneRequest.withLock {
        try {
            phones = request()
            null
        } catch (e: ControlException) {
            if (e.problem == ControlProblem.NOT_PAIRED) unpaired()
            controlMessage(e)
        }
    }

    companion object {
        /** Not in the model: a new activity, e.g. after a change of the text size, makes a new one. */
        private var later by mutableStateOf(false)

        internal fun forgetLater() { later = false }
    }
}

@Composable
fun rememberControlModel(): ControlModel {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val model = remember { ControlModel(PurifierControl(context), scope) }
    // Once at the start, whichever tab is open: another phone may have changed the alert limits.
    LaunchedEffect(AppSettings.collectorUrl) { if (model.control.hasKey) model.refresh() }
    LaunchedEffect(AppSettings.thresholds, model.info?.limits) {
        delay(LIMITS_DELAY_MS)
        while (!model.syncLimits()) delay(CONTROL_REFRESH_MS)
    }
    return model
}

private const val LIMITS_DELAY_MS = 5_000L   // Settings saves while typing: "1" on the way to "15" is not a limit

private const val CONTROL_REFRESH_MS = 30_000L   // as in NowModel

/** The pager also keeps the tabs next to the open one composed, so a tab asks only while it is [visible]. */
@Composable
fun RefreshControls(controls: ControlModel, visible: Boolean, retryCount: Int) =
    LaunchedEffect(visible, retryCount, AppSettings.collectorUrl, AppSettings.demoMode) {
        while (visible) {
            controls.refresh()
            delay(CONTROL_REFRESH_MS)
        }
    }
