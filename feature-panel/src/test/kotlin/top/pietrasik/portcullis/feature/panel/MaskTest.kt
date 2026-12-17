package top.pietrasik.portcullis.feature.panel

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The painter's arithmetic: where the picture sits, where a finger lands, and what undo can walk back
 * to. The compositing under it is Android's, and is judged by eye on the phone.
 */
class MaskTest {

    private val stage = Size(1000f, 500f)

    /** Four times the stage, so it fills the stage exactly at a fit of a quarter. */
    private val wide = Size(4000f, 2000f)

    /** The same pixels stood up, and narrower than the stage is tall, so a fit letterboxes it. */
    private val tall = Size(2000f, 4000f)

    @Test
    fun `the whole picture fits the stage, and the zoom multiplies it`() {
        assertEquals(0.25f, fitOf(stage, wide), 0f)
        assertEquals(0.25f, scaleOf(MaskView(), stage, wide), 0f)
        assertEquals(0.5f, scaleOf(MaskView(zoom = 2f), stage, wide), 0f)
        // A portrait picture is bounded by the stage's height, and an unmeasured stage claims nothing.
        assertEquals(0.125f, fitOf(stage, tall), 0f)
        assertEquals(1f, fitOf(Size.Zero, wide), 0f)
    }

    @Test
    fun `the picture is centred, so a stage point reads back as the pixel under it`() {
        // Filling the stage, its top-left is the stage's.
        assertEquals(Offset.Zero, originOf(MaskView(), stage, wide))
        // Letterboxed, it is centred across the width the letterbox leaves.
        assertEquals(Offset(375f, 0f), originOf(MaskView(), stage, tall))
        // Its middle reads back as its middle, and its corner as its corner.
        val middle = originOf(MaskView(), stage, tall) + Offset(125f, 250f)
        assertEquals(Offset(1000f, 2000f), MaskView().toPicture(middle, stage, tall))
        assertEquals(Offset.Zero, MaskView().toPicture(Offset(375f, 0f), stage, tall))
    }

    @Test
    fun `a zoom keeps the picture pixel under the finger where it was`() {
        val focus = Offset(600f, 120f)
        val held = MaskView().toPicture(focus, stage, wide)
        val zoomed = MaskView().zoomed(2.5f, focus, stage, wide)

        assertEquals(2.5f, zoomed.zoom, 0f)
        val after = zoomed.toPicture(focus, stage, wide)
        assertEquals(held.x, after.x, 0.01f)
        assertEquals(held.y, after.y, 0.01f)
    }

    @Test
    fun `a zoom stops at the whole picture and at sixteen times it`() {
        // Already at an end, the view stands as it was rather than being clamped into a new one.
        val held = MaskView(zoom = 1f, x = 10f)
        assertEquals(held, held.zoomed(0.2f, Offset.Zero, stage, wide))
        assertEquals(ZOOM_MAX, MaskView(zoom = ZOOM_MAX).zoomed(4f, Offset.Zero, stage, wide).zoom)
        // Coming back down stops at the whole picture rather than going under it.
        assertEquals(1f, MaskView(zoom = 1.5f).zoomed(0.2f, Offset.Zero, stage, wide).zoom, 0f)
    }

    @Test
    fun `a pan can nudge the picture but never lose it`() {
        // A picture the size of the stage may still be nudged by a share of what is on screen.
        assertEquals(400f, MaskView().panned(9999f, 0f, stage, wide).x, 0f)
        assertEquals(-400f, MaskView().panned(-9999f, 0f, stage, wide).x, 0f)
        // One four times as wide travels by its own overflow, plus that share.
        assertEquals(1900f, MaskView(zoom = 4f).panned(9999f, 0f, stage, wide).x, 0f)
    }

    @Test
    fun `the brush is a share of the shorter side, and never thinner than a pixel`() {
        assertEquals(80f, brushPx(BRUSH_OPENING, 4000, 2000), 0.01f)
        assertEquals(1f, brushPx(BRUSH_MIN, 100, 100), 0f)
        assertEquals(500f, brushPx(BRUSH_MAX, 4000, 2000), 0f)
    }

    @Test
    fun `a tap is one point, and a stroked path through one point draws nothing`() {
        val tap = Stroke(erase = false, px = 4f).apply {
            pts.add(10f)
            pts.add(20f)
        }
        assertTrue(tap.isTap())

        val dragged = Stroke(erase = false, px = 4f).apply {
            pts.add(10f)
            pts.add(20f)
            pts.add(30f)
            pts.add(40f)
        }
        assertFalse(dragged.isTap())
    }

    @Test
    fun `undo and redo walk the paintings, and a new one drops what redo held`() {
        val history = History<String>()
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        history.commit("a", "b")
        history.commit("b", "c")
        assertTrue(history.canUndo)
        assertEquals("b", history.undo("c"))
        assertEquals("a", history.undo("b"))
        assertNull(history.undo("a"))
        assertFalse(history.canUndo)

        assertEquals("b", history.redo("a"))
        assertEquals("c", history.redo("b"))
        assertNull(history.redo("c"))
        assertFalse(history.canRedo)

        history.commit("c", "d")
        assertFalse(history.canRedo)
    }

    @Test
    fun `the undo pair keeps only the last few paintings`() {
        val history = History<String>(depth = 2)
        history.commit("a", "b")
        history.commit("b", "c")
        history.commit("c", "d")

        assertEquals("c", history.undo("d"))
        assertEquals("b", history.undo("c"))
        assertNull(history.undo("b"))
    }

    @Test
    fun `what the depth pushes out comes with the paintings that remain`() {
        val dropped = mutableListOf<Pair<List<List<String>>, List<List<String>>>>()
        val history = History<List<String>>(depth = 1, onDrop = { gone, kept -> dropped.add(gone to kept) })
        history.commit(listOf("a"), listOf("b"))
        history.commit(listOf("b"), listOf("c"))

        assertEquals(listOf(listOf(listOf("a")) to listOf(listOf("b"), listOf("c"))), dropped)
    }

    @Test
    fun `what redo held is handed over with the paintings that remain`() {
        val dropped = mutableListOf<Pair<List<List<String>>, List<List<String>>>>()
        val history = History<List<String>>(onDrop = { gone, kept -> dropped.add(gone to kept) })
        history.commit(listOf("a"), listOf("b"))
        history.undo(listOf("b"))
        history.commit(listOf("a"), listOf("c"))

        assertEquals(listOf(listOf(listOf("b")) to listOf(listOf("a"), listOf("c"))), dropped)
    }

    @Test
    fun `release empties the stacks and hands back what they held`() {
        val history = History<String>()
        history.commit("a", "b")
        history.commit("b", "c")
        history.undo("c")

        assertEquals(listOf("a", "c"), history.release())
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)
    }
}
