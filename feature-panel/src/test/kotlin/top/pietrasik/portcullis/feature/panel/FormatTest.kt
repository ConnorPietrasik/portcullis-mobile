package top.pietrasik.portcullis.feature.panel

import top.pietrasik.portcullis.feature.panel.models.GpuCard
import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FormatTest {

    // The panel counts in MiB, and a phone reading "204800 MiB" for the root filesystem has to
    // learn what that is. The crossing is the part worth pinning.
    @Test
    fun `memory is shown in the unit that makes the number readable`() {
        assertEquals("512 MiB", mib(512))
        assertEquals("1 GiB", mib(1024))
        assertEquals("1.5 GiB", mib(1536))
        assertEquals("200 GiB", mib(204800))
        assertEquals("-", mib(null))
    }

    @Test
    fun `a ratio of two memory figures carries the unit once`() {
        assertEquals("26.2 / 31.9 GiB", memory(26829, 32666))
        assertEquals("512 / 768 MiB", memory(512, 768))
        assertEquals("-", memory(null, 32666))
        assertEquals("-", memory(26829, null))
    }

    @Test
    fun `the link is in bits, not the bytes a disk counts in`() {
        assertEquals("500 b/s", bitsPerSecond(BigDecimal(500)))
        assertEquals("4.1 kb/s", bitsPerSecond(BigDecimal(4096)))
        assertEquals("2.2 Mb/s", bitsPerSecond(BigDecimal(2200000)))
        // A value that rounds past the kilobit ceiling reads in the next unit up,
        // never "1000 kb/s".
        assertEquals("1 Mb/s", bitsPerSecond(BigDecimal(999999)))
        assertEquals("-", bitsPerSecond(null))
    }

    @Test
    fun `a percentage keeps the places the reading carries and no more`() {
        assertEquals("99%", percent(BigDecimal("99.0")))
        assertEquals("0.9%", percent(BigDecimal("0.9")))
        assertEquals("36.8\u00B0C", degrees(BigDecimal("36.8")))
        assertEquals("-", percent(null))
    }

    // Built by hand, because no fixture can show this: the mock numbers the sysfs
    // card and the ROCR index from the same zero, so they agree there and a decoded
    // payload would never tell the two apart. On the real box they do not.
    @Test
    fun `a card is labelled by its rocr index, not the sysfs name beside it`() {
        val card = GpuCard(
            card = "card3",
            rocrIndex = 0,
            driver = "amdgpu",
            pciId = "1002:7551",
            pciSlot = "03:00.0",
        )

        assertEquals("GPU-0", gpuLabel(card))
    }

    @Test
    fun `a duration is hours and minutes, not a count of seconds`() {
        assertEquals("45s", duration(BigDecimal(45)))
        assertEquals("2m", duration(BigDecimal(120)))
        assertEquals("12h 33m", duration(BigDecimal(45180)))
        assertEquals("-", duration(null))
    }
}
