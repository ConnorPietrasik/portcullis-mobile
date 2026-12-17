package top.pietrasik.portcullis.feature.panel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.pietrasik.portcullis.core.images.CREATE_MAX_BYTES
import top.pietrasik.portcullis.core.images.Prepared

/** What the painter could not do: the picture would not decode, the mask would be past create's
 *  cap, or the picture would not bake into one at all. */
private enum class MaskFault { Unreadable, TooBig, Unbaked }

/** The paint's colour on the stage, opaque — the layer is laid down at [TINT_ALPHA]. What is sent is
 *  black; this is what the painter shows. */
private const val TINT = 0xFF3D71FF.toInt()

/** The share of the picture the paint covers it by, so the picture reads through. */
private const val TINT_ALPHA = 0.6f

/** How far a blitted stage may drift from the replayed one's scale before the stage replays again. */
private const val BLIT_DRIFT = 1.25f

/** How many notches the brush slider has between its ends. */
private const val BRUSH_STEPS = 48

/** The stage's copy of the picture is sampled to stay under this: strokes live in the picture's own
 *  pixels and the export replays them, so the stage never needs a full decode, and a full-gate one
 *  would ask for a quarter of a gigabyte of bitmap. */
private const val STAGE_MAX_PIXELS = 16_000_000L

/**
 * The mask painter: the part of an edit's first picture the model may repaint, painted over it.
 *
 * Strokes are vectors in the picture's own pixels, and the export replays them into a canvas of that
 * picture's exact size — the size create compares against, since radiance compares the two and does
 * not resample. One replay serves the stage and the export, in the polarity radiance reads: opaque
 * black everywhere the picture stays, punched out to transparency wherever the paint went — the
 * transparency is what the model may repaint. Nothing is thresholded between what is seen and what
 * is sent.
 *
 * [attached] opens as the painting, so a mask already on the picture is refined rather than replaced.
 */
