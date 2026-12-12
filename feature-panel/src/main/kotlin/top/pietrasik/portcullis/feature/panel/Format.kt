package top.pietrasik.portcullis.feature.panel

import top.pietrasik.portcullis.feature.panel.models.GpuCard
import java.math.BigDecimal
import java.math.RoundingMode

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
        else -> "${total / 3600}h ${(total % 3600) / 60}m"
    }
}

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
private val kilobits = BigDecimal(1000)
private val megabits = BigDecimal(1_000_000)
