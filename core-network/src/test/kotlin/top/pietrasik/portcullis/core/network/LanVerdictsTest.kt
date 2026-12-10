package top.pietrasik.portcullis.core.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LanVerdictsTest {

    private val home = Any()
    private val elsewhere = Any()

    @Test
    fun `a verdict is only reported for the network it was made on`() {
        val verdicts = LanVerdicts()
        verdicts.record(home, true)

        assertTrue(verdicts.lookup(home)!!)
        assertNull(verdicts.lookup(elsewhere))
    }

    @Test
    fun `a new probe replaces the old verdict wholesale`() {
        val verdicts = LanVerdicts()
        verdicts.record(home, true)
        verdicts.record(elsewhere, false)

        assertFalse(verdicts.lookup(elsewhere)!!)
        assertNull(verdicts.lookup(home))
    }

    @Test
    fun `an unprobed network has no verdict`() {
        assertNull(LanVerdicts().lookup(home))
    }
}