@Composable
internal fun MaskPainter(source: Prepared, attached: Masked?, onClose: () -> Unit, onApply: (Masked) -> Unit) {
    val picture = Size(source.width.toFloat(), source.height.toFloat())

    val stage = remember { mutableStateOf(IntSize.Zero) }
    val view = remember { mutableStateOf(MaskView()) }
    val erasing = remember { mutableStateOf(false) }
    val painted = remember { mutableStateOf(emptyList<Op>()) }
    val moving = remember { mutableStateOf<Stroke?>(null) }
    val history = remember {
        History<List<Op>>(onDrop = { gone, kept ->
            gone.flatten().filterIsInstance<Layer>().distinct()
                .forEach { layer -> if (kept.none { layer in it }) layer.bitmap.recycle() }
        })
    }
    val shot = remember { mutableStateOf<Bitmap?>(null) }
    val surfaces = remember { Surfaces() }
    val scope = rememberCoroutineScope()
    // The slider holds the brush's share, so there is one figure rather than two.
    val brush = rememberSliderState(BRUSH_OPENING, BRUSH_STEPS, BRUSH_MIN..BRUSH_MAX)
    var busy by remember { mutableStateOf(false) }
    var fault by remember { mutableStateOf<MaskFault?>(null) }

    // Back closes the painter rather than the page under it.
    BackHandler(onBack = onClose)

    LaunchedEffect(source, attached) {
        val decoded = withContext(Dispatchers.Default) { decode(source.data, STAGE_MAX_PIXELS) }
        shot.value = decoded
        if (decoded == null) {
            fault = MaskFault.Unreadable
            return@LaunchedEffect
        }
        attached?.let { mask ->
            withContext(Dispatchers.Default) { layerOf(mask) }?.let { painted.value = listOf(it) }
        }
    }

    DisposableEffect(shot.value) {
        val held = shot.value
        onDispose { held?.recycle() }
    }

    // What the painter baked and staged is its own to free: every layer once, as the painter leaves.
    DisposableEffect(Unit) {
        onDispose {
            (listOf(painted.value) + history.release()).flatten().filterIsInstance<Layer>().distinct()
                .forEach { layer -> layer.bitmap.recycle() }
            surfaces.painted?.bitmap?.recycle()
            surfaces.frame?.bitmap?.recycle()
        }
    }

    fun commit(next: List<Op>) {
        history.commit(painted.value, next)
        painted.value = next
    }

    fun apply() {
        scope.launch {
            busy = true
            val baked = withContext(Dispatchers.Default) { runCatching { maskOf(source, painted.value, moving.value) } }
            busy = false
            val mask = baked.getOrNull()
            when {
                baked.isFailure -> fault = MaskFault.Unbaked
                mask == null -> fault = MaskFault.TooBig
                else -> onApply(mask)
            }
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.gen_mask_title), style = MaterialTheme.typography.headlineSmall)
            Footnote(stringResource(R.string.gen_mask_hint))

            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .onGloballyPositioned { stage.value = it.size },
            ) {
                val shown = shot.value
                if (shown == null) {
                    Footnote(stringResource(R.string.gen_mask_reading))
                } else {
                    Canvas(Modifier.fillMaxSize()) {
                        val scale = scaleOf(view.value, size, picture)
                        val left = originOf(view.value, size, picture)
                        drawIntoCanvas { canvas ->
                            val at = Matrix().apply { setScale(scale, scale); postTranslate(left.x, left.y) }
                            canvas.nativeCanvas.drawBitmap(shown, at, Paint().apply { isFilterBitmap = true })
                        }
                    }
                    Canvas(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                gestures(
                                    Gestures(source, picture, stage, view, moving, erasing, brush) {
                                        commit(painted.value + it)
                                    },
                                )
                            },
                    ) {
                        drawPaint(surfaces, view.value, painted.value, moving.value, size, picture)
                    }
                }
            }

            fault?.let {
                Footnote(
                    stringResource(
                        when (it) {
                            MaskFault.Unreadable -> R.string.gen_mask_unreadable
                            MaskFault.TooBig -> R.string.gen_mask_too_big
                            MaskFault.Unbaked -> R.string.gen_mask_unbaked
                        },
                    ),
                    Tone.Crit,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Option(stringResource(R.string.gen_mask_brush), chosen = !erasing.value) { erasing.value = false }
                Option(stringResource(R.string.gen_mask_erase), chosen = erasing.value) { erasing.value = true }
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // The state is what the painter reads; the drag only reports, so the state is
                    // what a slide writes.
                    Slider(state = brush, onValueChange = { brush.value = it }, modifier = Modifier.weight(1f))
                    Footnote(
                        stringResource(R.string.gen_mask_brush_px, brushPx(brush.value, source.width, source.height).roundToInt()),
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Option(stringResource(R.string.gen_mask_undo), chosen = false, enabled = history.canUndo && !busy) {
                    history.undo(painted.value)?.let { painted.value = it }
                }
                Option(stringResource(R.string.gen_mask_redo), chosen = false, enabled = history.canRedo && !busy) {
                    history.redo(painted.value)?.let { painted.value = it }
                }
                Option(stringResource(R.string.gen_mask_invert), chosen = false, enabled = !busy) {
                    scope.launch {
                        val flipped = withContext(Dispatchers.Default) { invertOf(source, painted.value, moving.value) }
                        flipped?.let { commit(listOf(it)) }
                    }
                }
                Option(stringResource(R.string.gen_mask_clear), chosen = false, enabled = painted.value.isNotEmpty() && !busy) {
                    commit(emptyList())
                }
                Option(stringResource(R.string.gen_mask_fit), chosen = false, enabled = view.value != MaskView()) {
                    view.value = MaskView()
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Option(stringResource(R.string.gen_mask_cancel), chosen = false) { onClose() }
                Option(
                    stringResource(if (busy) R.string.gen_mask_applying else R.string.gen_mask_apply),
                    chosen = false,
                    enabled = !busy && shot.value != null && painted.value.isNotEmpty(),
                ) { apply() }
            }
        }
    }
}

