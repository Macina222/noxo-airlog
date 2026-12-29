package pl.mzych.noxoairlog

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.ControlState
import pl.mzych.noxoairlog.data.LimitsStep.ADOPT
import pl.mzych.noxoairlog.data.LimitsStep.NONE
import pl.mzych.noxoairlog.data.LimitsStep.SEND
import pl.mzych.noxoairlog.data.NowData
import pl.mzych.noxoairlog.data.limitsStep
import pl.mzych.noxoairlog.data.lowerTarget
import pl.mzych.noxoairlog.data.manualFan
import pl.mzych.noxoairlog.data.ongoingSpike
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
    // ── a spike with a manual fan ──

    private val limits = mapOf("pm25" to 15.0, "voc" to 4.0)

    private fun air(age: Int = 30, vararg values: Pair<String, Double>): NowData {
        val now = parseNow(JSONObject(File("src/main/assets/demo/now.json").readText()))
        return now.copy(ageSeconds = age, pollutants = now.pollutants.map { it.copy(value = values.toMap()[it.key] ?: 1.0) })
    }

    @Test fun spikeIsTheWorstSensorAboveItsLimitForSixMinutes() {
        val now = air(30, "pm25" to 20.0, "voc" to 8.0)
        val history = mapOf("pm25" to listOf(1.0, 20.0, 20.0, 20.0), "voc" to listOf(8.0, 8.0, 8.0))
        assertEquals("voc", ongoingSpike(now, history, limits)?.key)
        assertEquals("pm25", ongoingSpike(now, history + ("voc" to listOf(8.0, null, 8.0)), limits)?.key)
        assertNull(ongoingSpike(now, mapOf("pm25" to listOf(1.0, 20.0, 20.0)), limits))
        assertNull("back below the limit", ongoingSpike(air(30, "pm25" to 14.0), history, limits))
        assertNull("old reading", ongoingSpike(air(3600, "pm25" to 20.0, "voc" to 8.0), history, limits))
        assertNull(ongoingSpike(null, history, limits))
    }

    @Test fun autoIsOfferedOnlyForAManualFan() {
        assertEquals(3, manualFan(ControlState(power = true, fan = Fixed(3))))
        for (s in listOf(null, ControlState(power = true, fan = Auto), ControlState(power = true, fan = Fixed(10)),
            ControlState(power = false, fan = Fixed(3)), ControlState(fan = Fixed(3)))) assertNull(manualFan(s))
    }

    @Test fun humidifierTargetIsTooHighFromTheNextStep() {
        fun target(pct: Double, on: Boolean = true) = air().let { it.copy(targetHumidityPct = pct, device = it.device.copy(humidifierOn = on)) }
        assertEquals(50, lowerTarget(target(60.0), 49.0))
        assertNull(lowerTarget(target(50.0), 49.0))
        assertNull(lowerTarget(target(60.0, on = false), 49.0))
    }

    // ── shared alert limits ──

    @Test fun theLastChangeOfTheLimitsWins() {
        val def = AppSettings.DEFAULT_THRESHOLDS
        val a = def + ("pm25" to 10.0)
        val b = def + ("pm25" to 20.0)
        for ((step, case) in listOf(
            NONE to Triple(def, null, emptyMap()),      // limits written by hand in notify_config.json stay
            SEND to Triple(a, null, emptyMap()),        // changed before the collector could share them
            ADOPT to Triple(a, null, b),                // a phone that joins
            ADOPT to Triple(a, a, b),                   // changed on another phone
            SEND to Triple(b, a, a),                    // changed here
            SEND to Triple(def, a, a),                  // reset here
            SEND to Triple(a, a, emptyMap()),           // a new collector
            NONE to Triple(a, a, a),
        )) assertEquals("$case", step, limitsStep(case.first, case.second, case.third))
    }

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
