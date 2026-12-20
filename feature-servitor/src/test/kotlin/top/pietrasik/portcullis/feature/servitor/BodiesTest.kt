package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.Metering

/** What the two settings do to an ask, on either kind of link. */
class BodiesTest {

    // Only Auto reads the link.
    @Test
    fun `auto follows the link and the other two do not`() {
        assertTrue(BodyPolicy.Auto.asks(Metering.Unmetered))
        assertFalse(BodyPolicy.Auto.asks(Metering.Metered))
        assertTrue(BodyPolicy.Always.asks(Metering.Metered))
        assertFalse(BodyPolicy.Never.asks(Metering.Unmetered))
    }

    // Compaction has no ask of its own, so it rides reasoning.
    @Test
    fun `compaction rides the reasoning setting`() {
        assertEquals(
            listOf(Ask.Thinking, Ask.Compaction),
            openingAsk(BodyPolicy.Never, BodyPolicy.Always, Metering.Metered),
        )
        assertEquals(emptyList<String>(), openingAsk(BodyPolicy.Never, BodyPolicy.Never, Metering.Unmetered))
    }

    @Test
    fun `the opening ask carries what the link and the settings allow`() {
        assertEquals(
            listOf(Ask.Tools, Ask.Thinking, Ask.Compaction),
            openingAsk(BodyPolicy.Always, BodyPolicy.Auto, Metering.Unmetered),
        )
        assertEquals(listOf(Ask.Tools), openingAsk(BodyPolicy.Always, BodyPolicy.Auto, Metering.Metered))
    }

    // Tail answers `think:` with a 400.
    @Test
    fun `a message entry is the snapshot's alone`() {
        assertTrue(Ask.isMessage(Ask.message("e1")))
        assertFalse(Ask.isMessage(Ask.call("c1")))
        assertFalse(Ask.isMessage(Ask.Thinking))
    }
}
