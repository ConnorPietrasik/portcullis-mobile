package top.pietrasik.portcullis.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/**
 * The wall the home screen is laid on, and the slab carved out of it.
 *
 * Both are drawn rather than shipped as art: the wall takes any screen size and either colour mode
 * without an image per density, and a block's shade comes from its own position, so the wall is
 * the same wall after every recomposition.
 */

private const val CourseDp = 26f
private const val BlockDp = 68f
private const val JointDp = 2f
private const val BlockCornerDp = 1.5f

@Composable
fun StoneWall(modifier: Modifier = Modifier) {
    val wall = LocalWall.current
    Box(
        modifier.drawBehind {
            drawRect(wall.mortar)
            val course = CourseDp.dp.toPx()
            val block = BlockDp.dp.toPx()
            val joint = JointDp.dp.toPx()
            val corner = CornerRadius(BlockCornerDp.dp.toPx())

            var top = -joint
            var row = 0
            while (top < size.height) {
                val height = course * (0.85f + 0.3f * noise(row))
                // A running bond: every other course starts half a block along, so the joints
                // never line up into a seam running down the screen.
                var left = -block * (if (row % 2 == 0) 0f else 0.5f + 0.2f * noise(row + 977))
                var column = 0
                while (left < size.width) {
                    val width = block * (0.75f + 0.5f * noise(row * 31 + column * 7))
                    drawBlock(wall, left, top, width, height, corner, row * 31 + column * 7 + 5)
                    left += width + joint
                    column++
                }
                top += height + joint
                row++
            }
            // The wall sinks into shadow at the bottom of the screen, which is also where the
            // content is densest.
            drawRect(
                Brush.verticalGradient(
                    listOf(Color.Transparent, wall.mortar.copy(alpha = 0.55f)),
                ),
            )
        },
    )
}

private fun DrawScope.drawBlock(
    wall: Wall,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    corner: CornerRadius,
    seed: Int,
) {
    val face = lerp(wall.stoneLow, wall.stoneHigh, noise(seed))
    val size = Size(width, height)
    // The block is laid over its own darker copy, pushed down by the joint's width, so every
    // block reads as sitting proud of the mortar rather than painted on it.
    drawRoundRect(
        wall.mortar,
        topLeft = Offset(left, top + JointDp.dp.toPx()),
        size = size,
        cornerRadius = corner,
    )
    drawRoundRect(face, topLeft = Offset(left, top), size = size, cornerRadius = corner)
}

/** A stable number in [0,1) for a block. Recomposition must not reshuffle the wall. */
private fun noise(seed: Int): Float {
    var h = seed
    h = (h xor (h ushr 16)) * 0x45d9f3b
    h = (h xor (h ushr 16)) * 0x45d9f3b
    return ((h xor (h ushr 16)).toUInt() and 0xFFFFu).toFloat() / 65536f
}

private val SlabCorner = RoundedCornerShape(18.dp)
private val SlabEdge = 1.dp

/**
 * A block cut out of the wall, and what every reading on the home screen sits on.
 *
 * [onClick] makes it a way in, and the ripple is laid over the stone rather than under it.
 */
@Composable
fun Slab(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val wall = LocalWall.current
    Column(
        modifier
            .clip(SlabCorner)
            .background(Brush.verticalGradient(listOf(wall.stoneHigh, lerp(wall.stoneHigh, wall.mortar, 0.35f))))
            .border(SlabEdge, wall.mortar, SlabCorner)
            .then(
                if (onClick == null && onLongClick == null) {
                    Modifier
                } else {
                    Modifier.combinedClickable(
                        interactionSource = null,
                        indication = ripple(),
                        onClick = { onClick?.invoke() },
                        onLongClick = { onLongClick?.invoke() },
                    )
                },
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}
