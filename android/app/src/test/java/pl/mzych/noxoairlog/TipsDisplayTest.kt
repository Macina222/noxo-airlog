package pl.mzych.noxoairlog

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.mzych.noxoairlog.data.AiringWindow
import pl.mzych.noxoairlog.data.InsightLevel
import java.time.LocalDateTime

class TipsDisplayTest {
    private fun window(level: InsightLevel, verdict: String) = AiringWindow(
        level, verdict, LocalDateTime.parse("2026-12-02T14:00"), LocalDateTime.parse("2026-12-02T17:00"),
        "14:00–17:00", 40.0, "Outdoor PM2.5 ~40 µg/m³",
    )

    @Test
    fun dangerVerdictHasNoTimeOrOutline() {
        val w = window(InsightLevel.DANGER, "No good airing window")
        assertEquals("No good airing window", verdictTitle(w))
        assertFalse(showsWindow(w))
    }

    @Test
    fun goodVerdictShowsItsWindow() {
        val w = window(InsightLevel.GOOD, "Best time to air")
        assertEquals("Best time to air: 14:00–17:00", verdictTitle(w))
        assertTrue(showsWindow(w))
    }

    @Test
    fun greyTileUsesThemeTextColour() {
        val themeText = Color(0xFFCAC4D0)
        assertEquals(themeText, textOn(null, themeText))
        assertEquals(Color(0xFF0B1220), textOn(10.0, themeText))
        assertEquals(Color.White, textOn(200.0, themeText))
    }

    @Test
    fun insideComparedWithOutside() {
        assertEquals(null, compareToOutside(null, 10.0))
        assertEquals("about the same as outside", compareToOutside(10.0, 11.0))
        assertEquals("8× cleaner than outside", compareToOutside(6.0, 48.0))
        assertEquals("5 µg/m³ less than outside", compareToOutside(10.0, 15.0))
        assertEquals("3× dirtier than outside", compareToOutside(30.0, 10.0))
        assertEquals("5 µg/m³ more than outside", compareToOutside(15.0, 10.0))
        assertEquals("10 µg/m³ less than outside", compareToOutside(0.4, 10.0))   // inside ~0: no silly ratio
    }
}
