package top.pietrasik.portcullis.core.images

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import android.util.Base64
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import kotlin.math.floor
import kotlin.math.sqrt

/** create's own gates on a picture: magic-checked format, 16 MiB, 64 MP. Mirrored so a picture
 *  that would be refused at submit is shrunk here instead. */
const val CREATE_MAX_BYTES = 16L * 1024 * 1024
const val CREATE_MAX_PIXELS = 64_000_000L

private const val QUALITY = 90
private const val QUALITY_FLOOR = 40

/** A picture read off the phone, ready to ride a create body or be filed in the gallery. */
class Prepared(val mime: String, val data: ByteArray, val width: Int, val height: Int) {

    val bytes: Long get() = data.size.toLong()

    /** The picture as a base64 data: URL, in the shape create's `images` and `mask` take. */
    fun dataUrl(): String = "data:$mime;base64," + Base64.encodeToString(data, Base64.NO_WRAP)
}

/** What a picked file is before anything is done to it. Null when it cannot be read as a picture. */
class Probe(val mime: String?, val width: Int, val height: Int, val bytes: Long)

/** Says what [uri] holds, untouched. Null when it cannot be read as a picture. */
fun probe(context: Context, uri: Uri): Probe? {
    val data = read(context, uri) ?: return null
    val (width, height) = bounds(data) ?: return null
    val orientation = exifOrientation(context, uri)
    // The turning orientations trade the stored sides for the ones the picture shows.
    val shown = if (orientation >= ExifInterface.ORIENTATION_TRANSPOSE) height to width else width to height
    return Probe(sniffMime(data), shown.first, shown.second, data.size.toLong())
}

/**
 * Prepares [uri] for a create body: as picked when create would take it, a JPEG re-encoded when it
 * would not — past [maxPx] of area, past create's gates, an odd format, or carrying an EXIF
 * rotation — so the dimensions reported are the ones that ride.
 *
 * [maxPx] is a picture AREA, so the scale comes from the area and the aspect stands. Quality is
 * left alone: only the bytes over create's gate are spent, stepping down from [QUALITY].
 */
fun prepare(context: Context, uri: Uri, maxPx: Long): Prepared? {
    val data = read(context, uri) ?: return null
    val (width, height) = bounds(data) ?: return null
    val mime = sniffMime(data)
    val pixels = width.toLong() * height
    val orientation = exifOrientation(context, uri)
    val over = pixels > minOf(maxPx, CREATE_MAX_PIXELS) || data.size > CREATE_MAX_BYTES
    if (mime != null && !over && orientation == ExifInterface.ORIENTATION_NORMAL) {
        return Prepared(mime, data, width, height)
    }
    // Four times the target, so the sample decodes near it; landing a hair under the target
    // costs a few pixels and is fine.
    val bitmap = decode(data, sampleFor(width, height, maxPx * 4))?.let { upright(it, orientation) }
        ?: return null
    val fitted = fitArea(bitmap, maxPx)
    val jpeg = jpeg(fitted, CREATE_MAX_BYTES) ?: run { fitted.recycle(); return null }
    val prepared = Prepared("image/jpeg", jpeg, fitted.width, fitted.height)
    fitted.recycle()
    return prepared
}

/** Downscales [uri] so its longest side is at most [maxEdge], re-encoded as JPEG with its EXIF
 *  rotation applied. */
fun shrink(context: Context, uri: Uri, maxEdge: Int): Prepared? {
    val data = read(context, uri) ?: return null
    val (width, height) = bounds(data) ?: return null
    val orientation = exifOrientation(context, uri)
    // Sample until the decoded long side is under twice the target, then scale exactly: the
    // decode stays small and the result lands on the number that was asked for.
    var sample = 1
    while (maxOf(width, height) / (sample * 2) >= maxEdge) sample *= 2
    val bitmap = decode(data, sample)?.let { upright(it, orientation) } ?: return null
    val fitted = fit(bitmap, maxEdge)
    val jpeg = jpeg(fitted, null) ?: run { fitted.recycle(); return null }
    val prepared = Prepared("image/jpeg", jpeg, fitted.width, fitted.height)
    fitted.recycle()
    return prepared
}

/** [bitmap] scaled so its long side is at most [maxEdge], exactly. */
private fun fit(bitmap: Bitmap, maxEdge: Int): Bitmap {
    val long = maxOf(bitmap.width, bitmap.height)
    if (long <= maxEdge) return bitmap
    val factor = maxEdge.toFloat() / long
    return at(bitmap, maxOf(1, Math.round(bitmap.width * factor)), maxOf(1, Math.round(bitmap.height * factor)))
}

