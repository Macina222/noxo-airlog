package pl.mzych.noxoairlog

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.mzych.noxoairlog.data.CardTexts
import pl.mzych.noxoairlog.data.ControlException
import pl.mzych.noxoairlog.data.ControlProblem
import pl.mzych.noxoairlog.data.FULL
import pl.mzych.noxoairlog.data.FanChoice
import pl.mzych.noxoairlog.data.HALF
import pl.mzych.noxoairlog.data.Level.Auto
import pl.mzych.noxoairlog.data.Level.Fixed
import pl.mzych.noxoairlog.data.Oscillation.Range
import pl.mzych.noxoairlog.data.cardTexts
import pl.mzych.noxoairlog.data.controlMessage
import pl.mzych.noxoairlog.data.customRange
import pl.mzych.noxoairlog.data.fanDrag
import pl.mzych.noxoairlog.data.fanStep
import pl.mzych.noxoairlog.data.humidityStep
import pl.mzych.noxoairlog.data.parseControlState
import pl.mzych.noxoairlog.data.parseNow
import pl.mzych.noxoairlog.data.offAt
import pl.mzych.noxoairlog.data.timerIndex
import java.time.ZonedDateTime
import java.io.File

class ControlRulesTest {
    @Test fun fanStepsStopAtFourInNightMode() {
        assertEquals(FanChoice(4, false), fanStep(Fixed(3), 4, +1, night = true))
        assertEquals(FanChoice(null, true), fanStep(Fixed(4), 4, +1, night = true))
        // 7 in night mode: set by something else, the purifier takes it.
        assertEquals(FanChoice(null, true), fanStep(Fixed(7), 4, +1, night = true))
        assertEquals(FanChoice(4, false), fanStep(Fixed(7), 4, -1, night = true))
    }

    @Test fun fanStepsEndAtOneAndTen() {
        assertEquals(FanChoice(5, false), fanStep(Fixed(4), 4, +1, night = false))
        assertEquals(FanChoice(null, false), fanStep(Fixed(10), 4, +1, night = false))
        assertEquals(FanChoice(null, false), fanStep(Fixed(1), 4, -1, night = false))
    }

    @Test fun fanStepLeavesAutoWithTheLastSpeed() {
        assertEquals(FanChoice(6, false), fanStep(Auto, 6, +1, night = false))
        assertEquals(FanChoice(4, false), fanStep(Auto, 6, -1, night = true))
        assertEquals(FanChoice(6, false), fanStep(null, 6, +1, night = false))
    }

    @Test fun fanDragStopsAtFourInNightMode() {
        assertEquals(FanChoice(4, true), fanDrag(Fixed(3), 8, night = true))
        assertEquals(FanChoice(4, false), fanDrag(Fixed(3), 4, night = true))
        assertEquals(FanChoice(8, false), fanDrag(Fixed(3), 8, night = false))
        // Asked for more than 7: 4 would slow it down.
        assertEquals(FanChoice(null, true), fanDrag(Fixed(7), 8, night = true))
        assertEquals(FanChoice(2, false), fanDrag(Fixed(7), 2, night = true))
    }

    @Test fun humiditySteps() {
        assertEquals(55, humidityStep(Fixed(50), on = true, last = 60, delta = +1))
        assertEquals(70, humidityStep(Fixed(70), on = true, last = 60, delta = +1))
        assertEquals(30, humidityStep(Fixed(30), on = true, last = 60, delta = -1))
        assertEquals(60, humidityStep(Auto, on = true, last = 60, delta = +1))
        assertEquals(60, humidityStep(Fixed(50), on = false, last = 60, delta = -1))
    }

    @Test fun timerStepIsNotShorterThanTheTimeLeft() =
        assertEquals(listOf(0, 1, 6, 13), listOf(0, 14, 119, 540).map(::timerIndex))

    @Test fun customRangeIsOnTheGridAndAtLeast30Wide() {
        assertEquals(Range(95, 215), customRange(95f, 215f))
        assertEquals(Range(95, 275), customRange(90f, 270f))
        assertEquals(Range(95, 125), customRange(95f, 125f))
        assertNull(customRange(95f, 115f))
    }

    // ── texts ──

    private fun texts(json: String) = cardTexts(parseControlState(JSONObject(json)))

