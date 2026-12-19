package top.pietrasik.portcullis.feature.panel

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import top.pietrasik.portcullis.core.network.Poll
import top.pietrasik.portcullis.feature.panel.models.Metrics

/**
 * A poll and the readings that arrived on it: one entry per answer, newest last, capped.
 *
 * The panel polls every two seconds, which is a free time series — keeping a few minutes of it turns
 * "26 GiB" into "climbing since the model loaded". The web keeps 400 samples in sessionStorage; a
 * phone keeps [TRACE_CAPACITY] of them, which is enough for a curve and small enough to hold in
 * memory without ever being written down.
 */
internal data class Traced(
    val poll: Poll<Metrics> = Poll(),
    val recent: List<Metrics> = emptyList(),
)

internal const val TRACE_CAPACITY = 150

/**
 * Readings before a trace is drawn at all: ten is twenty seconds at the panel's two-second poll,
 * and anything shorter is a line between two points rather than a trend.
 */
internal const val TRACE_MIN_POINTS = 10

/** Keeps the last [capacity] bodies, newest last, whatever the poll does beside them. */
internal fun Flow<Poll<Metrics>>.traced(capacity: Int = TRACE_CAPACITY): Flow<Traced> = flow {
    val recent = ArrayDeque<Metrics>()
    collect { poll ->
        if (!poll.seeded) {
            poll.body?.let {
                recent.addLast(it)
                while (recent.size > capacity) recent.removeFirst()
            }
        }
        emit(Traced(poll, recent.toList()))
    }
}

/** One reading's worth of a trace. A poll that carried no reading is a gap, never a zero. */
internal fun Traced.series(pick: (Metrics) -> Double?): List<Double?> = recent.map(pick)

/** The runs of consecutive readings a trace can draw: two points make a line, one makes nothing. */
internal fun segments(series: List<Double?>): List<IntRange> {
    val runs = mutableListOf<IntRange>()
    var start: Int? = null
    series.forEachIndexed { i, reading ->
        when {
            reading == null -> {
                val opened = start
                if (opened != null) runs += opened..(i - 1)
                start = null
            }

            start == null -> start = i
        }
    }
    start?.let { runs += it..series.lastIndex }
    return runs.filter { it.last - it.first >= 1 }
}

internal data class Axis(val min: Double, val max: Double)

/**
 * A trace's own range, padded, and never below [floor].
 *
 * Autoscaling is what makes a two-degree drift visible; the absolute number is on the row the trace
 * sits under, so the axis does not have to carry it. [ceiling] stops a fixed-scale reading — a
 * percentage, a temperature — from being stretched to fill the height by its own noise.
 */
internal fun axisOf(series: List<Double?>, floor: Double = 0.0, ceiling: Double? = null): Axis {
    val readings = series.filterNotNull()
    if (readings.isEmpty()) return Axis(floor, ceiling ?: floor + 1.0)
    val low = readings.min()
    val high = readings.max()
    val headroom = ceiling?.let { (it - floor) * 0.04 } ?: 0.0
    val pad = maxOf((high - low) * 0.25, headroom, 0.4)
    val min = maxOf(floor, low - pad)
    val max = minOf(ceiling ?: Double.MAX_VALUE, high + pad)
    return if (max - min < 1.0) Axis(min, min + 1.0) else Axis(min, max)
}
