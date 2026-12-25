package top.pietrasik.portcullis.feature.servitor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.util.zip.Inflater

/** What one [RfbSession.feed] produced for the viewer to act on. */
internal sealed interface RfbEvent {
    /** The handshake finished and the first update was asked for. */
    data object Connected : RfbEvent

    /** A FramebufferUpdate landed; the pixels moved. */
    data class Updated(val width: Int, val height: Int) : RfbEvent

    /** `DesktopSize` changed the framebuffer; the pixels were reset. */
    data class Resized(val width: Int, val height: Int) : RfbEvent

    /** `ServerCutText`: the server's clipboard. */
    data class CutText(val text: String) : RfbEvent

    /** The peer broke the protocol; the socket is dead and the viewer decides what follows. */
    data class Failed(val reason: String) : RfbEvent
}

/** Outgoing bytes to write to the socket, and events for the viewer, from one feed. */
internal data class RfbStep(val outgoing: List<ByteArray>, val events: List<RfbEvent>)

/**
 * One RFB 003.008 session over an opaque byte stream: the handshake, then Tight, ZRLE, Zlib,
 * Hextile, CopyRect and Raw rectangles decoded into [pixels]. Bytes may arrive split anywhere;
 * a message that is not whole yet waits, and the next update is requested as soon as one starts.
 */
internal class RfbSession {

    var width: Int = 0
        private set

    var height: Int = 0
        private set

    /** ARGB pixels, row-major, [width] by [height]. */
    var pixels: IntArray = IntArray(0)
        private set

    val connected: Boolean get() = state == State.Running && !dead

    private var state = State.Version

    private var dead = false

    private var buffer = ByteArray(0)

    private var pos = 0

    /** End of the valid bytes in [buffer]. */
    private var end = 0

    // Persistent zlib streams: Tight keeps one per stream id, ZRLE and Zlib one each.
    // They only advance on complete chunks, so a split feed never corrupts them.
    private val tightInflaters = Array(4) { Inflater() }
    private val zrleInflater = Inflater()
    private val zlibInflater = Inflater()

    // Mid-update resume state: a split feed restarts at the current rect, not the message.
    private var inUpdate = false
    private var updateRectsLeft = 0
    private var updateHadRects = false
    private var updateResized = false

    /** Resets the session; the version is answered on the first feed. */
    fun start() {
        state = State.Version
        dead = false
        width = 0
        height = 0
        pixels = IntArray(0)
        buffer = ByteArray(0)
        pos = 0
        end = 0
        inUpdate = false
        updateRectsLeft = 0
        updateHadRects = false
        updateResized = false
        tightInflaters.forEach(Inflater::reset)
        zrleInflater.reset()
        zlibInflater.reset()
    }

    fun feed(data: ByteArray): RfbStep {
        if (dead) return RfbStep(emptyList(), emptyList())
        appendData(data)
        val outgoing = mutableListOf<ByteArray>()
        val events = mutableListOf<RfbEvent>()
        while (!dead && pos < end) {
            val outgoingSize = outgoing.size
            val eventsSize = events.size
            try {
                parseUnit(outgoing, events)
            } catch (_: NeedMore) {
                // Not whole yet: the callee put the bytes back; wait for the rest.
                // Nothing is truncated: completed rects and the pipelined request stand.
                break
            } catch (fatal: Fatal) {
                while (outgoing.size > outgoingSize) outgoing.removeAt(outgoing.lastIndex)
                while (events.size > eventsSize) events.removeAt(events.lastIndex)
                events += RfbEvent.Failed(fatal.reason)
                break
            }
        }
        if (pos > 0) {
            System.arraycopy(buffer, pos, buffer, 0, end - pos)
            end -= pos
            pos = 0
        }
        return RfbStep(outgoing, events)
    }

    /** Runs [block], rewinding pos and state if it needs bytes that have not arrived. */
    private fun <T> atomic(block: () -> T): T {
        val savedPos = pos
        val savedState = state
        try {
            return block()
        } catch (more: NeedMore) {
            pos = savedPos
            state = savedState
            throw more
        }
    }