/** [bitmap] scaled so its area is at most [maxPx], the aspect kept. */
private fun fitArea(bitmap: Bitmap, maxPx: Long): Bitmap {
    val (width, height) = fitSides(bitmap.width, bitmap.height, maxPx)
    return at(bitmap, width, height)
}

/** [bitmap] at [width]x[height]; the input is recycled when that is a new bitmap. */
private fun at(bitmap: Bitmap, width: Int, height: Int): Bitmap {
    if (width == bitmap.width && height == bitmap.height) return bitmap
    val out = Bitmap.createScaledBitmap(bitmap, width, height, true)
    if (out != bitmap) bitmap.recycle()
    return out
}

/** Files [data] in the gallery's `Pictures/[album]` folder under [name]. Writing there needs no
 *  permission; false when the insert or the write fails, and a failed row is taken back out. */
fun saveJpeg(context: Context, album: String, name: String, data: ByteArray): Boolean {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$album")
    }
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    val stream = runCatching { resolver.openOutputStream(uri) }.getOrNull()
    if (stream == null) {
        runCatching { resolver.delete(uri, null) }
        return false
    }
    val wrote = runCatching { stream.use { it.write(data) } }.isSuccess
    if (!wrote) runCatching { resolver.delete(uri, null) }
    return wrote
}

// ─────────────────────────── the reading, kept pure where it can be ───────────────────────────

/** The format from the leading bytes — the check create itself runs: png, jpeg or webp, or null
 *  for anything else. */
internal fun sniffMime(data: ByteArray): String? {
    fun prefix(offset: Int, vararg magic: Int) =
        magic.size <= data.size - offset &&
            magic.withIndex().all { (i, b) -> data[offset + i].toInt() and 0xFF == b }
    return when {
        prefix(0, 0x89, 0x50, 0x4E, 0x47) -> "image/png"
        prefix(0, 0xFF, 0xD8, 0xFF) -> "image/jpeg"
        // WebP rides a RIFF container, with the format spelled at byte eight.
        prefix(0, 0x52, 0x49, 0x46, 0x46) && prefix(8, 0x57, 0x45, 0x42, 0x50) -> "image/webp"
        else -> null
    }
}

/** The smallest power-of-two `inSampleSize` that brings the decoded pixels under [budget]. */
internal fun sampleFor(width: Int, height: Int, budget: Long): Int {
    var sample = 1
    while ((width.toLong() / sample) * (height.toLong() / sample) > budget) sample *= 2
    return sample
}

/**
 * [width]x[height] brought down to [maxPx] of area, or left as it stands when it is already
 * inside — a picture is never scaled up to fill a target.
 *
 * Both sides floor, so the result is at or under [maxPx] and never a pixel over it.
 */
internal fun fitSides(width: Int, height: Int, maxPx: Long): Pair<Int, Int> {
    val pixels = width.toLong() * height
    if (pixels <= maxPx) return width to height
    val factor = sqrt(maxPx.toDouble() / pixels)
    val scaled = { side: Int -> maxOf(1, floor(side * factor).toInt()) }
    return scaled(width) to scaled(height)
}

// ─────────────────────────── the decoding ───────────────────────────

private fun read(context: Context, uri: Uri): ByteArray? =
    runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()

private fun bounds(data: ByteArray): Pair<Int, Int>? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    return options.outWidth to options.outHeight
}

private fun decode(data: ByteArray, sample: Int): Bitmap? = BitmapFactory.decodeByteArray(
    data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }
)

/** The stored orientation, or NORMAL when the format carries none — a webp carries none, and a
 *  phone that bakes the rotation into its pixels stores no tag. */
private fun exifOrientation(context: Context, uri: Uri): Int = runCatching {
    context.contentResolver.openInputStream(uri)
        ?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        ?: ExifInterface.ORIENTATION_NORMAL
}.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

/** Applies the EXIF orientation to a decoded bitmap. The mirrored corners are a rotation and a
 *  flip, in the order the orientation constants spell. */
private fun upright(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
            matrix.postRotate(180f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.postRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.postRotate(270f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        else -> return bitmap
    }
    val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
    if (out != bitmap) bitmap.recycle()
    return out
}

/** JPEG at the highest quality that fits under [capBytes]; the floor stands rather than looping.
 *  Null when the encoder fails. */
private fun jpeg(bitmap: Bitmap, capBytes: Long?): ByteArray? {
    var quality = QUALITY
    while (true) {
        val out = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null
        val data = out.toByteArray()
        if (capBytes == null || data.size <= capBytes || quality <= QUALITY_FLOOR) return data
        quality -= 10
    }
}
