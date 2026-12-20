package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.feature.servitor.models.ExtensionDialog

class DialogsTest {

    private fun dialog(id: String) = ExtensionDialog(id = id, method = ExtensionDialog.Method.confirm)

    @Test
    fun `a refresh replaces the pending set`() {
        val pending = PendingDialogs()
        pending.refresh(listOf(dialog("d-1"), dialog("d-2")))

        pending.refresh(listOf(dialog("d-2")))

        assertEquals(listOf("d-2"), pending.visible.map { it.id })
    }

    @Test
    fun `an answered dialog leaves the set`() {
        val pending = PendingDialogs()
        pending.refresh(listOf(dialog("d-1"), dialog("d-2")))

        pending.answered("d-1")

        assertEquals(listOf("d-2"), pending.visible.map { it.id })
    }

    @Test
    fun `a reset drops the set`() {
        val pending = PendingDialogs()
        pending.refresh(listOf(dialog("d-1"), dialog("d-2")))

        pending.reset()

        assertTrue(pending.visible.isEmpty())
    }

    @Test
    fun `cancel is a cancelled answer`() {
        val body = dialog("d-1").answer(cancelled = true)

        assertTrue(body.cancelled == true)
        assertNull(body.value)
        assertNull(body.confirmed)
    }

    @Test
    fun `a value answer is not a cancel`() {
        val body = dialog("d-1").answer(value = "Allow")

        assertEquals("Allow", body.value)
        assertFalse(body.cancelled == true)
    }
}
