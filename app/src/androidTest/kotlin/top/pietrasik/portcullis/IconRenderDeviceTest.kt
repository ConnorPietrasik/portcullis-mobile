package top.pietrasik.portcullis

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import top.pietrasik.portcullis.feature.panel.R as PanelR

// Android's vector renderer is not obliged to read a path the way a design tool does: a
// stroke-only path gets filled, which covered the arch opening and left a dark slab. Nothing
// off-device catches that, so the icon is drawn here and its pixels asserted.
//
// An adaptive layer is 108dp but only the inner 72dp survives masking, so all geometry lives
// inside that window. Building across the full 108dp puts the arch in the parallax bleed and the
// launcher shows two slivers of stone at the edges.
@RunWith(AndroidJUnit4::class)
class IconRenderDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val size = 432
    private val opaque = 0xFF000000.toInt()

    private fun draw(resourceId: Int): Bitmap {
        val d = context.resources.getDrawable(resourceId, context.theme)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, size, size)
        d.draw(Canvas(out))
        return out
    }

    /** Alpha at a point given in the drawable's own viewport. */
    private fun alphaAt(b: Bitmap, xDp: Double, yDp: Double, viewport: Double = 108.0): Int =
        (b.getPixel((xDp * size / viewport).toInt(), (yDp * size / viewport).toInt()) and opaque) ushr 24

    @Test
    fun theArchOpeningStaysOpen() {
        val fg = draw(R.drawable.ic_launcher_foreground)
        // An opening between two crossbars, and the threshold below the gate.
        assertEquals(0, alphaAt(fg, 54.0, 41.0))
        assertEquals(0, alphaAt(fg, 54.0, 95.0))
    }

    @Test
    fun theStoneAndTheGateAreDrawn() {
        val fg = draw(R.drawable.ic_launcher_foreground)
        assertTrue(alphaAt(fg, 8.0, 8.0) > 0)    // slab, above the arch
        assertTrue(alphaAt(fg, 30.0, 55.0) > 0)  // an upright, clear of a crossbar
        assertTrue(alphaAt(fg, 54.0, 33.0) > 0)  // the top crossbar
    }

    // The home tiles carry the same hazard as the launcher icon: the prompt in Servitor's bubble
    // and the frame in Gen's are holes cut with evenOdd, and a renderer that fills them leaves a
    // slab where the picture should be.
    @Test
    fun theServitorPromptIsACutout() {
        val fg = draw(R.drawable.ic_servitor)
        // Scanned rather than probed at one point: the prompt's arms are a couple of pixels wide
        // on a phone, and the notch between them is bubble, not hole.
        val prompt = (9..15).flatMap { x -> (6..14).map { y -> alphaAt(fg, x + 0.5, y + 0.5, 24.0) } }
        assertTrue(prompt.any { it == 0 })
        assertTrue(prompt.count { it > 0 } > prompt.size / 2)
        assertTrue(alphaAt(fg, 4.5, 9.5, 24.0) > 0)  // the bubble's wall, clear of the prompt
        assertTrue(alphaAt(fg, 7.0, 19.0, 24.0) > 0) // the tail
    }

    @Test
    fun theGenFrameIsAFrame() {
        val fg = draw(R.drawable.ic_gen)
        assertTrue(alphaAt(fg, 12.0, 5.0, 24.0) > 0)   // the frame's top bar
        assertEquals(0, alphaAt(fg, 12.0, 8.0, 24.0))  // the sky, clear of both the frame and the spark
        assertTrue(alphaAt(fg, 7.0, 17.5, 24.0) > 0)   // a hill, inside the frame
    }

    @Test
    fun thePanelDialKeepsItsNeedleOffTheScale() {
        val fg = draw(R.drawable.ic_panel)
        assertTrue(alphaAt(fg, 12.0, 7.0, 24.0) > 0)   // the scale, over the top
        assertEquals(0, alphaAt(fg, 12.0, 9.0, 24.0))  // the gap under it, clear of the needle's tip
        assertTrue(alphaAt(fg, 12.0, 11.5, 24.0) > 0)  // the needle
    }

    // The gear's hole is the same evenOdd cutout: a renderer that fills every subpath leaves a disc
    // and the cog reads as a blob at 22dp.
    @Test
    fun theGearKeepsItsHole() {
        val fg = draw(PanelR.drawable.ic_gear)
        assertEquals(0, alphaAt(fg, 12.0, 12.0, 24.0))  // the hole
        assertTrue(alphaAt(fg, 12.0, 7.0, 24.0) > 0)    // the rim between the hole and the teeth
        assertTrue(alphaAt(fg, 12.0, 4.0, 24.0) > 0)    // a tooth, on the vertical
        assertEquals(0, alphaAt(fg, 20.3, 15.4, 24.0))  // the gap between two teeth
    }
}
