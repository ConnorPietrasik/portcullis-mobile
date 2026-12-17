package top.pietrasik.portcullis.core.video

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.LanczosResample
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/** create's gate on a v2v's source clip: mp4 or webm by magic, and 32 MiB each — the pictures'
 *  gate is 16, which is why this one carries its own name. Mirrored so a clip that would be
 *  refused at submit is exported down here instead. */
const val CLIP_MAX_BYTES = 32L * 1024 * 1024

/** The longest side a source clip is worth. Radiance decodes one to at most this a side
 *  (minimaxh3's `kEncMaxSide`) however large the file is, so the pixels past it are paid for twice —
 *  once on a metered link, once by an encoder that drops them. */
internal const val CREATE_MAX_SIDE = 256

/** Frames per second above this are waste the same way: the model keeps at most 289 frames of a clip
 *  however long it runs, which is under this rate for anything past a few seconds. */
internal const val CREATE_MAX_FPS = 30

/** Where the bitrate lands for a clip of [seconds] at a whole-file budget of [cap]: as much of the
 *  cap as its length allows, and no more than the top of the band — [CREATE_MAX_SIDE] is what the
 *  frame is decoded to, so anything above it is spent and never seen. An unknown length takes the top
 *  of the band; the file is checked whatever it is. */
internal fun bitrateFor(cap: Long, seconds: Double): Int {
    val bits = (cap * VIDEO_SHARE).toLong() * 8
    return (bits / seconds.toLong().coerceAtLeast(1)).toInt().coerceIn(BITRATE_FLOOR, BITRATE_MAX)
}

/** The sides [width]x[height] shows once a [rotation] tag is applied: a quarter turn trades them. */
internal fun shown(width: Int, height: Int, rotation: Int): Pair<Int, Int> =
    if (rotation == 90 || rotation == 270) height to width else width to height

/** The format from the leading bytes — the check create itself runs: mp4 or webm, and null for
 *  anything else, a phone's `.mov` among them. */
internal fun sniff(data: ByteArray): String? {
    fun at(offset: Int, vararg magic: Int) =
        magic.withIndex().all { (i, byte) -> data.getOrNull(offset + i)?.toInt()?.and(0xFF) == byte }
    return when {
        at(0, 0x1A, 0x45, 0xDF, 0xA3) -> "video/webm"
        at(4, 'f'.code, 't'.code, 'y'.code, 'p'.code) -> "video/mp4"
        else -> null
    }
}

/** Whether [probe] rides as it stands: a format create takes, inside the byte cap, the longest side
 *  the model keeps, a frame rate it does not discard, and no rotation tag — the export is what turns
 *  one into pixels. Everything else is worth an export, which is also where a container create would
 *  refuse becomes an mp4. */
internal fun rides(probe: Probe): Boolean = probe.mime != null &&
    probe.bytes in 1..CLIP_MAX_BYTES && maxOf(probe.width, probe.height) <= CREATE_MAX_SIDE &&
    probe.fps <= CREATE_MAX_FPS && probe.rotation == 0

/** A clip read off the phone, ready to ride a create body's `clips`. [width] and [height] are the
 *  sides it shows — what an export keeps, and what a job's frame is matched against. */
class Prepared(val mime: String, val data: ByteArray, val width: Int, val height: Int) {

    val bytes: Long get() = data.size.toLong()

    /** The clip as a base64 data: URL, in the shape create's `clips` takes. */
    fun dataUrl(): String = "data:$mime;base64," + Base64.encodeToString(data, Base64.NO_WRAP)
}

/** What a picked file is before anything is done to it: the format's name if create takes it, the
 *  sides it shows, its rotation tag, its length, its frame rate and its size. Null when it holds no
 *  video at all. */
class Probe(
    val mime: String?,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val seconds: Double,
    val fps: Int,
    val bytes: Long,
)

/** Says what [uri] holds, untouched. Null when nothing video can be read from it. */
suspend fun probe(context: Context, uri: Uri): Probe? = withContext(Dispatchers.IO) {
    val reading = measured { setDataSource(context, uri) } ?: return@withContext null
    val (w, h) = sides(reading) ?: return@withContext null
    Probe(
        mime = sniff(head(context, uri)),
        width = w,
        height = h,
        rotation = reading.rotation?.toIntOrNull() ?: 0,
        seconds = (reading.duration?.toLongOrNull() ?: 0L) / 1000.0,
        fps = rate(context, uri),
        bytes = size(context, uri),
    )
}

/** The retriever's readings of one source, in the strings it hands them back as. */
private class Reading(val width: String?, val height: String?, val rotation: String?, val duration: String?)

/** [open] pointed at a source, read by a retriever; null when it cannot be read as video. */
private fun measured(open: MediaMetadataRetriever.() -> Unit): Reading? = runCatching {
    MediaMetadataRetriever().use { retriever ->
        retriever.open()
        Reading(
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH),
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION),
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION),
        )
    }
}.getOrNull()

