package top.pietrasik.portcullis.core.images

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShrinkTest {

    @Test
    fun `the format is read from the leading bytes, the way create reads it`() {
        assertEquals("image/jpeg", sniffMime(byteArrayOf(-1, -40, -1, 1, 2, 3)))
        assertEquals("image/png", sniffMime(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)))
        // RIFF, four bytes of length, then the format.
        assertEquals(
            "image/webp",
            sniffMime("RIFFAAAAWEBP".toByteArray()),
        )
        // A heic names its container at byte four, which is not one of the three.
        assertNull(sniffMime("AAAAftypheic".toByteArray()))
        assertNull(sniffMime(byteArrayOf()))
        assertNull(sniffMime(byteArrayOf(1, 2)))
        // Short of the full signature, nothing is claimed.
        assertNull(sniffMime(byteArrayOf(-1, -40)))
    }

    @Test
    fun `a picture is brought down to the model's area and never up to it`() {
        val maxPx = 4_300_800L
        assertEquals(2000 to 1500, fitSides(2000, 1500, maxPx))
        assertEquals(2073 to 2073, fitSides(2073, 2073, maxPx))
        // A hair over comes down a pixel a side rather than sitting over.
        assertEquals(2073 to 2073, fitSides(2074, 2074, maxPx))

        // A 12 MP 4:3 shot and a 108 MP one of the same shape land on the same frame, the aspect
        // kept and the area never over.
        assertEquals(2394 to 1795, fitSides(4000, 3000, maxPx))
        assertEquals(2394 to 1795, fitSides(12000, 9000, maxPx))
        assertEquals(2765 to 1555, fitSides(6000, 3375, maxPx))
        listOf(3060 to 4080, 4000 to 3000, 12000 to 9000, 6000 to 3375, 16384 to 12288).forEach {
            (width, height) ->
            val (scaledW, scaledH) = fitSides(width, height, maxPx)
            val area = scaledW.toLong() * scaledH
            assertTrue(area <= maxPx, "$width x $height landed on $scaledW x $scaledH = $area")
            assertEquals(maxPx.toDouble(), area.toDouble(), maxPx * 0.001)
            assertEquals(width.toDouble() / height, scaledW.toDouble() / scaledH, 0.001)
        }

        // A target too small for a whole pixel a side gives one pixel, not none.
        assertEquals(1 to 1, fitSides(9000, 9000, 1))
    }

    @Test
    fun `the sample is the smallest power of two that lands under the budget`() {
        assertEquals(1, sampleFor(1, 1, 16_000_000))
        // A picture of exactly the budget decodes as it stands; a hair over it halves.
        assertEquals(1, sampleFor(4000, 4000, 16_000_000))
        assertEquals(2, sampleFor(4001, 4000, 16_000_000))
        // A full-gate picture halves to exactly the budget.
        assertEquals(2, sampleFor(8000, 8000, 16_000_000))
        // A 108 MP phone shot: 27 MP at half, so a quarter it is.
        assertEquals(4, sampleFor(12000, 9000, 16_000_000))
        // A square past four times the budget needs three halvings.
        assertEquals(8, sampleFor(17000, 17000, 16_000_000))
    }

    @Test
    fun `common shapes decode above the target at four times the budget`() {
        val maxPx = 4_300_800L
        val sources = listOf(
            4000 to 3000,
            4608 to 3456,
            6000 to 3375,
            8000 to 6000,
            12000 to 9000,
            16384 to 12288,
        )
        for ((width, height) in sources) {
            val sample = sampleFor(width, height, maxPx * 4)
            val decoded = (width.toLong() / sample) * (height.toLong() / sample)
            assertTrue(decoded > maxPx, "$width x $height at $sample decodes to $decoded")
        }
    }
}
