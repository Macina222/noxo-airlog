package pl.mzych.noxoairlog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.mzych.noxoairlog.data.Level
import pl.mzych.noxoairlog.data.Setting

class HapticsTest {
    private val fan5 = mapOf(ControlKey.FAN to Setting.Fan(Level.Fixed(5)))
    private val fan6 = mapOf(ControlKey.FAN to Setting.Fan(Level.Fixed(6)))
    private val off = mapOf(ControlKey.POWER to Setting.Power(false))

    @Test fun oneBuzzForEachThingThatHappens() {
        assertEquals(Buzz.SENT, buzz(emptyMap(), fan5, emptySet()))
        assertEquals(Buzz.SENT, buzz(fan5, fan6, emptySet()))   // another tap on +
        assertEquals(Buzz.DONE, buzz(fan6, emptyMap(), emptySet()))
        assertEquals(Buzz.FAILED, buzz(fan6, emptyMap(), setOf(ControlKey.FAN)))
        assertNull(buzz(emptyMap(), emptyMap(), setOf(ControlKey.FAN)))   // the start, or an old failure
    }

    /** "Power off" cancels the fan command: not the fan's success. */
    @Test fun cancelledIsNotConfirmed() = assertEquals(Buzz.SENT, buzz(fan5, off, emptySet()))
}
