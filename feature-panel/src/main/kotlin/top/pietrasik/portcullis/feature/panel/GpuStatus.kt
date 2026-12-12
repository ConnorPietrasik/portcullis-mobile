package top.pietrasik.portcullis.feature.panel

import top.pietrasik.portcullis.feature.panel.models.GpuCard
import top.pietrasik.portcullis.feature.panel.models.GpuPool
import java.math.BigDecimal

/**
 * What a card is doing, in the web Overview's words and at its temperatures.
 *
 * The two screens are read by the same person, and a phone calling 95°C fine while the browser
 * calls the same card HOT is worse than either being wrong on its own.
 */
enum class GpuState { Idle, Light, Working, Saturated, Hot, Throttling, NoReadings }

/** The temperature that matters: junction throttles the card, edge is what a card without one has. */
fun gpuTemp(card: GpuCard): BigDecimal? = card.tempJunctionC ?: card.tempEdgeC

/**
 * Who a card is with. [held] tells the two claims apart: a service holds the card now, or the
 * ledger has it reserved for one that may well be stopped.
 */
internal data class Claim(val name: String, val held: Boolean)

/**
 * The pool's holders, by the card index the pool counts in — which is what `metrics` labels its
 * cards with too. A card nobody has claimed is absent rather than mapped to nothing.
 */
internal fun claimsOf(pool: GpuPool): Map<Int, Claim> {
    val display = pool.instances.associate { it.name to it.display }
    return pool.pool.mapNotNull { card ->
        val holder = card.holder
        val service = holder ?: card.reserved?.`for`
        if (service == null) null else card.index to Claim(display[service] ?: service, held = holder != null)
    }.toMap()
}

fun gpuState(card: GpuCard): GpuState {
    // The web reads warn and crit as a fraction of each sensor's own peak — 120°C junction,
    // 110°C edge, 110°C mem — so the peaks and the fractions are not written down twice.
    val junction = card.tempJunctionC != null
    val temp = gpuTemp(card)?.toDouble()
    val warn = if (junction) JUNCTION_PEAK * JUNCTION_WARN else EDGE_PEAK * EDGE_WARN
    val crit = if (junction) JUNCTION_PEAK * JUNCTION_CRIT else EDGE_PEAK * EDGE_CRIT
    val mem = card.tempMemC?.toDouble()

    val util = card.utilPct
    return when {
        temp != null && temp >= crit -> GpuState.Throttling
        mem != null && mem >= MEM_PEAK * MEM_CRIT -> GpuState.Throttling
        temp != null && temp >= warn -> GpuState.Hot
        mem != null && mem >= MEM_PEAK * MEM_WARN -> GpuState.Hot
        util == null -> GpuState.NoReadings
        util >= SATURATED_PCT -> GpuState.Saturated
        util >= WORKING_PCT -> GpuState.Working
        util > LIGHT_PCT -> GpuState.Light
        else -> GpuState.Idle
    }
}

/**
 * Whether the card is hot enough to be a fault rather than work. The pane says so by colouring the
 * temperature, not by a word: the slot beside a card's label names who has it.
 */
val GpuState.alarming: Boolean
    get() = this == GpuState.Hot || this == GpuState.Throttling

/** A card working hard is working, not broken: only heat is a fault here. */
private const val SATURATED_PCT = 90
private const val WORKING_PCT = 25
private const val LIGHT_PCT = 3

private const val JUNCTION_PEAK = 120.0
private const val JUNCTION_WARN = 0.75
private const val JUNCTION_CRIT = 0.88
private const val EDGE_PEAK = 110.0
private const val EDGE_WARN = 0.72
private const val EDGE_CRIT = 0.86
private const val MEM_PEAK = 110.0
private const val MEM_WARN = 0.82
private const val MEM_CRIT = 0.91