/** What the stage's gestures read and move. */
private class Gestures(
    val source: Prepared,
    val picture: Size,
    val stage: MutableState<IntSize>,
    val view: MutableState<MaskView>,
    val moving: MutableState<Stroke?>,
    val erasing: MutableState<Boolean>,
    val brush: SliderState,
    val commit: (Stroke) -> Unit,
)

/**
 * One finger paints, two zoom and move the picture, and a finger left over from a pinch keeps moving
 * it — a stroke begun as one comes up is not what the hand meant.
 *
 * A second finger drops the stroke in flight: its pixels are already in the path, and a stroke nobody
 * finished should not ride.
 */
private suspend fun PointerInputScope.gestures(painting: Gestures) {
    awaitPointerEventScope {
        while (true) {
            var changes = listOf(awaitFirstDown(requireUnconsumed = false))
            var span = 0f
            var middle = Offset.Zero
            var fingers = 0
            var previous = 0
            var stroke: Stroke? = null
            while (true) {
                val held = Size(painting.stage.value.width.toFloat(), painting.stage.value.height.toFloat())
                val down = changes.count { it.pressed }
                when {
                    down >= 2 -> {
                        stroke = null
                        painting.moving.value = null
                        fingers = down
                        val where = centreOf(changes)
                        val spread = spanOf(changes)
                        if (previous == down && span > 0f && spread > 0f) {
                            painting.view.value = painting.view.value
                                .panned(where.x - middle.x, where.y - middle.y, held, painting.picture)
                                .zoomed(spread / span, where, held, painting.picture)
                        }
                        span = spread
                        middle = where
                    }
                    down == 1 && fingers >= 2 -> {
                        val where = centreOf(changes)
                        if (previous == 1) {
                            painting.view.value = painting.view.value
                                .panned(where.x - middle.x, where.y - middle.y, held, painting.picture)
                        }
                        middle = where
                    }
                    down == 1 -> {
                        val where = painting.view.value
                            .toPicture(changes.first { it.pressed }.position, held, painting.picture)
                        val running = stroke
                            ?: Stroke(
                                painting.erasing.value,
                                brushPx(painting.brush.value, painting.source.width, painting.source.height),
                            ).also { stroke = it; painting.moving.value = it }
                        // A point counts once the finger has moved a picture pixel, so a held one does
                        // not fill the path with the same point.
                        val last = running.pts.size
                        if (running.isTap() ||
                            hypot(where.x - running.pts[last - 2], where.y - running.pts[last - 1]) >= 1f
                        ) {
                            running.pts.add(where.x)
                            running.pts.add(where.y)
                        }
                    }
                    else -> break
                }
                changes.forEach { it.consume() }
                previous = down
                changes = awaitPointerEvent().changes
            }
            stroke?.let { painting.commit(it) }
            painting.moving.value = null
        }
    }
}

/**
 * The painting on the stage: the committed paint replayed when the painting or the scale changed,
 * blitted when only the view moved, the stroke under the finger drawn over it, and the whole laid
 * down at [TINT_ALPHA].
 *
 * Both bitmaps are the stage's own size — the picture's pixels are wanted only by the export, and
 * replaying every stroke on every pointer move is the one thing a finger would feel.
 */
