package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.feature.servitor.models.Msg

/** The two things a part's label decides: what the phone asks for, and what it draws. */
class PanelsTest {

    // Open is the default, so a transcript reads whole until someone shuts a part of it.
    @Test
    fun `a panel nobody has folded draws what it holds`() {
        assertTrue(Panels().shown("m1/0"))
    }

    // Folding touches drawing only, not the ask.
    @Test
    fun `a fold takes the ask nowhere`() {
        val panels = Panels()
        panels.fold("m1/0")
        assertFalse(panels.shown("m1/0"))
        assertEquals(emptySet<String>(), panels.entries)

        panels.fold("m1/0")
        assertTrue(panels.shown("m1/0"))
    }

    // A body the phone does not hold arrives only on the ask, and an entry bought twice is one entry.
    @Test
    fun `a tap on a part with nothing in it buys its entry`() {
        val panels = Panels()
        panels.buy(Ask.message("e1"))
        panels.buy(Ask.message("e1"))
        assertEquals(setOf(Ask.message("e1")), panels.entries)
    }

    // A fork swaps the branch: its ask and fold state go with the old one.
    @Test
    fun `a reset drops the ask and the folds`() {
        val panels = Panels()
        panels.buy(Ask.message("e1"))
        panels.fold("m1/0")
        assertFalse(panels.shown("m1/0"))

        panels.reset()

        assertEquals(emptySet<String>(), panels.entries)
        assertTrue(panels.shown("m1/0"))
    }

    // A row the phone minted names no entry, and there is nothing for a tap to do about it.
    @Test
    fun `no entry is no tap`() {
        val panels = Panels()
        panels.buy(null)
        assertEquals(emptySet<String>(), panels.entries)
    }

    // Reasoning key is its ordinal, which survives the live-to-server id swap.
    @Test
    fun `a reasoning part keeps its key when its row's id changes`() {
        val live = listOf(
            Row("live-0", Msg.Role.assistant, listOf(Part(kind = PartKind.Reasoning, body = "thinking"))),
        )
        val settled = listOf(
            Row("m1", Msg.Role.assistant, listOf(Part(kind = PartKind.Reasoning, body = "thinking"))),
        )
        val liveKey = partKey(live.single(), 0, live.single().parts.single(), reasoningOrdinals(live).getValue("live-0" to 0))
        val settledKey = partKey(settled.single(), 0, settled.single().parts.single(), reasoningOrdinals(settled).getValue("m1" to 0))
        assertEquals(liveKey, settledKey)
    }

    @Test
    fun `reasoning ordinals count across rows and skip other kinds`() {
        val rows = listOf(
            Row(
                "m1", Msg.Role.assistant,
                listOf(Part(kind = PartKind.Prose, body = "hi"), Part(kind = PartKind.Reasoning, body = "one")),
            ),
            Row(
                "m2", Msg.Role.assistant,
                listOf(
                    Part(kind = PartKind.Call, toolCallId = "c1"),
                    Part(kind = PartKind.Reasoning, body = "two"),
                    Part(kind = PartKind.Reasoning, body = "three"),
                ),
            ),
        )
        assertEquals(mapOf("m1" to 1 to 0, "m2" to 1 to 1, "m2" to 2 to 2), reasoningOrdinals(rows))
    }

    @Test
    fun `a call's key is its call id, whatever row it sits in`() {
        val part = Part(kind = PartKind.Call, toolCallId = "c1")
        assertEquals("c1", partKey(Row("live-0", Msg.Role.assistant, listOf(part)), 0, part, 0))
        assertEquals("c1", partKey(Row("m1", Msg.Role.assistant, listOf(part)), 0, part, 0))
    }
}
