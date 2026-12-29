package pl.mzych.noxoairlog

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import pl.mzych.noxoairlog.data.Setting

internal enum class Buzz { SENT, DONE, FAILED }

/** What just happened to the commands: [before] and [now] are the ones on their way ([ControlModel.pending]). */
internal fun buzz(before: Map<ControlKey, Setting>, now: Map<ControlKey, Setting>, failed: Set<ControlKey>): Buzz? {
    val finished = before.keys - now.keys
    return when {
        now.any { (key, setting) -> before[key] != setting } -> Buzz.SENT   // also when "power off" cancels the others
        finished.any { it in failed } -> Buzz.FAILED
        finished.isNotEmpty() -> Buzz.DONE
        else -> null
    }
}

/** Felt wherever the purifier is controlled from: a command was sent, the purifier confirmed it, or it failed. */
@Composable
fun ControlHaptics(model: ControlModel) {
    val haptics = LocalHapticFeedback.current
    var before by remember { mutableStateOf(model.pending) }
    LaunchedEffect(model.pending) {
        val buzz = buzz(before, model.pending, model.failures.keys)
        before = model.pending
        haptics.performHapticFeedback(when (buzz) {
            Buzz.SENT -> HapticFeedbackType.ContextClick
            Buzz.DONE -> HapticFeedbackType.Confirm
            Buzz.FAILED -> HapticFeedbackType.Reject
            null -> return@LaunchedEffect
        })
    }
}

/** A tick for every step of a slider; [step] = null while it is not dragged. */
@Composable
internal fun SliderTicks(step: Any?) {
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(step) { if (step != null) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) }
}