private fun DrawScope.drawPaint(
    surfaces: Surfaces,
    view: MaskView,
    ops: List<Op>,
    moving: Stroke?,
    box: Size,
    picture: Size,
) {
    if (box.width < 1f || box.height < 1f) return
    val scale = scaleOf(view, box, picture)
    val left = originOf(view, box, picture)
    val width = box.width.roundToInt()
    val height = box.height.roundToInt()

    val painted = surfaces.painted?.takeIf { it.bitmap.width == width && it.bitmap.height == height }
        ?: Surface(width, height).also {
            surfaces.painted = it
            surfaces.frame = null
            surfaces.view = null
        }
    val replayed = surfaces.view
    val base = if (replayed == null || surfaces.ops != ops) 0f else scaleOf(replayed, box, picture)
    val replays = base == 0f || scale > base * BLIT_DRIFT || scale < base / BLIT_DRIFT
    if (replays) {
        replay(painted, ops, null, flip = false, scale = scale, left = left.x, top = left.y)
        surfaces.view = view
        surfaces.ops = ops
    }
    val frame = surfaces.frame?.takeIf { it.bitmap.width == width && it.bitmap.height == height }
        ?: Surface(width, height).also { surfaces.frame = it }

    frame.canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
    if (replays || replayed == view) {
        frame.canvas.drawBitmap(painted.bitmap, 0f, 0f, null)
    } else if (replayed != null) {
        // A pan or a pinch's in-between scale blits the replayed stage instead of replaying it:
        // the two views differ by one similarity, and a filtered blit of stage pixels costs a
        // fraction of a replay from the picture's own.
        val from = originOf(replayed, box, picture)
        val grew = scale / base
        frame.canvas.drawBitmap(
            painted.bitmap,
            Matrix().apply { setScale(grew, grew); postTranslate(left.x - grew * from.x, left.y - grew * from.y) },
            Paint().apply { isFilterBitmap = true },
        )
    }
    moving?.let { op ->
        frame.canvas.transformed(view(scale, left)) { stroke(it, op, flip = false) }
    }

    drawImage(frame.bitmap.asImageBitmap(), Offset.Zero, alpha = TINT_ALPHA)
}

/** A layer is a painting already baked: what [invertOf], or a mask already on the picture, leaves. */
internal class Layer(val bitmap: Bitmap) : Op

/** A bitmap and the canvas that draws into it: API 37's `Bitmap` has no `getCanvas`, so the two are
 *  made together and kept together. */
private class Surface(width: Int, height: Int) {
    val bitmap: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
}

/** The stage's two surfaces, and what the committed paint was last replayed for. */
private class Surfaces {
    var painted: Surface? = null
    var frame: Surface? = null
    var view: MaskView? = null
    var ops: List<Op>? = null
}

/** The view's transform: [scale] picture pixels to the target, from ([left], [top]). */
private fun view(scale: Float, left: Offset) = Matrix().apply { setScale(scale, scale); postTranslate(left.x, left.y) }

/** [block] on a canvas carrying the view's transform, and the canvas as it was after. */
private inline fun android.graphics.Canvas.transformed(at: Matrix, block: (android.graphics.Canvas) -> Unit) {
    save()
    concat(at)
    block(this)
    restore()
}

/**
 * One replay of the painting into [target]: the tinted layer the stage draws, or — [flip] — the mask
 * itself.
 *
 * [scale] is target pixels per picture pixel and ([left], [top]) the picture's top-left in the
 * target, which is the whole difference between the stage and the export.
 */
private fun replay(
    target: Surface,
    ops: List<Op>,
    moving: Stroke?,
    flip: Boolean,
    scale: Float,
    left: Float,
    top: Float,
) {
    val canvas = target.canvas
    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
    if (flip) {
        // The ground the paint is punched out of: opaque over all of it.
        val ground = Paint().apply { color = Color.BLACK }
        canvas.drawRect(0f, 0f, target.bitmap.width.toFloat(), target.bitmap.height.toFloat(), ground)
    }
    canvas.transformed(view(scale, Offset(left, top))) { on ->
        ops.forEach { op ->
            when (op) {
                is Layer -> {
                    // A layer is already in the paint's polarity: it goes down as it stands on the
                    // stage, and punches the mask's ground on the export.
                    val held = Paint().apply {
                        isFilterBitmap = true
                        xfermode = if (flip) PorterDuffXfermode(PorterDuff.Mode.DST_OUT) else null
                    }
                    on.drawBitmap(
                        op.bitmap,
                        null,
                        RectF(0f, 0f, op.bitmap.width.toFloat(), op.bitmap.height.toFloat()),
                        held,
                    )
                }
                is Stroke -> stroke(on, op, flip)
            }
        }
        moving?.let { stroke(on, it, flip) }
    }
}

/**
 * One stroke into [canvas], which already carries the view's transform.
 *
 * In the mask's polarity the two tools swap: painting punches the ground out, erasing fills it back.
 */