    @Test fun textsOfTheState() {
        assertEquals(CardTexts(true, "Auto", "Off", "Auto", "Breeze", "Off", "Front"), texts("""{"power": true, "fan": "auto",
            "night": false, "humidifier": true, "humidity": "auto", "oscillation": "breeze", "timer": 0, "airflow": "front"}"""))
        assertEquals(CardTexts(false, "4", "On", "50%", "45°", "45 min", "Back"), texts("""{"power": false, "fan": 4,
            "night": true, "humidifier": true, "humidity": 50, "oscillation": 45, "timer": 45, "airflow": "back"}"""))
        assertEquals("Off", texts("""{"humidifier": false, "humidity": 50}""").humidifier)
        assertEquals(CardTexts(null, "—", "—", "—", "—", "—", null), texts("{}"))
    }

    @Test fun textsOfOscillation() {
        fun of(v: String) = texts("""{"oscillation": $v}""").oscillation
        assertEquals("Off", of("\"off\""))
        assertEquals("180°", of("[${HALF.from}, ${HALF.to}]"))
        assertEquals("350°", of("[${FULL.from}, ${FULL.to}]"))
        assertEquals("95–215°", of("[95, 215]"))
        assertEquals("Facing 150°", of("[150, 150]"))
    }

    @Test fun timerSaysWhenItTurnsOff() {
        val evening = ZonedDateTime.parse("2026-12-28T22:40:00+01:00[Europe/Warsaw]")
        assertEquals("(23:25)", offAt(45, evening))
        assertEquals("(07:40)", offAt(540, evening))
        // The clocks go back at 3:00 that night.
        assertEquals("(02:30)", offAt(120, ZonedDateTime.parse("2026-10-25T01:30:00+02:00[Europe/Warsaw]")))
    }

    @Test fun textsOfTheTimer() {
        fun of(v: Int) = texts("""{"timer": $v}""").timer
        assertEquals("1 h", of(60))
        assertEquals("1 h 59 min", of(119))
    }

    @Test fun textsWithoutControl() {
        val json = JSONObject(File("src/main/assets/demo/now.json").readText())
        val state = json.getJSONObject("state")
        fun with(vararg set: Pair<String, Any?>): CardTexts {
            set.forEach { (k, v) -> state.put(k, v ?: JSONObject.NULL) }
            return cardTexts(parseNow(json))
        }
        json.getJSONObject("climate").put("target_humidity_pct", 50)
        assertEquals(CardTexts(true, "Auto", "Off", "50%", "120°", null, "Front"), with("power" to "ON", "fan_speed" to "AUTO",
            "night_mode" to false, "night_mode_raw" to "OFF", "humidifier_enabled" to true, "auto_humidity" to false,
            "oscillation" to "custom 120°", "airflow" to "front"))
        assertEquals(CardTexts(false, "4", "On", "Off", "Breeze", null, "Back"), with("power" to "OFF", "fan_speed" to "0004",
            "night_mode" to true, "night_mode_raw" to "ON", "humidifier_enabled" to false, "oscillation" to "breeze", "airflow" to "back"))
        val unknown = with("fan_speed" to "—", "night_mode_raw" to "", "oscillation" to null, "airflow" to null)
        assertEquals(listOf("—", "—", "—", null), unknown.run { listOf(fan, night, oscillation, airflow) })
        assertEquals("Auto", with("humidifier_enabled" to true, "auto_humidity" to true).humidifier)
        assertEquals("Off", with("oscillation" to "off").oscillation)
        assertEquals("45°", with("oscillation" to "45°").oscillation)
    }

    @Test fun everyProblemHasASentence() {
        fun of(p: ControlProblem) = controlMessage(ControlException(p, "the purifier is off, turn it on first"))
        val expected = mapOf(
            ControlProblem.COLLECTOR_AWAY to "Can't reach the collector. Check that Tailscale is on.",
            ControlProblem.NO_TAILSCALE to "Control works only over Tailscale. Turn it on, and use the collector's Tailscale address in Settings.",
            ControlProblem.PURIFIER_AWAY to "The collector can't reach the purifier right now.",
            ControlProblem.NOT_CONFIRMED to "The purifier didn't confirm the change.",
            ControlProblem.NOT_PAIRED to "This phone is no longer paired.",
            ControlProblem.PAIRING_EXPIRED to "The time ran out.",
            ControlProblem.COLLECTOR_TOO_OLD to "Update the collector to control the purifier.",
            ControlProblem.DEMO to "Demo mode has no purifier to control.",
            ControlProblem.FAILED to "Something went wrong on the collector.",
        )
        for (p in ControlProblem.entries) assertEquals(p.name, expected[p] ?: "The purifier is off, turn it on first.", of(p))
    }
}
