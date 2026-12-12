package top.pietrasik.portcullis.feature.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.pietrasik.portcullis.core.ui.warnTone

/**
 * What a reading is drawn with: a level, a trace, and the colour each one is allowed.
 *
 * Colour is the scarcest thing on the page, so a bar is quiet unless its reading is not — and the
 * places where it would stop being quiet are painted on the track rather than left to memory.
 */

/** What a reading's colour says. */
@Composable
internal fun Tone.color(): Color = when (this) {
    Tone.Fine -> MaterialTheme.colorScheme.primary
    Tone.Warn -> warnTone()
    Tone.Crit -> MaterialTheme.colorScheme.error
}

@Composable
internal fun Tone?.tint(): Color = this?.color() ?: MaterialTheme.colorScheme.onSurface

/** A number with its name beside it, in the colour its scale gives it. */
@Composable
internal fun Reading(label: String, value: String, tone: Tone? = null, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // The reading keeps its width and the name gives up its own: a mount or a container name is
        // the half of the row a reader can do without when the two do not fit.
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = tone.tint(),
            maxLines = 1,
        )
    }
}

/** The second half of a reading, in the smallest voice on the page. */
@Composable
internal fun Footnote(text: String, tone: Tone? = null, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = tone?.color() ?: MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** How much of a scale is gone. [bands] paints the two places the colour would change. */
@Composable
internal fun Bar(
    fraction: Double?,
    tone: Color,
    bands: Band? = null,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp,
) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    val zones = bands?.spans()?.map { (from, to, crit) ->
        Triple(from, to, (if (crit) Tone.Crit else Tone.Warn).color().copy(alpha = 0.30f))
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(track)
            .drawBehind {
                zones?.forEach { (from, to, colour) ->
                    val left = size.width * from.toFloat()
                    drawRect(colour, Offset(left, 0f), Size(size.width * (to - from).toFloat(), size.height))
                }
                fraction?.let {
                    drawRoundRect(
                        tone,
                        Offset.Zero,
                        Size(size.width * it.coerceIn(0.0, 1.0).toFloat(), size.height),
                        CornerRadius(height.toPx() / 2f),
                    )
                }
            },
    )
}

/**
 * A reading over time, drawn on [axis] — its own range rather than an absolute one, because a
 * two-degree drift is the whole story and a 0…100 scale would flatten it into a line.
 *
 * Nothing is drawn until there are [TRACE_MIN_POINTS] of them: a line between two readings is not
 * a trend, and an empty band where one will be is worse than no band at all.
 *
 * [mark] is the reading's warn threshold, drawn where the range contains it: the one line a trace
 * needs in order to say whether the drift matters.
 */
@Composable
internal fun Sparkline(
    series: List<Double?>,
    tone: Color,
    axis: Axis,
    mark: Double? = null,
    fill: Boolean = true,
    modifier: Modifier = Modifier,
    height: Dp = 22.dp,
) {
    if (series.count { it != null } < TRACE_MIN_POINTS) return
    val guide = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .drawBehind {
                val span = axis.max - axis.min
                val stepX = size.width / (series.size - 1).coerceAtLeast(1)
                fun x(i: Int) = i * stepX
                fun y(value: Double) = size.height * (1f - ((value - axis.min) / span).coerceIn(0.0, 1.0).toFloat())

                mark?.takeIf { it in axis.min..axis.max }?.let {
                    drawLine(guide, Offset(0f, y(it)), Offset(size.width, y(it)), 1.dp.toPx())
                }
                segments(series).forEach { range ->
                    val line = Path()
                    for (i in range) {
                        val point = Offset(x(i), y(series[i]!!))
                        if (i == range.first) line.moveTo(point.x, point.y) else line.lineTo(point.x, point.y)
                    }
                    if (fill) {
                        drawPath(
                            Path().apply {
                                addPath(line)
                                lineTo(x(range.last), size.height)
                                lineTo(x(range.first), size.height)
                                close()
                            },
                            tone.copy(alpha = 0.18f),
                        )
                    }
                    drawPath(line, tone, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            },
    )
}

/** What sits under a reading's number: how much of the scale is gone, and where it has been. */
internal data class Level(
    val fraction: Double? = null,
    val bands: Band? = null,
    val trace: List<Double?>? = null,
    val axis: Axis = Axis(0.0, 1.0),
    val mark: Double? = null,
)

/** One reading with its level and its trace under it. */
@Composable
internal fun Gauge(label: String, value: String, tone: Tone?, level: Level = Level(), footnote: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Reading(label, value, tone)
        level.fraction?.let { Bar(it, tone.tint(), level.bands) }
        level.trace?.let { Sparkline(it, tone.tint(), level.axis, level.mark) }
        footnote?.let { Footnote(it) }
    }
}

/** A short fact — thread counts and kernel versions, which are facts rather than readings. */
@Composable
internal fun Chip(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