/** The sides [reading] shows, or null when it holds no video. */
private fun sides(reading: Reading): Pair<Int, Int>? {
    val width = reading.width?.toIntOrNull() ?: return null
    val height = reading.height?.toIntOrNull() ?: return null
    if (width <= 0 || height <= 0) return null
    return shown(width, height, reading.rotation?.toIntOrNull() ?: 0)
}

/**
 * Prepares [uri] for a create body: as picked when create would take it, exported to
 * [CREATE_MAX_SIDE] and [CREATE_MAX_FPS] when it would not — past either, rotation-tagged, or in a
 * format the door refuses.
 *
 * Null when no video could be read from it, when the export failed, or when what came out is still
 * past the byte gate — a clip minutes long is the one that gets there.
 */
suspend fun prepare(context: Context, uri: Uri): Prepared? {
    val probe = probe(context, uri) ?: return null
    val mime = probe.mime
    val clip = if (mime != null && rides(probe)) {
        withContext(Dispatchers.IO) { read(context, uri) }?.let { Prepared(mime, it, probe.width, probe.height) }
    } else {
        exported(context, uri, probe)
    }
    return clip?.takeIf { it.bytes in 1..CLIP_MAX_BYTES }
}

/** [uri] scaled and re-encoded, and the mp4 that comes out of it — measured after the fact, so the
 *  sides it reports are the file's and not the arithmetic of the scale. */
private suspend fun exported(context: Context, uri: Uri, probe: Probe): Prepared? {
    val out = File.createTempFile("clip", ".mp4", context.cacheDir)
    return try {
        if (!export(context, uri, out, probe.seconds)) null
        else {
            withContext(Dispatchers.IO) {
                val sides = measured { setDataSource(out.absolutePath) }?.let(::sides) ?: return@withContext null
                Prepared(MP4, out.readBytes(), sides.first, sides.second)
            }
        }
    } finally {
        out.delete()
    }
}

// ─────────────────────────── the export, and the reading around it ───────────────────────────

/**
 * [uri] scaled and re-encoded into [out], and whether it got there.
 *
 * The Transformer belongs to the thread that built it and calls back on that thread's looper, so the
 * export is raised on the main thread whatever dispatcher the caller is on.
 */
@OptIn(UnstableApi::class)
private suspend fun export(context: Context, uri: Uri, out: File, seconds: Double): Boolean =
    withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { done ->
            val transformer = Transformer.Builder(context)
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(
                            VideoEncoderSettings.Builder().setBitrate(bitrateFor(CLIP_MAX_BYTES, seconds)).build()
                        )
                        .build(),
                )
                // Radiance decodes the frames as stored and never reads a rotation tag, so a phone's
                // portrait clip has to come out with its pixels turned rather than flagged.
                .setPortraitEncodingEnabled(true)
                .addListener(
                    object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) {
                            if (done.isActive) done.resume(true)
                        }

                        override fun onError(
                            composition: Composition,
                            result: ExportResult,
                            exportException: ExportException,
                        ) {
                            if (done.isActive) done.resume(false)
                        }
                    },
                )
                .build()
            done.invokeOnCancellation { transformer.cancel() }
            transformer.start(
                EditedMediaItem.Builder(MediaItem.fromUri(uri))
                    .setFrameRate(CREATE_MAX_FPS)
                    .setEffects(
                        Effects(
                            /* audioProcessors= */ emptyList(),
                            /* videoEffects= */ listOf(
                                LanczosResample.scaleToFit(CREATE_MAX_SIDE, CREATE_MAX_SIDE),
                            ),
                        ),
                    )
                    .build(),
                out.absolutePath,
            )
        }
    }

private fun head(context: Context, uri: Uri): ByteArray =
    runCatching { context.contentResolver.openInputStream(uri)?.use { it.readNBytes(Magic) } }.getOrNull()
        ?: ByteArray(0)

/** The first video track's frame rate, or 0 when the file declares none. */
private fun rate(context: Context, uri: Uri): Int = runCatching {
    context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(fd.fileDescriptor)
            val video = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            video?.let { extractor.getTrackFormat(it).getInteger(MediaFormat.KEY_FRAME_RATE, 0) } ?: 0
        } finally {
            extractor.release()
        }
    } ?: 0
}.getOrNull() ?: 0

private fun size(context: Context, uri: Uri): Long =
    runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }
        .getOrNull()?.takeIf { it > 0 } ?: 0L

private fun read(context: Context, uri: Uri): ByteArray? =
    runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()

private const val Magic = 12

/** What an export writes: an mp4 either way, whatever container went in. */
private const val MP4 = "video/mp4"

private const val BITRATE_MAX = 800_000
private const val BITRATE_FLOOR = 200_000

/** The share of the cap the video track is given. The soundtrack's encoder has no dial of its own,
 *  so the rest is left to it and the container. */
private const val VIDEO_SHARE = 0.75