    private fun appendData(data: ByteArray) {
        if (data.isEmpty()) return
        if (pos > 0) {
            System.arraycopy(buffer, pos, buffer, 0, end - pos)
            end -= pos
            pos = 0
        }
        if (end + data.size > buffer.size) {
            buffer = buffer.copyOf(maxOf(buffer.size * 2, end + data.size))
        }
        data.copyInto(buffer, end)
        end += data.size
    }

    private fun parseUnit(outgoing: MutableList<ByteArray>, events: MutableList<RfbEvent>) {
        if (state == State.Running) {
            parseServerMessage(outgoing, events)
            return
        }
        // Handshake units are all-or-nothing: a split feed replays the whole unit.
        atomic {
            when (state) {
                State.Version -> {
                    val version = take(12).decodeToString()
                    if (version != "RFB 003.008\n") {
                        fail("unsupported RFB version: $version", events)
                        return@atomic
                    }
                    outgoing += VersionBytes
                    state = State.SecurityTypes
                }
                State.SecurityTypes -> {
                    val count = u8()
                    if (count == 0) {
                        val length = u32Length(events, "security types") ?: return@atomic
                        fail("no security types: ${take(length).decodeToString()}", events)
                        return@atomic
                    }
                    val types = take(count)
                    if (1.toByte() !in types) {
                        fail("no None security type", events)
                        return@atomic
                    }
                    outgoing += byteArrayOf(1)
                    state = State.SecurityResult
                }
                State.SecurityResult -> {
                    val result = u32()
                    if (result == 0L) {
                        outgoing += byteArrayOf(1) // ClientInit, shared.
                        state = State.ServerInit
                    } else {
                        val length = u32Length(events, "security result") ?: return@atomic
                        fail("security result $result: ${take(length).decodeToString()}", events)
                    }
                }
                State.Running -> Unit // Handled above.
                State.ServerInit -> {
                    val w = u16()
                    val h = u16()
                    take(16) // The server's pixel format; the client's follows.
                    val nameLength = u32Length(events, "desktop name") ?: return@atomic
                    take(nameLength)
                    if (w <= 0 || h <= 0 || w.toLong() * h > Int.MAX_VALUE) {
                        fail("bad framebuffer size ${w}x$h", events)
                        return@atomic
                    }
                    width = w
                    height = h
                    pixels = IntArray(w * h)
                    outgoing += setPixelFormatMessage()
                    outgoing += setEncodingsMessage()
                    outgoing += framebufferRequest(false, 0, 0, w, h)
                    state = State.Running
                    events += RfbEvent.Connected
                }
            }
        }
    }

    private fun parseServerMessage(outgoing: MutableList<ByteArray>, events: MutableList<RfbEvent>) {
        if (inUpdate) {
            continueUpdate(outgoing, events)
            return
        }
        val msgStart = pos
        try {
            when (val type = u8()) {
                0 -> {
                    u8() // Padding.
                    val count = u16()
                    inUpdate = true
                    updateRectsLeft = count
                    updateHadRects = count > 0
                    updateResized = false
                    // Ask for the next update now, while this one is still decoding: the
                    // server captures the next damage in parallel instead of waiting.
                    outgoing += framebufferRequest(true, 0, 0, width, height)
                    continueUpdate(outgoing, events)
                }
                1 -> { // SetColourMapEntries: true-colour never sends one; skip it in step.
                    u8() // Padding.
                    u16() // First colour.
                    take(u16() * 6)
                }
                2 -> Unit // Bell.
                3 -> {
                    take(3) // Padding.
                    val length = u32Length(events, "ServerCutText") ?: return
                    events += RfbEvent.CutText(take(length).decodeToString())
                }
                else -> fail("unexpected server message $type", events)
            }
        } catch (more: NeedMore) {
            // A split header replays the message; a split rect resumes inside it.
            if (!inUpdate) pos = msgStart
            throw more
        }
    }

