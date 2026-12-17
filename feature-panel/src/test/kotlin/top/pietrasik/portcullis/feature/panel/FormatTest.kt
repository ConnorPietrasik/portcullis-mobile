package top.pietrasik.portcullis.feature.panel

import top.pietrasik.portcullis.feature.panel.models.GpuCard
import java.math.BigDecimal
import java.time.ZoneOffset
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
    fun `a weight reads in the unit that is not zero`() {
        assertEquals("512 B", filesize(512L))
        assertEquals("1023 KiB", filesize(1023 * BytePerKiB + 1023))
        assertEquals("1 MiB", filesize(BytePerMiB))
        assertEquals("3 MiB", filesize(3 * BytePerMiB + 512))
        assertEquals("1.5 GiB", filesize(1536 * BytePerMiB))
        assertEquals("-", filesize(null))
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
    fun `a disk counts in bytes, so it is shown in bytes`() {
        assertEquals("740 B/s", bytesPerSecond(BigDecimal(740)))
        assertEquals("340 kB/s", bytesPerSecond(BigDecimal(340000)))
        // The small figures keep the decimal the rounding carries rather than rounding to a whole kilobyte.
        assertEquals("1.5 kB/s", bytesPerSecond(BigDecimal(1500)))
        assertEquals("52.5 MB/s", bytesPerSecond(BigDecimal(52500000)))
        assertEquals("1.20 GB/s", bytesPerSecond(BigDecimal(1200000000)))
        // Just under a boundary rounds up into the larger unit rather than printing a "1000".
        assertEquals("1.0 MB/s", bytesPerSecond(BigDecimal(999999)))
        assertEquals("1.00 GB/s", bytesPerSecond(BigDecimal(999950000)))
        assertEquals("-", bytesPerSecond(null))
    }

    @Test
    fun `a percentage keeps the places the reading carries and no more`() {
        assertEquals("99%", percent(BigDecimal("99.0")))
        assertEquals("0.9%", percent(BigDecimal("0.9")))
        assertEquals("36.8\u00B0C", degrees(BigDecimal("36.8")))
        assertEquals("-", percent(null))
    }

    // The state file names its snapshot by the second it was taken, so the only timestamp the app
    // has for "when did the last update run" is that name. The zone and the locale are passed in
    // because the test machine is neither the phone nor its language.
    @Test
    fun `a snapshot name is read back as the time the update ran`() {
        val utc = ZoneOffset.UTC
        assertEquals("22 Nov 2026, 5:04 AM", updateTimestamp("20261122T050430Z", utc, Locale.US))
        assertEquals("22 Nov 2026, 5:04 PM", updateTimestamp("20261122T170430Z", utc, Locale.US))
        // Midnight is the twelfth hour of the morning, not the zeroth: a 24-hour clock's 00 would
        // be a bug here.
        assertEquals("22 Nov 2026, 12:04 AM", updateTimestamp("20261122T000430Z", utc, Locale.US))
        // In a zone behind UTC the same second is still the same moment.
        assertEquals("22 Nov 2026, 12:04 AM", updateTimestamp("20261122T050430Z", ZoneOffset.ofHours(-5), Locale.US))
    }

    // A snapshot is the server's identifier for the rollback anchor. One that is not a timestamp is
    // still that, and a reader who sees it can go and ask about it.
    @Test
    fun `a snapshot that is not a timestamp is shown as it stands`() {
        assertEquals("pre-first-update", updateTimestamp("pre-first-update", ZoneOffset.UTC, Locale.US))
        // Digits alone are not a date: month thirteen passes through rather than throwing.
        assertEquals("20261345T999999Z", updateTimestamp("20261345T999999Z", ZoneOffset.UTC, Locale.US))
    }

    @Test
    fun `a clock is quoted in GHz`() {
        assertEquals("3.42 GHz", gigahertz(BigDecimal(3421)))
        assertEquals("0.40 GHz", gigahertz(BigDecimal(400)))
        assertEquals("4.00 GHz", gigahertz(BigDecimal(3999)))
    }

    // A phone has the width for a handful of characters of the marketing name, and the vendor, the
    // thread count and the word "processor" are the parts that are not information.
    @Test
    fun `a cpu model loses the parts that are noise at phone size`() {
        assertEquals(
            "Ryzen Threadripper 7980X",
            shortCpu("AMD Ryzen(TM) Threadripper(TM) 7980X 64-Core Processor"),
        )
        assertEquals("Core i9-14900K", shortCpu("Intel(R) Core(TM) i9-14900K"))
        assertEquals("", shortCpu("AMD"))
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
    fun `a duration carries the unit that makes it readable, not a count of seconds`() {
        assertEquals("45s", duration(BigDecimal(45)))
        assertEquals("2m", duration(BigDecimal(120)))
        assertEquals("12h 33m", duration(BigDecimal(45180)))
        // A job history runs to weeks, and "417h" is not a reading of seventeen days.
        assertEquals("17d 9h", duration(BigDecimal(1503240)))
        assertEquals("-", duration(null))
    }

    // A job's age is read off the phone's clock against the server's stamp, and the two are not the
    // same clock: a phone running behind must not read a negative age.
    @Test
    fun `a stamp becomes how long ago it was`() {
        assertEquals("0s", elapsed(BigDecimal(1000), 1_000_000))
        assertEquals("3m", elapsed(BigDecimal(820), 1_000_000))
        assertEquals("1h 4m", elapsed(BigDecimal.ZERO, 3_840_000))
        assertEquals("0s", elapsed(BigDecimal(2000), 1_000_000))
        assertNull(elapsed(null))
    }
}
