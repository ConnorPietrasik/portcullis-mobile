package top.pietrasik.portcullis.feature.panel

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.max
import kotlin.math.min

/**
 * The painter's model: what a stroke is, the view the picture sits in, and the undo pair.
 *
 * Nothing here draws, so a wrong figure — a stroke a zoom misplaced, a pan that loses the picture —
 * is a test rather than something found by eye on the phone.
 */

/** The brush as a share of the picture's shorter side. */
internal const val BRUSH_MIN = 0.5f
internal const val BRUSH_MAX = 25f

/** The share the painter opens on. */
internal const val BRUSH_OPENING = 4f

/** How far past the whole picture the zoom goes. */
internal const val ZOOM_MAX = 16f

/** How far a pan may run past the overflow, as a share of the part on screen. */
private const val PAN_SLACK = 0.4f

/** The brush's width in the picture's pixels. Never under one: a stroke that thin paints nothing. */
internal fun brushPx(percent: Float, width: Int, height: Int): Float =
    max(1f, percent / 100f * min(width, height))

/** What a painting is made of: strokes, or a layer the painter has already baked. */
internal sealed interface Op

/**
 * A stroke: what it does, how wide it is in the picture's pixels, and the points it went through.
 *
 * The points are observable, so the draw reads the stroke under the finger without being nudged.
 */
internal class Stroke(
    val erase: Boolean,
    val px: Float,
    val pts: SnapshotStateList<Float> = mutableStateListOf(),
) : Op {

    /** A tap is one point, and a stroked path through a single point draws nothing — it is a dot. */
    fun isTap(): Boolean = pts.size <= 2
}

/** Where the picture sits: 1.0 is the whole picture in the stage, the offsets are stage pixels. */
internal data class MaskView(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f)

/** Stage pixels per picture pixel with the whole picture in the stage. */
internal fun fitOf(stage: Size, picture: Size): Float = when {
    stage.width <= 0f || stage.height <= 0f || picture.width <= 0f || picture.height <= 0f -> 1f
    else -> min(stage.width / picture.width, stage.height / picture.height)
}

/** Stage pixels per picture pixel as the view leaves it. */
internal fun scaleOf(view: MaskView, stage: Size, picture: Size): Float = fitOf(stage, picture) * view.zoom

/** The picture's top-left in stage pixels: centred, then moved by the view. */
internal fun originOf(view: MaskView, stage: Size, picture: Size): Offset {
    val scale = scaleOf(view, stage, picture)
    return Offset(
        stage.width / 2f + view.x - picture.width * scale / 2f,
        stage.height / 2f + view.y - picture.height * scale / 2f,
    )
}

/** The picture pixel under a stage point — where a finger lands, in the pixels a stroke is kept in. */
internal fun MaskView.toPicture(at: Offset, stage: Size, picture: Size): Offset {
    val scale = scaleOf(this, stage, picture)
    val from = originOf(this, stage, picture)
    return Offset((at.x - from.x) / scale, (at.y - from.y) / scale)
}

/**
 * Zoom about a stage point — the middle of the stage where no finger is on one — keeping the picture
 * pixel under it where it was.
 */
internal fun MaskView.zoomed(factor: Float, focus: Offset, stage: Size, picture: Size): MaskView {
    val fit = fitOf(stage, picture)
    val to = (zoom * factor).coerceIn(1f, ZOOM_MAX)
    if (to == zoom) return this
    // The picture pixel under the focus keeps it: the origin moves by the ratio of the two scales.
    val grew = to / zoom
    val left = originOf(this, stage, picture)
    return placed(
        to,
        focus.x - (focus.x - left.x) * grew - stage.width / 2f + picture.width * fit * to / 2f,
        focus.y - (focus.y - left.y) * grew - stage.height / 2f + picture.height * fit * to / 2f,
        stage,
        picture,
    )
}

/** Move the view by a drag. */
internal fun MaskView.panned(dx: Float, dy: Float, stage: Size, picture: Size): MaskView =
    placed(zoom, x + dx, y + dy, stage, picture)

/** The view at [zoom] and an unclamped offset, clamped to what keeps the picture reachable. */
private fun MaskView.placed(zoom: Float, x: Float, y: Float, stage: Size, picture: Size): MaskView {
    val scale = fitOf(stage, picture) * zoom
    return MaskView(zoom, clampPan(x, picture.width * scale, stage.width), clampPan(y, picture.height * scale, stage.height))
}

/** A pan may run past the overflow only by a share of the part on screen: nudged, never lost. */
internal fun clampPan(value: Float, drawn: Float, stage: Float): Float {
    val reach = max(0f, (drawn - stage) / 2f) + min(drawn, stage) * PAN_SLACK
    return value.coerceIn(-reach, reach)
}

/**
 * Undo and redo over committed paintings, [depth] deep.
 *
 * Both stacks are observable so the buttons light up, and a painting of strokes undoes for the cost
 * of a list reference. What the depth and a commit push out is handed to [onDrop] with the paintings
 * that remain, so a baked layer's pixels are freed once, and only once nothing walks them.
 */
internal class History<T>(
    private val depth: Int = DEPTH,
    private val onDrop: (gone: List<T>, kept: List<T>) -> Unit = { _, _ -> },
) {

    private val back = mutableStateListOf<T>()
    private val forward = mutableStateListOf<T>()

    val canUndo: Boolean get() = back.isNotEmpty()

    val canRedo: Boolean get() = forward.isNotEmpty()

    /** Records the change from [before] to [after]. What redo could have restored is gone. */
    fun commit(before: T, after: T) {
        back.add(before)
        val gone = ArrayList<T>()
        while (back.size > depth) gone += back.removeAt(0)
        gone += forward
        forward.clear()
        if (gone.isNotEmpty()) onDrop(gone, back + listOf(after))
    }

    /** Steps back to what came before [to], which redo can then put back. */
    fun undo(to: T): T? {
        val previous = back.removeLastOrNull() ?: return null
        forward.add(to)
        return previous
    }

    /** Steps forward to what [to] replaced, which undo can then take back. */
    fun redo(to: T): T? {
        val next = forward.removeLastOrNull() ?: return null
        back.add(to)
        return next
    }

    /** Empties both stacks, handing back what they held, for a caller freeing what only it walks. */
    fun release(): List<T> {
        val held = back + forward
        back.clear()
        forward.clear()
        return held
    }
}

private const val DEPTH = 40