    private fun continueUpdate(outgoing: MutableList<ByteArray>, events: MutableList<RfbEvent>) {
        while (updateRectsLeft > 0 && !dead) {
            val rectStart = pos
            try {
                if (parseRect(events)) updateResized = true
                updateRectsLeft--
            } catch (more: NeedMore) {
                pos = rectStart
                throw more
            }
        }
        if (dead) return
        inUpdate = false
        if (updateHadRects) events += RfbEvent.Updated(width, height)
        if (updateResized) outgoing += framebufferRequest(false, 0, 0, width, height)
    }

    /** One rectangle. Returns true when it was a DesktopSize. */
    private fun parseRect(events: MutableList<RfbEvent>): Boolean {
        val x = u16()
        val y = u16()
        val w = u16()
        val h = u16()
        if (w.toLong() * h > Int.MAX_VALUE / 4) {
            fail("rectangle ${w}x$h too large", events)
            return false
        }
        return when (val encoding = u32().toInt()) {
            0 -> { decodeRaw(x, y, w, h); false }
            1 -> { copyRect(x, y, w, h, u16(), u16()); false }
            5 -> { decodeHextile(x, y, w, h); false }
            6 -> { decodeZlib(x, y, w, h); false }
            7 -> { decodeTight(x, y, w, h); false }
            16 -> { decodeZrle(x, y, w, h); false }
            -223 -> if (w != width || h != height) { // DesktopSize.
                if (w <= 0 || h <= 0) {
                    fail("bad DesktopSize ${w}x$h", events)
                    return false
                }
                width = w
                height = h
                pixels = IntArray(w * h)
                events += RfbEvent.Resized(w, h)
                true
            } else false
            else -> { fail("unsupported encoding $encoding", events); false }
        }
    }

    private fun decodeRaw(x: Int, y: Int, w: Int, h: Int) {
        need(w * h * 4)
        for (row in 0 until h) {
            for (col in 0 until w) {
                val pixel = readPixel()
                val px = x + col
                val py = y + row
                if (px in 0 until width && py in 0 until height) pixels[py * width + px] = pixel
            }
        }
    }

    private fun decodeHextile(x: Int, y: Int, w: Int, h: Int) {
        var background = 0
        var foreground = 0
        var tileY = 0
        while (tileY < h) {
            val tileHeight = minOf(16, h - tileY)
            var tileX = 0
            while (tileX < w) {
                val tileWidth = minOf(16, w - tileX)
                val header = u8()
                if (header and 1 != 0) { // Raw: the other bits are irrelevant.
                    need(tileWidth * tileHeight * 4)
                    for (row in 0 until tileHeight) {
                        for (col in 0 until tileWidth) {
                            val pixel = readPixel()
                            val px = x + tileX + col
                            val py = y + tileY + row
                            if (px in 0 until width && py in 0 until height) pixels[py * width + px] = pixel
                        }
                    }
                    // Neither colour may be carried over a raw tile.
                    background = 0
                    foreground = 0
                } else {
                    if (header and 2 != 0) background = readPixel()
                    if (header and 4 != 0) foreground = readPixel()
                    fill(x + tileX, y + tileY, tileWidth, tileHeight, background, x + tileX, y + tileY, tileWidth, tileHeight)
                    if (header and 8 != 0) { // AnySubrects: a count byte follows.
                        val coloured = header and 16 != 0
                        repeat(u8()) {
                            val colour = if (coloured) readPixel() else foreground
                            val xy = u8()
                            val wh = u8()
                            fill(
                                x + tileX + (xy shr 4), y + tileY + (xy and 0xF),
                                (wh shr 4) + 1, (wh and 0xF) + 1, colour,
                                x + tileX, y + tileY, tileWidth, tileHeight,
                            )
                        }
                        // The foreground may not be carried over a coloured tile.
                        if (coloured) foreground = 0
                    }
                }
                tileX += tileWidth
            }
            tileY += tileHeight
        }
    }