private fun stroke(canvas: android.graphics.Canvas, op: Stroke, flip: Boolean) {
    val paint = Paint().apply {
        color = if (flip) Color.BLACK else TINT
        xfermode = if (op.erase == flip) null else PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        style = Paint.Style.STROKE
        strokeWidth = op.px
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    if (op.isTap()) {
        paint.style = Paint.Style.FILL
        canvas.drawCircle(op.pts[0], op.pts[1], op.px / 2f, paint)
        return
    }
    val path = Path()
    path.moveTo(op.pts[0], op.pts[1])
    for (at in 2 until op.pts.size step 2) path.lineTo(op.pts[at], op.pts[at + 1])
    canvas.drawPath(path, paint)
}

/**
 * A mask already on the picture, as the painting that made it: the paint over the pixels its alpha
 * leaves, which is what may change. Composed rather than thresholded, so an edge that fades keeps its
 * share.
 */
private fun layerOf(mask: Masked): Layer? = runCatching {
    val decoded = decode(mask.picture.data) ?: return null
    val layer = Surface(decoded.width, decoded.height)
    layer.canvas.drawRect(0f, 0f, layer.bitmap.width.toFloat(), layer.bitmap.height.toFloat(), Paint().apply { color = TINT })
    val punch = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT); isFilterBitmap = true }
    layer.canvas.drawBitmap(decoded, 0f, 0f, punch)
    decoded.recycle()
    Layer(layer.bitmap)
}.getOrNull()

/**
 * The painting's complement, baked: the paint over everything the painting left alone, which is the
 * quick way round an everything-but edit. Undo steps back to the strokes it replaced.
 */
private fun invertOf(source: Prepared, ops: List<Op>, moving: Stroke?): Layer? = runCatching {
    val painted = Surface(source.width, source.height)
    replay(painted, ops, moving, flip = false, scale = 1f, left = 0f, top = 0f)
    val flipped = Surface(source.width, source.height)
    flipped.canvas.drawRect(0f, 0f, flipped.bitmap.width.toFloat(), flipped.bitmap.height.toFloat(), Paint().apply { color = TINT })
    flipped.canvas.drawBitmap(painted.bitmap, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) })
    Layer(flipped.bitmap)
}.getOrNull()

/**
 * The painting as the mask create takes: a png of the picture's exact size, its paint punched out to
 * transparency. Null when the png would be past create's cap; a picture that will not bake throws.
 */
private fun maskOf(source: Prepared, ops: List<Op>, moving: Stroke?): Masked? {
    val mask = Surface(source.width, source.height)
    replay(mask, ops, moving, flip = true, scale = 1f, left = 0f, top = 0f)
    val out = ByteArrayOutputStream()
    mask.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    mask.bitmap.recycle()
    val data = out.toByteArray()
    if (data.size > CREATE_MAX_BYTES) return null
    return Masked(Prepared("image/png", data, source.width, source.height))
}

/** Decodes [data] whole, or — [budget] set — sampled to stay under [budget] pixels, which only the
 *  stage's copy ever needs; a layer rides into the export at the picture's own pixels. */
private fun decode(data: ByteArray, budget: Long? = null): Bitmap? = runCatching {
    var sample = 1
    if (budget != null) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        while (bounds.outWidth.toLong() / sample * (bounds.outHeight.toLong() / sample) > budget) sample *= 2
    }
    BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

/** The middle of the first two pointers down. */
private fun centreOf(changes: List<PointerInputChange>): Offset {
    val down = changes.filter { it.pressed }.take(2)
    return Offset(
        down.sumOf { it.position.x.toDouble() }.toFloat() / down.size,
        down.sumOf { it.position.y.toDouble() }.toFloat() / down.size,
    )
}

/** How far apart the first two pointers down are. */
private fun spanOf(changes: List<PointerInputChange>): Float {
    val down = changes.filter { it.pressed }
    if (down.size < 2) return 0f
    return hypot(down[0].position.x - down[1].position.x, down[0].position.y - down[1].position.y)
}
