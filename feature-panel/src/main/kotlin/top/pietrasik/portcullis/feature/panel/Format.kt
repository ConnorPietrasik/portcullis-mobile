package top.pietrasik.portcullis.feature.panel

import top.pietrasik.portcullis.feature.panel.models.GenJobCard
import top.pietrasik.portcullis.feature.panel.models.GpuCard
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * How a reading is written down. The panel reports in MiB and bits per second, neither of which is
 * readable at phone size, so everything here crosses into a unit a person reads.
 */

/** MiB as the panel reports it, shown in GiB once it is big enough for that to be the point. */
fun mib(mebibytes: Int?): String = when {
    mebibytes == null -> DASH
    mebibytes >= 1024 -> decimal(gib(mebibytes)) + " GiB"
    else -> "$mebibytes MiB"
}

/**
 * A count of bytes as a weight, in the unit that is not zero.
 *
 * [mib] is the server's own figure and it is whole MiB, which is fine for a reading it wrote down.
 * A file the phone is holding a count of bytes for is not: a thumb under a MiB is not nothing.
 */
fun filesize(bytes: Long?): String = when {
    bytes == null -> DASH
    bytes >= BytePerMiB -> mib((bytes / BytePerMiB).toInt())
    bytes >= BytePerKiB -> "${bytes / BytePerKiB} KiB"
    else -> "$bytes B"
}

/**
 * Two memory figures in one unit: "26.2 / 31.9 GiB". A ratio written as two separately suffixed
 * figures is longer than the line it sits on.
 */
fun memory(usedMib: Int?, totalMib: Int?): String {
    val used = usedMib ?: return DASH
    val total = totalMib ?: return DASH
    return if (total >= 1024) "${decimal(gib(used))} / ${decimal(gib(total))} GiB" else "$used / $total MiB"
}

/** Bits per second: the link is measured in megabits, not the bytes a disk counts in. */
fun bitsPerSecond(bits: BigDecimal?): String {
    if (bits == null) return DASH
    // The unit is picked on the rounded value, so a link at 999,999 b/s reads
    // "1 Mb/s" rather than a kilobit figure that rounds past its own ceiling.
    val megabitsShown = bits.divide(megabits, 1, RoundingMode.HALF_UP)
    val kilobitsShown = bits.divide(kilobits, 1, RoundingMode.HALF_UP)
    return when {
        megabitsShown >= BigDecimal.ONE -> decimal(megabitsShown) + " Mb/s"
        kilobitsShown >= BigDecimal.ONE -> decimal(kilobitsShown) + " kb/s"
        else -> "${bits.setScale(0, RoundingMode.HALF_UP)} b/s"
    }
}

/** Bytes per second: a disk counts in bytes, unlike a link, which is always quoted in bits. */
fun bytesPerSecond(bytes: BigDecimal?): String {
    if (bytes == null) return DASH
    val gigabytes = bytes.divide(gigabyte, 2, RoundingMode.HALF_UP)
    val megabytes = bytes.divide(megabyte, 1, RoundingMode.HALF_UP)
    val kilobytes = bytes.divide(kilobyte, 1, RoundingMode.HALF_UP)
    return when {
        gigabytes >= BigDecimal.ONE -> "$gigabytes GB/s"
        megabytes >= BigDecimal.ONE -> "$megabytes MB/s"
        kilobytes >= BigDecimal.ONE -> decimal(kilobytes) + " kB/s"
        else -> "${bytes.setScale(0, RoundingMode.HALF_UP)} B/s"
    }
}

/**
 * A CPU's marketing name without the parts that are noise at phone size: the vendor, the core
 * count the row below already states, and the word "processor".
 */
fun shortCpu(model: String): String = model
    .replace(Vendor, " ")
    .replace(Trademark, " ")
    .replace(ThreadCount, " ")
    .replace(Processor, " ")
    .replace(Spaces, " ")
    .trim()

/**
 * When the last update ran.
 *
 * The state file names its snapshot by the second it was taken, and a name is not a time to
 * anyone reading it, so it is read back as one in the phone's own zone. Anything else passes
 * through: it is the server's identifier for the rollback anchor, and dropping it would lose
 * the only thing that names it.
 */
