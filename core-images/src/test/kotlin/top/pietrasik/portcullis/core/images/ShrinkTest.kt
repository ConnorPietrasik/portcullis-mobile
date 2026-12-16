package top.pietrasik.portcullis.core.images

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
}
