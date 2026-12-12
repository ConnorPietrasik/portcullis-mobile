package top.pietrasik.portcullis.feature.panel

import top.pietrasik.portcullis.feature.panel.models.Proc
import java.math.BigDecimal

/** What the process list is ordered by. Both read biggest-first, because the question is what is on top. */
internal enum class ProcSort {
    Cpu,
    Memory,
    ;

    /** The figure the list is ordered by, and null where the panel could not read one. */
    fun of(proc: Proc): BigDecimal? = when (this) {
        Cpu -> proc.cpuPct
        // /proc always has a resident set, so this is the one ordering that is never missing.
        Memory -> BigDecimal(proc.rssMib)
    }
}

internal const val PROCS_SHOWN = 10

/**
 * The processes worth showing, biggest first.
 *
 * One the panel has no figure for sorts last rather than among the idle: a cpu reading is missing
 * on the first sample after /proc is read, and unknown is not zero.
 */
internal fun busiest(procs: List<Proc>, sort: ProcSort, limit: Int = PROCS_SHOWN): List<Proc> =
    procs.sortedWith(
        compareByDescending<Proc> { sort.of(it) != null }
            .thenByDescending { sort.of(it) ?: BigDecimal.ZERO },
    ).take(limit)