    // --- Zlib (6): a length-prefixed zlib stream of 4-byte pixels in client format. ---
    private fun decodeZlib(x: Int, y: Int, w: Int, h: Int) {
        if (w == 0 || h == 0) return
        val data = take(zlibLength())
        val raw = inflate(zlibInflater, data, w * h * 4)
        var at = 0
        for (row in 0 until h) {
            for (col in 0 until w) {
                val px = x + col
                val py = y + row
                if (px in 0 until width && py in 0 until height) {
                    pixels[py * width + px] = 0xFF000000.toInt() or (raw[at].toInt() and 0xFF shl 16) or
                        (raw[at + 1].toInt() and 0xFF shl 8) or (raw[at + 2].toInt() and 0xFF)
                }
                at += 4
            }
        }
    }

    private fun zlibLength(): Int {
        val length = u32()
        if (length > Int.MAX_VALUE) fatal("zlib length $length too large")
        return length.toInt()
    }

    // --- Tight (7): fill, JPEG, or a basic rect under a filter. ---
    private fun decodeTight(x: Int, y: Int, w: Int, h: Int) {
        val ctlByte = u8()
        for (i in 0..3) if ((ctlByte shr i) and 1 == 1) tightInflaters[i].reset()
        when (val ctl = ctlByte shr 4) {
            8 -> { // Fill: one 3-byte pixel.
                val pixel = take(3)
                fillRect(x, y, w, h, argb(pixel[0], pixel[1], pixel[2]))
            }
            9 -> decodeTightJpeg(x, y, w, h)
            // 10 and 14 are basic without zlib: 14 adds a filter-id byte. Neither is PNG,
            // which is a subencoding of the separate TightPng encoding, never of Tight.
            10, 14 -> decodeTightBasic(ctl, x, y, w, h, compressed = false)
            else -> if ((ctl and 8) == 0) decodeTightBasic(ctl, x, y, w, h, compressed = true) else fatal("bad Tight ctl $ctl")
        }
    }

    private fun decodeTightBasic(ctl: Int, x: Int, y: Int, w: Int, h: Int, compressed: Boolean) {
        // In the uncompressed forms the stream-id bits are absent; bit 2 alone says whether
        // a filter-id byte follows, in both forms.
        val streamId = ctl and 3
        val filter = if ((ctl and 4) != 0) {
            when (val f = u8()) {
                0, 1, 2 -> f
                else -> fatal("bad Tight filter $f")
            }
        } else 0
        when (filter) {
            0 -> tightCopy(streamId, x, y, w, h, compressed)
            1 -> tightPalette(streamId, x, y, w, h, compressed)
            2 -> tightGradient(streamId, x, y, w, h, compressed)
        }
    }

    private fun tightData(streamId: Int, uncompressed: Int, compressed: Boolean): ByteArray {
        if (uncompressed == 0) return ByteArray(0)
        // Uncompressed forms send the data raw at any size; compressed forms do too below 12 bytes.
        if (!compressed || uncompressed < 12) return take(uncompressed)
        return inflate(tightInflaters[streamId], tightReadData(), uncompressed)
    }

    private fun tightCopy(streamId: Int, x: Int, y: Int, w: Int, h: Int, compressed: Boolean) {
        val data = tightData(streamId, w * h * 3, compressed)
        blitRgb(x, y, w, h, data)
    }

    private fun tightPalette(streamId: Int, x: Int, y: Int, w: Int, h: Int, compressed: Boolean) {
        val numColors = u8() + 1
        val palette = IntArray(numColors) {
            val p = take(3)
            argb(p[0], p[1], p[2])
        }
        val packed = numColors <= 2
        val rowBytes = if (packed) (w + 7) / 8 else w
        val data = tightData(streamId, rowBytes * h, compressed)
        var at = 0
        for (row in 0 until h) {
            for (col in 0 until w) {
                val index = if (packed) (data[at shr 3].toInt() ushr (7 - (at and 7)) and 1) else data[at].toInt() and 0xFF
                if (index >= numColors) fatal("bad Tight palette index $index")
                val px = x + col
                val py = y + row
                if (px in 0 until width && py in 0 until height) pixels[py * width + px] = palette[index]
                at++
            }
            if (!packed) at = (row + 1) * rowBytes else at = (row + 1) * rowBytes * 8
        }
    }

