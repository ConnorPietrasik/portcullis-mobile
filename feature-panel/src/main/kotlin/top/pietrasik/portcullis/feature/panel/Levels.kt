package top.pietrasik.portcullis.feature.panel

import java.math.BigDecimal

/**
 * Where a reading stops being fine, and the scale it is judged against — the same table the web
 * Overview keeps, so the two screens never disagree about whether a card is hot or a disk is
 * nearly full.
 *
 * A band is fractions of its own [peak] rather than of degrees or GiB because every sensor has a
 * different ceiling, and a ceiling written down twice drifts. Ratios — memory, disk, load per core —
 * are read against a peak of 1.0, which makes their thresholds the fractions themselves.
 */
internal object Levels {
    /** Utilisation is a percentage of every thread, so its scale is a hundred. */
    val cpuUse = Band(100.0, 0.85, 0.95)
    val cpuTemp = Band(100.0, 0.78, 0.92)
    val ram = Band(1.0, 0.80, 0.92)
    val swap = Band(1.0, 0.55, 0.85)
    val disk = Band(1.0, 0.80, 0.90)
    /** A load of N on N threads is a fully busy box, so crit sits past 1.0 rather than at it. */
    val loadPerCore = Band(1.0, 0.85, 1.15)
    val diskTemp = Band(100.0, 0.70, 0.80)
    val edge = Band(110.0, 0.72, 0.86)
    val junction = Band(120.0, 0.75, 0.88)
    val memTemp = Band(110.0, 0.82, 0.91)
}

/** [warn] and [crit] as fractions of [peak]. */
internal data class Band(val peak: Double, val warn: Double, val crit: Double)

/** Where the colour changes, quoted as the reading itself rather than as a fraction of its scale. */
internal fun Band.warnAt(): BigDecimal = BigDecimal(warn * peak)

/** What a reading's colour says. There is no fourth word: a page that colours everything says nothing. */
internal enum class Tone { Fine, Warn, Crit }

/** Where [value] sits against its own scale. Null is unreadable, which is a dash rather than a colour. */
internal fun Band.tone(value: Double?): Tone? = when {
    value == null || !value.isFinite() -> null
    value >= crit * peak -> Tone.Crit
    value >= warn * peak -> Tone.Warn
    else -> Tone.Fine
}

/** One of the two danger zones on a 0…1 bar. */
internal data class Span(val from: Double, val to: Double, val crit: Boolean)

/** The zones a bar paints, which is where a crit past 1.0 has none of its own to show. */
internal fun Band.spans(): List<Span> = listOfNotNull(
    warn.takeIf { it < 1.0 }?.let { Span(it, crit.coerceAtMost(1.0), crit = false) },
    crit.takeIf { it in warn..0.999 }?.let { Span(it, 1.0, crit = true) },
)