fun updateTimestamp(
    snapshot: String,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val parts = Snapshot.matchEntire(snapshot)?.groupValues?.drop(1)?.map(String::toInt) ?: return snapshot
    return runCatching {
        val (year, month, day) = parts.take(3)
        val (hour, minute, second) = parts.drop(3)
        ZonedDateTime
            .of(LocalDate.of(year, month, day), LocalTime.of(hour, minute, second), ZoneOffset.UTC)
            .withZoneSameInstant(zone)
            .format(Stamp.withLocale(locale))
    }.getOrDefault(snapshot)
}

/** A clock is quoted in GHz; the panel reports it in MHz. */
fun gigahertz(mhz: BigDecimal): String = "${mhz.divide(megahertz, 2, RoundingMode.HALF_UP)} GHz"

fun percent(value: BigDecimal?): String = value?.let { decimal(it) + "%" } ?: DASH

/** A bare number as the panel reports it: a load average of 0.12 is not 0.1. */
fun plain(value: BigDecimal): String =
    value.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

fun degrees(value: BigDecimal?): String = value?.let { decimal(it) + "\u00B0C" } ?: DASH

/** Uptime and other durations: a raw second count is not a reading. */
fun duration(seconds: BigDecimal?): String {
    val total = seconds?.setScale(0, RoundingMode.DOWN)?.toInt() ?: return DASH
    return when {
        total < 60 -> "${total}s"
        total < 3600 -> "${total / 60}m"
        total < 86_400 -> "${total / 3600}h ${(total % 3600) / 60}m"
        else -> "${total / 86_400}d ${(total % 86_400) / 3600}h"
    }
}

/** An epoch-second stamp as how long ago it was; a stamp ahead of the clock reads as just now. */
fun elapsed(epochSeconds: BigDecimal?, nowMillis: Long = System.currentTimeMillis()): String? =
    epochSeconds?.let { duration(BigDecimal((nowMillis / 1000 - it.toLong()).coerceAtLeast(0))) }

/** The record's seq as the screen prints it. */
internal val GenJobCard.number: String get() = id.removePrefix("job-")

/**
 * A card's label, and the panel's own: the 0-based ROCR index, which is what
 * ROCR_VISIBLE_DEVICES and the pool's tiles count in.
 *
 * Not the sysfs card name — a non-GPU drm device takes a card slot, so the two
 * disagree, and only one of them is the number anything else quotes.
 */
fun gpuLabel(gpu: GpuCard): String = "GPU-${gpu.rocrIndex}"

/** One decimal place and nothing trailing: a percentage is not a measurement to seventeen digits.
 *
 * Distinct from [plain], which keeps the two places readings like power and load are quoted in. */
private fun decimal(value: BigDecimal): String =
    value.setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

private fun gib(mebibytes: Int): BigDecimal =
    BigDecimal(mebibytes).divide(BigDecimal(1024), 1, RoundingMode.HALF_UP)

internal const val DASH = "-"
internal const val BytePerKiB = 1024L
internal const val BytePerMiB = 1024L * 1024
private val kilobyte = BigDecimal(1000)
private val megabyte = BigDecimal(1_000_000)
private val gigabyte = BigDecimal(1_000_000_000)
private val kilobits = BigDecimal(1000)
private val megahertz = BigDecimal(1000)
private val megabits = BigDecimal(1_000_000)

/** The snapshot's name, which is the second the update was taken at. */
private val Snapshot = """(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z?""".toRegex()

/** A day, a month and the clock hour: enough to tell two updates apart, and no more. */
private val Stamp = DateTimeFormatter.ofPattern("d MMM uuuu, h:mm a")

private val Vendor =
    Regex("""\b(advanced micro devices|amd|intel\(r\)|intel|genuineintel)\b""", RegexOption.IGNORE_CASE)
private val Trademark = Regex("""\((?:r|c|tm)\)""", RegexOption.IGNORE_CASE)
private val ThreadCount = Regex("""\b\d+-core\b""", RegexOption.IGNORE_CASE)
private val Processor = Regex("""\bprocessor\b""", RegexOption.IGNORE_CASE)
private val Spaces = Regex("""\s+""")