    private fun tightGradient(streamId: Int, x: Int, y: Int, w: Int, h: Int, compressed: Boolean) {
        val data = tightData(streamId, w * h * 3, compressed)
        val out = IntArray(w * h)
        var at = 0
        val left = IntArray(3)
        val upper = IntArray(3)
        val upperLeft = IntArray(3)
        for (row in 0 until h) {
            left.fill(0)
            upperLeft.fill(0)
            for (col in 0 until w) {
                if (row > 0) {
                    val above = out[(row - 1) * w + col]
                    upper[0] = above shr 16 and 0xFF
                    upper[1] = above shr 8 and 0xFF
                    upper[2] = above and 0xFF
                }
                val px = IntArray(3) { c ->
                    val prediction = if (row == 0) left[c]
                    else (left[c] + upper[c] - upperLeft[c]).coerceIn(0, 255)
                    ((data[at++].toInt() and 0xFF) + prediction) and 0xFF
                }
                out[row * w + col] = 0xFF000000.toInt() or (px[0] shl 16) or (px[1] shl 8) or px[2]
                upperLeft[0] = upper[0]; upperLeft[1] = upper[1]; upperLeft[2] = upper[2]
                left[0] = px[0]; left[1] = px[1]; left[2] = px[2]
            }
        }
        for (row in 0 until h) for (col in 0 until w) {
            val px = x + col
            val py = y + row
            if (px in 0 until width && py in 0 until height) pixels[py * width + px] = out[row * w + col]
        }
    }

