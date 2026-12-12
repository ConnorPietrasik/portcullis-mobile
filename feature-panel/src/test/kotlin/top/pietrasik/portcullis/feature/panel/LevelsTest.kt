package top.pietrasik.portcullis.feature.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.Test

class LevelsTest {

    // The two screens are read by the same person, so a card that is HOT in the browser has to be
    // hot here too. The web's fractions, pinned at the numbers that matter.
    @Test
    fun `a reading is judged against its own scale`() {
        assertEquals(Tone.Fine, Levels.ram.tone(0.5))
        assertEquals(Tone.Warn, Levels.ram.tone(0.85))
        assertEquals(Tone.Crit, Levels.ram.tone(0.95))

        // The same 95° is a warning on a card with a junction and a throttle on one without.
        assertEquals(Tone.Warn, Levels.junction.tone(95.0))
        assertEquals(Tone.Crit, Levels.edge.tone(95.0))
    }

    @Test
    fun `nothing to read is a dash rather than a colour`() {
        assertNull(Levels.cpuUse.tone(null))
        assertNull(Levels.cpuTemp.tone(Double.NaN))
    }

    // Swap goes amber early because a box that is swapping is already in trouble, and load per core
    // goes red past 1.0 — which is off the end of the bar, so it paints no crit zone.
    @Test
    fun `the zones a bar paints are the ones that fit on it`() {
        assertEquals(listOf(Span(0.80, 0.90, crit = false), Span(0.90, 1.0, crit = true)), Levels.disk.spans())
        assertEquals(listOf(Span(0.85, 1.0, crit = false)), Levels.loadPerCore.spans())
    }

    // A footnote that says "warns at 0.78" is not a footnote.
    @Test
    fun `the threshold is quoted as the reading, not as a fraction of its peak`() {
        assertEquals("78\u00B0C", degrees(Levels.cpuTemp.warnAt()))
        assertEquals("90.2\u00B0C", degrees(Levels.memTemp.warnAt()))
    }
}
