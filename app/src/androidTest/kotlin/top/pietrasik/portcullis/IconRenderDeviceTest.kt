package top.pietrasik.portcullis

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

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

    /** Alpha at a point given in the drawable's 108dp viewport. */
    private fun alphaAt(b: Bitmap, xDp: Double, yDp: Double): Int =
        (b.getPixel((xDp * size / 108.0).toInt(), (yDp * size / 108.0).toInt()) and opaque) ushr 24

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
}