    private fun decodeTightJpeg(x: Int, y: Int, w: Int, h: Int) {
        val data = tightReadData()
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size) ?: fatal("bad Tight JPEG")
        try {
            val src = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(src, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            for (row in 0 until minOf(h, bitmap.height)) {
                for (col in 0 until minOf(w, bitmap.width)) {
                    val px = x + col
                    val py = y + row
                    if (px in 0 until width && py in 0 until height) pixels[py * width + px] = src[row * bitmap.width + col]
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** Tight's variable length: 7-bit groups, the third byte full. */
    private fun tightReadData(): ByteArray {
        var byte = u8()
        var length = byte and 0x7F
        if (byte and 0x80 != 0) {
            byte = u8()
            length = length or ((byte and 0x7F) shl 7)
            if (byte and 0x80 != 0) length = length or (u8() shl 14)
        }
        return take(length)
    }

    // --- ZRLE (16): one zlib stream of 64x64 tiles. ---
    private fun decodeZrle(x: Int, y: Int, w: Int, h: Int) {
        val data = take(zlibLength())
        val reader = InflateReader(zrleInflater, data)
        var ty = 0
        while (ty < h) {
            val th = minOf(64, h - ty)
            var tx = 0
            while (tx < w) {
                val tw = minOf(64, w - tx)
                decodeZrleTile(reader, x + tx, y + ty, tw, th)
                tx += 64
            }
            ty += 64
        }
    }

    private fun decodeZrleTile(reader: InflateReader, x: Int, y: Int, w: Int, h: Int) {
        when (val sub = reader.readByte()) {
            0 -> { // Raw: 3-byte pixels.
                val data = reader.readBytes(w * h * 3)
                blitRgb(x, y, w, h, data)
            }
            1 -> { // Solid.
                val pixel = reader.readBytes(3)
                fillRect(x, y, w, h, argb(pixel[0], pixel[1], pixel[2]))
            }
            in 2..16 -> zrlePaletteTile(reader, x, y, w, h, sub)
            128 -> zrleRleTile(reader, x, y, w, h, null)
            in 130..255 -> zrleRleTile(reader, x, y, w, h, sub - 128)
            else -> fatal("bad ZRLE subencoding $sub")
        }
    }

    private fun zrlePaletteTile(reader: InflateReader, x: Int, y: Int, w: Int, h: Int, paletteSize: Int) {
        val palette = IntArray(paletteSize) {
            val p = reader.readBytes(3)
            argb(p[0], p[1], p[2])
        }
        val bitsPerPixel = when {
            paletteSize <= 2 -> 1
            paletteSize <= 4 -> 2
            else -> 4
        }
        val mask = (1 shl bitsPerPixel) - 1
        // Each row is byte-aligned: the leftover bits of a row's last byte are padding,
        // so a row starts on a fresh byte rather than carrying its shift over.
        for (row in 0 until h) {
            var encoded = reader.readByte()
            var shift = 8 - bitsPerPixel
            for (col in 0 until w) {
                if (shift < 0) {
                    shift = 8 - bitsPerPixel
                    encoded = reader.readByte()
                }
                val index = encoded ushr shift and mask
                if (index >= paletteSize) fatal("bad ZRLE palette index $index")
                val px = x + col
                val py = y + row
                if (px in 0 until width && py in 0 until height) {
                    pixels[py * width + px] = palette[index]
                }
                shift -= bitsPerPixel
            }
        }
    }

    private fun zrleRleTile(reader: InflateReader, x: Int, y: Int, w: Int, h: Int, paletteSize: Int?) {
        val palette = paletteSize?.let {
            IntArray(it) {
                val p = reader.readBytes(3)
                argb(p[0], p[1], p[2])
            }
        }
        var filled = 0
        while (filled < w * h) {
            val colour: Int
            val length: Int
            if (palette == null) {
                val p = reader.readBytes(3)
                colour = argb(p[0], p[1], p[2])
                length = reader.readRleLength()
                if (filled + length > w * h) fatal("bad ZRLE RLE run")
            } else {
                var index = reader.readByte()
                if (index >= 128) {
                    index -= 128
                    length = reader.readRleLength()
                } else length = 1
                if (index >= palette.size || filled + length > w * h) fatal("bad ZRLE RLE-palette run")
                colour = palette[index]
            }
            repeat(length) {
                val at = filled++
                val px = x + at % w
                val py = y + at / w
                if (px in 0 until width && py in 0 until height) pixels[py * width + px] = colour
            }
        }
    }

    /** Fills a rectangle with one colour, clipped to the framebuffer. */
    private fun fillRect(x: Int, y: Int, w: Int, h: Int, colour: Int) {
        for (row in 0 until h) {
            val py = y + row
            if (py !in 0 until height) continue
            for (col in 0 until w) {
                val px = x + col
                if (px in 0 until width) pixels[py * width + px] = colour
            }
        }
    }

    private fun argb(r: Byte, g: Byte, b: Byte): Int =
        0xFF000000.toInt() or (r.toInt() and 0xFF shl 16) or (g.toInt() and 0xFF shl 8) or (b.toInt() and 0xFF)

    /** Writes [data] as row-major 3-byte RGB pixels into the framebuffer, clipped. */
    private fun blitRgb(x: Int, y: Int, w: Int, h: Int, data: ByteArray) {
        var at = 0
        for (row in 0 until h) {
            for (col in 0 until w) {
                val px = x + col
                val py = y + row
                if (px in 0 until width && py in 0 until height) {
                    pixels[py * width + px] = argb(data[at], data[at + 1], data[at + 2])
                }
                at += 3
            }
        }
    }

    /** Inflates exactly [expected] bytes from a complete chunk on a persistent stream. */
    private fun inflate(inflater: Inflater, data: ByteArray, expected: Int): ByteArray {
        val out = ByteArray(expected)
        inflater.setInput(data)
        var produced = 0
        while (produced < expected) {
            val n = inflater.inflate(out, produced, expected - produced)
            if (n <= 0) fatal("zlib stream ended at $produced of $expected")
            produced += n
        }
        return out
    }

    /** Byte-at-a-time access to one complete zlib chunk on a persistent stream. */
    private inner class InflateReader(private val inflater: Inflater, private val data: ByteArray) {
        private var buf = ByteArray(0)
        private var at = 0
        private var inputSet = false

        fun readByte(): Int {
            if (at >= buf.size) refill()
            return buf[at++].toInt() and 0xFF
        }

        fun readBytes(count: Int): ByteArray {
            val out = ByteArray(count)
            for (i in 0 until count) out[i] = readByte().toByte()
            return out
        }

        fun readRleLength(): Int {
            var length = 0
            var current: Int
            do {
                current = readByte()
                length += current
            } while (current == 255)
            return length + 1
        }

        private fun refill() {
            if (!inputSet) {
                inflater.setInput(data)
                inputSet = true
            }
            buf = ByteArray(8192)
            at = 0
            if (inflater.inflate(buf) <= 0) fatal("zlib stream ended early")
        }
    }

    private fun copyRect(x: Int, y: Int, w: Int, h: Int, srcX: Int, srcY: Int) {
        val source = IntArray(w * h)
        for (row in 0 until h) {
            for (col in 0 until w) {
                val sx = srcX + col
                val sy = srcY + row
                source[row * w + col] = if (sx in 0 until width && sy in 0 until height) pixels[sy * width + sx] else 0
            }
        }
        for (row in 0 until h) {
            for (col in 0 until w) {
                val px = x + col
                val py = y + row
                if (px in 0 until width && py in 0 until height) pixels[py * width + px] = source[row * w + col]
            }
        }
    }

    /** Fills a rectangle, clipped to the clip rectangle and the framebuffer. */
    private fun fill(x: Int, y: Int, w: Int, h: Int, argb: Int, clipX: Int, clipY: Int, clipW: Int, clipH: Int) {
        for (py in y until y + h) {
            if (py !in clipY until clipY + clipH || py !in 0 until height) continue
            for (px in x until x + w) {
                if (px in clipX until clipX + clipW && px in 0 until width) pixels[py * width + px] = argb
            }
        }
    }

    /** One pixel in the format requested: little-endian, red at shift 0, green 8, blue 16. */
    private fun readPixel(): Int {
        need(4)
        val red = u8()
        val green = u8()
        val blue = u8()
        u8() // Padding.
        return 0xFF000000.toInt() or (red shl 16) or (green shl 8) or blue
    }

    private fun fail(reason: String, events: MutableList<RfbEvent>) {
        dead = true
        events += RfbEvent.Failed(reason)
    }

    /** A decoder-level protocol break: ends the session, reported by [feed]. */
    private fun fatal(reason: String): Nothing {
        dead = true
        throw Fatal(reason)
    }

    private class Fatal(val reason: String) : Exception()

    /** A `u32` length that fits an `Int`, or a failure when it does not. */
    private fun u32Length(events: MutableList<RfbEvent>, what: String): Int? {
        val length = u32()
        if (length > Int.MAX_VALUE) {
            fail("$what length $length too large", events)
            return null
        }
        return length.toInt()
    }

    /** Against what is left, not [pos] plus [count]: a length near `Int.MAX_VALUE` would wrap the sum. */
    private fun need(count: Int) {
        if (count < 0 || count > end - pos) throw NeedMore()
    }

    private fun u8(): Int {
        need(1)
        return buffer[pos++].toInt() and 0xFF
    }

    private fun u16(): Int {
        need(2)
        val value = ((buffer[pos].toInt() and 0xFF) shl 8) or (buffer[pos + 1].toInt() and 0xFF)
        pos += 2
        return value
    }

    private fun u32(): Long {
        need(4)
        var value = 0L
        repeat(4) { value = (value shl 8) or (buffer[pos++].toLong() and 0xFF) }
        return value
    }

    private fun take(count: Int): ByteArray {
        need(count)
        val bytes = buffer.copyOfRange(pos, pos + count)
        pos += count
        return bytes
    }

    private enum class State { Version, SecurityTypes, SecurityResult, ServerInit, Running }

    private class NeedMore() : Exception()
}

private val VersionBytes = "RFB 003.008\n".encodeToByteArray()

private fun pixelFormatBytes(): ByteArray = intArrayOf(
    32, 24, 0, 1,
    0, 255, 0, 255, 0, 255,
    0, 8, 16,
    0, 0, 0,
).map(Int::toByte).toByteArray()

private fun setPixelFormatMessage(): ByteArray = byteArrayOf(0, 0, 0, 0) + pixelFormatBytes()

private fun setEncodingsMessage(): ByteArray =
    byteArrayOf(2, 0) + u16Bytes(7) + u32Bytes(7) + u32Bytes(16) + u32Bytes(6) +
        u32Bytes(5) + u32Bytes(1) + u32Bytes(0) + u32Bytes(-223)

private fun framebufferRequest(incremental: Boolean, x: Int, y: Int, w: Int, h: Int): ByteArray =
    byteArrayOf(3, if (incremental) 1 else 0) + u16Bytes(x) + u16Bytes(y) + u16Bytes(w) + u16Bytes(h)

internal fun rfbPointer(mask: Int, x: Int, y: Int): ByteArray =
    byteArrayOf(5, mask.toByte()) + u16Bytes(x) + u16Bytes(y)

internal fun rfbKey(down: Boolean, keysym: Int): ByteArray =
    byteArrayOf(4, if (down) 1 else 0, 0, 0) + u32Bytes(keysym)

private fun u16Bytes(value: Int): ByteArray =
    byteArrayOf((value shr 8).toByte(), value.toByte())

private fun u32Bytes(value: Int): ByteArray =
    byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte())

/** Scales a touch offset in view pixels to framebuffer coordinates, clamped inside. */
internal fun scaleToFramebuffer(
    offsetX: Float,
    offsetY: Float,
    viewWidth: Float,
    viewHeight: Float,
    framebufferWidth: Int,
    framebufferHeight: Int,
): Pair<Int, Int> {
    if (viewWidth <= 0f || viewHeight <= 0f || framebufferWidth <= 0 || framebufferHeight <= 0) return 0 to 0
    val x = (offsetX / viewWidth * framebufferWidth).toInt().coerceIn(0, framebufferWidth - 1)
    val y = (offsetY / viewHeight * framebufferHeight).toInt().coerceIn(0, framebufferHeight - 1)
    return x to y
}

internal fun keysymForCodePoint(code: Int): Int = when (code) {
    10, 13 -> 0xff0d
    8 -> 0xff08
    9 -> 0xff09
    in 0..0xFF -> code
    else -> 0x01000000 + code
}

/**
 * The keysyms that turn [previous] — already on the remote, with the cursor at its end — into
 * [current]: backspaces for everything past the common prefix, then the rest of [current].
 */
internal fun keysymsForEdit(previous: String, current: String): List<Int> {
    var prefix = 0
    while (prefix < previous.length && prefix < current.length) {
        val code = previous.codePointAt(prefix)
        if (code != current.codePointAt(prefix)) break
        prefix += Character.charCount(code)
    }
    val keysyms = ArrayList<Int>()
    var deletions = 0
    var deletedAt = prefix
    while (deletedAt < previous.length) {
        deletedAt += Character.charCount(previous.codePointAt(deletedAt))
        deletions++
    }
    repeat(deletions) { keysyms += 0xff08 }
    var at = prefix
    while (at < current.length) {
        val code = current.codePointAt(at)
        keysyms += keysymForCodePoint(code)
        at += Character.charCount(code)
    }
    return keysyms
}

/**
 * [text] after applying the first [count] keysyms of an edit diff: backspaces drop a code
 * point from the end, other keysyms append theirs. Applying every keysym of
 * [keysymsForEdit] to [previous] gives [current].
 */
internal fun applyKeysymPrefix(text: String, keysyms: List<Int>, count: Int): String {
    val builder = StringBuilder(text)
    for (keysym in keysyms.take(count)) {
        when {
            keysym == 0xff08 -> if (builder.isNotEmpty()) {
                builder.delete(builder.length - Character.charCount(builder.codePointBefore(builder.length)), builder.length)
            }
            keysym == 0xff0d -> builder.append('\n')
            keysym == 0xff09 -> builder.append('\t')
            keysym in 0..0xFF -> builder.append(keysym.toChar())
            keysym >= 0x01000000 -> builder.append(Character.toChars(keysym - 0x01000000))
            else -> Unit // No keysym an edit diff produces falls here.
        }
    }
    return builder.toString()
}
