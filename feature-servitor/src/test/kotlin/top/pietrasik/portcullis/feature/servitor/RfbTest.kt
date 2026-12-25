package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.ByteArrayOutputStream
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RfbTest {

    private fun u16(value: Int): ByteArray = byteArrayOf((value shr 8).toByte(), value.toByte())

    private fun u32(value: Int): ByteArray =
        byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte())

    /** One wire pixel in the client's format: red, green, blue, padding. */
    private fun wirePixel(argb: Int): ByteArray = byteArrayOf(
        ((argb shr 16) and 0xFF).toByte(),
        ((argb shr 8) and 0xFF).toByte(),
        (argb and 0xFF).toByte(),
        0,
    )

    private fun serverInit(w: Int, h: Int): ByteArray =
        u16(w) + u16(h) + ByteArray(16) + u32(4) + "test".encodeToByteArray()

    private fun rectHeader(x: Int, y: Int, w: Int, h: Int, encoding: Int): ByteArray =
        u16(x) + u16(y) + u16(w) + u16(h) + u32(encoding)

    private fun fbu(vararg rects: ByteArray): ByteArray =
        byteArrayOf(0, 0) + u16(rects.size) + rects.fold(ByteArray(0)) { acc, rect -> acc + rect }

    private fun rawRect(x: Int, y: Int, w: Int, h: Int, pixels: List<Int>): ByteArray =
        rectHeader(x, y, w, h, 0) + pixels.flatMap { wirePixel(it).toList() }.toByteArray()

    /** Drives a session through the handshake to a [w] by [h] framebuffer. */
    private fun handshake(w: Int = 4, h: Int = 2): Pair<RfbSession, RfbStep> {
        val session = RfbSession()
        session.start()
        val reply = session.feed("RFB 003.008\n".encodeToByteArray())
        assertArrayEquals("RFB 003.008\n".encodeToByteArray(), reply.outgoing.single())
        session.feed(byteArrayOf(2, 1, 2)) // Security types: None, VNC.
        session.feed(u32(0)) // Security result: OK.
        val step = session.feed(serverInit(w, h))
        assertTrue(step.events.any { it is RfbEvent.Connected })
        return session to step
    }

    @Test
    fun `handshake picks None and asks for a full update in the client format`() {
        val (_, step) = handshake(4, 2)
        assertEquals(3, step.outgoing.size)
        assertArrayEquals(
            intArrayOf(0, 0, 0, 0, 32, 24, 0, 1, 0, 255, 0, 255, 0, 255, 0, 8, 16, 0, 0, 0).map(Int::toByte).toByteArray(),
            step.outgoing[0],
        )
        assertArrayEquals(
            byteArrayOf(
                2, 0, 0, 7, // Tight, ZRLE, Zlib, Hextile, CopyRect, Raw, DesktopSize.
                0, 0, 0, 7, 0, 0, 0, 16,
                0, 0, 0, 6, 0, 0, 0, 5, 0, 0, 0, 1, 0, 0, 0, 0,
                0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x21,
            ),
            step.outgoing[1],
        )
        assertArrayEquals(byteArrayOf(3, 0, 0, 0, 0, 0, 0, 4, 0, 2), step.outgoing[2])
    }

    @Test
    fun `a different protocol version is refused`() {
        val session = RfbSession()
        session.start()
        val step = session.feed("RFB 003.007\n".encodeToByteArray())
        assertTrue(step.events.any { it is RfbEvent.Failed })
        assertTrue(step.outgoing.isEmpty())
    }

    @Test
    fun `security types without None are refused`() {
        val session = RfbSession()
        session.start()
        session.feed("RFB 003.008\n".encodeToByteArray())
        val step = session.feed(byteArrayOf(1, 2))
        assertTrue(step.events.any { it is RfbEvent.Failed })
    }

    @Test
    fun `a failed security result carries the reason`() {
        val session = RfbSession()
        session.start()
        session.feed("RFB 003.008\n".encodeToByteArray())
        session.feed(byteArrayOf(1, 1))
        val step = session.feed(u32(1) + u32(3) + "bad".encodeToByteArray())
        assertTrue(step.events.any { it is RfbEvent.Failed && it.reason.contains("bad") })
    }

    @Test
    fun `Raw decodes into the framebuffer and asks incrementally`() {
        val (session, _) = handshake(2, 1)
        val step = session.feed(fbu(rawRect(0, 0, 2, 1, listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()))))
        assertArrayEquals(intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()), session.pixels)
        assertTrue(step.events.any { it is RfbEvent.Updated })
        assertArrayEquals(byteArrayOf(3, 1, 0, 0, 0, 0, 0, 2, 0, 1), step.outgoing.single())
    }

    @Test
    fun `CopyRect copies from the framebuffer`() {
        val (session, _) = handshake(2, 1)
        session.feed(fbu(rawRect(0, 0, 2, 1, listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()))))
        session.feed(fbu(rectHeader(0, 0, 1, 1, 1) + u16(1) + u16(0)))
        assertEquals(0xFF00FF00.toInt(), session.pixels[0])
    }

    @Test
    fun `Hextile decodes coloured subrects`() {
        val (session, _) = handshake(2, 2)
        // One tile: background specified (blue), one coloured subrect at (1, 1), 1x1, red.
        // Header: BackgroundSpecified | AnySubrects | SubrectsColored; then the count byte,
        // then the subrect's pixel, position and size.
        val tile = byteArrayOf(0x1A.toByte()) + wirePixel(0xFF0000FF.toInt()) +
            byteArrayOf(1) + wirePixel(0xFFFF0000.toInt()) + byteArrayOf(0x11, 0x00)
        session.feed(fbu(rectHeader(0, 0, 2, 2, 5) + tile))
        assertArrayEquals(
            intArrayOf(0xFF0000FF.toInt(), 0xFF0000FF.toInt(), 0xFF0000FF.toInt(), 0xFFFF0000.toInt()),
            session.pixels,
        )
    }

    @Test
    fun `Hextile uncoloured subrects take the foreground`() {
        val (session, _) = handshake(2, 1)
        // Background white, foreground black, one uncoloured subrect at (0, 0), 1x1.
        val tile = byteArrayOf(0x0E.toByte()) + wirePixel(0xFFFFFFFF.toInt()) + wirePixel(0xFF000000.toInt()) +
            byteArrayOf(1, 0x00, 0x00)
        session.feed(fbu(rectHeader(0, 0, 2, 1, 5) + tile))
        assertArrayEquals(intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), session.pixels)
    }

    @Test
    fun `Hextile solid tiles take the background and carry it to the next tile`() {
        val (session, _) = handshake(32, 1)
        // First tile specifies the background; the second carries it over with no flags.
        val tile = byteArrayOf(0x02) + wirePixel(0xFFFF0000.toInt()) + byteArrayOf(0)
        session.feed(fbu(rectHeader(0, 0, 32, 1, 5) + tile))
        assertArrayEquals(IntArray(32) { 0xFFFF0000.toInt() }, session.pixels)
    }

    @Test
    fun `Hextile raw tiles decode pixel by pixel`() {
        val (session, _) = handshake(2, 1)
        val tile = byteArrayOf(1) + wirePixel(0xFFFF0000.toInt()) + wirePixel(0xFF00FF00.toInt())
        session.feed(fbu(rectHeader(0, 0, 2, 1, 5) + tile))
        assertArrayEquals(intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()), session.pixels)
    }

    @Test
    fun `DesktopSize resizes and re-requests in full`() {
        val (session, _) = handshake(4, 2)
        val step = session.feed(fbu(rectHeader(0, 0, 8, 4, -223)))
        assertEquals(8, session.width)
        assertEquals(4, session.height)
        assertEquals(32, session.pixels.size)
        assertTrue(step.events.any { it is RfbEvent.Resized })
        // The pipelined incremental request goes out first (old size), then a full one.
        assertEquals(2, step.outgoing.size)
        assertArrayEquals(byteArrayOf(3, 1, 0, 0, 0, 0, 0, 4, 0, 2), step.outgoing[0])
        assertArrayEquals(byteArrayOf(3, 0, 0, 0, 0, 0, 0, 8, 0, 4), step.outgoing[1])
    }

    @Test
    fun `Bell is ignored and ServerCutText surfaces`() {
        val (session, _) = handshake()
        val step = session.feed(byteArrayOf(2) + byteArrayOf(3, 0, 0, 0) + u32(5) + "hello".encodeToByteArray())
        assertEquals(listOf(RfbEvent.CutText("hello")), step.events)
    }

    @Test
    fun `SetColourMapEntries is skipped in step`() {
        val (session, _) = handshake(1, 1)
        session.feed(byteArrayOf(1, 0) + u16(0) + u16(1) + ByteArray(6))
        val step = session.feed(fbu(rawRect(0, 0, 1, 1, listOf(0xFF112233.toInt()))))
        assertEquals(0xFF112233.toInt(), session.pixels[0])
        assertTrue(step.events.any { it is RfbEvent.Updated })
    }

    @Test
    fun `a message split across feeds still decodes`() {
        val (session, _) = handshake(2, 1)
        val message = fbu(rawRect(0, 0, 2, 1, listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt())))
        for (byte in message) session.feed(byteArrayOf(byte))
        assertArrayEquals(intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()), session.pixels)
    }

    @Test
    fun `a DesktopSize split across feeds reports once`() {
        val (session, _) = handshake(4, 2)
        val message = fbu(
            rectHeader(0, 0, 8, 4, -223),
            rawRect(0, 0, 1, 1, listOf(0xFFFF0000.toInt())),
        )
        val resized = mutableListOf<RfbEvent>()
        for (byte in message) resized += session.feed(byteArrayOf(byte)).events.filterIsInstance<RfbEvent.Resized>()
        assertEquals(1, resized.size)
        assertEquals(8, session.width)
        assertEquals(0xFFFF0000.toInt(), session.pixels[0])
    }

    @Test
    fun `a huge desktop name length fails instead of crashing`() {
        val session = RfbSession()
        session.start()
        session.feed("RFB 003.008\n".encodeToByteArray())
        session.feed(byteArrayOf(1, 1))
        session.feed(u32(0))
        val step = session.feed(u16(4) + u16(2) + ByteArray(16) + u32(-1))
        assertTrue(step.events.any { it is RfbEvent.Failed })
    }

    @Test
    fun `a desktop name length past the int ceiling waits for the bytes it can never have`() {
        val session = RfbSession()
        session.start()
        session.feed("RFB 003.008\n".encodeToByteArray())
        session.feed(byteArrayOf(1, 1))
        session.feed(u32(0))
        val step = session.feed(u16(4) + u16(2) + ByteArray(16) + u32(0x7FFFFFFF))
        assertTrue(step.events.isEmpty())
        assertEquals(0, session.width)
    }

    @Test
    fun `pointer and key builders spell the wire`() {
        assertArrayEquals(byteArrayOf(5, 1, 0, 16, 0, 32), rfbPointer(1, 16, 32))
        assertArrayEquals(byteArrayOf(4, 1, 0, 0, 0, 0, 0, 0x61), rfbKey(true, 0x61))
        assertArrayEquals(byteArrayOf(4, 0, 0, 0, 0, 0, 0, 0x61), rfbKey(false, 0x61))
    }

    @Test
    fun `keysymForCodePoint maps soft-keyboard characters`() {
        assertEquals(0xff0d, keysymForCodePoint(10))
        assertEquals(0xff0d, keysymForCodePoint(13))
        assertEquals(0xff08, keysymForCodePoint(8))
        assertEquals(0xff09, keysymForCodePoint(9))
        assertEquals(0x61, keysymForCodePoint('a'.code))
        assertEquals(0x010020AC, keysymForCodePoint(0x20AC))
        assertEquals(0x0101F600, keysymForCodePoint(0x1F600))
    }

    @Test
    fun `keysymsForEdit types appends and backspaces deletions`() {
        assertEquals(listOf(0x61, 0x62, 0x63), keysymsForEdit("", "abc"))
        assertEquals(listOf(0xff08), keysymsForEdit("abc", "ab"))
        assertEquals(listOf(0xff08, 0xff08), keysymsForEdit("abc", "a"))
        assertEquals(emptyList<Int>(), keysymsForEdit("abc", "abc"))
    }

    @Test
    fun `keysymsForEdit rewrites a mid-text edit from the end`() {
        // "abc" to "axc": delete "bc" from the end, then type "xc".
        assertEquals(listOf(0xff08, 0xff08, 0x78, 0x63), keysymsForEdit("abc", "axc"))
        assertEquals(listOf(0xff08, 0x78, 0x63), keysymsForEdit("ac", "axc"))
    }

    @Test
    fun `keysymsForEdit takes whole code points`() {
        assertEquals(listOf(0x0101F600, 0x61), keysymsForEdit("", "\uD83D\uDE00a"))
    }

    @Test
    fun `keysymsForEdit deletes a supplementary code point with one backspace`() {
        assertEquals(listOf(0xff08), keysymsForEdit("a\uD83D\uDE00", "a"))
        assertEquals(listOf(0xff08), keysymsForEdit("\uD83D\uDE00a", "\uD83D\uDE00"))
        assertEquals(listOf(0xff08, 0xff08), keysymsForEdit("a\uD83D\uDE00", ""))
    }

    @Test
    fun `keysymsForEdit replaces a supplementary code point sharing a high surrogate`() {
        assertEquals(listOf(0xff08, 0x0101F603), keysymsForEdit("\uD83D\uDE00", "\uD83D\uDE03"))
        assertEquals(listOf(0xff08, 0xff08, 0x0101F603, 0x61), keysymsForEdit("\uD83D\uDE00a", "\uD83D\uDE03a"))
    }

    @Test
    fun `keysymsForEdit keeps a shared supplementary prefix whole`() {
        assertEquals(listOf(0xff08, 0x62), keysymsForEdit("\uD83D\uDE00a", "\uD83D\uDE00b"))
    }

    @Test
    fun `applyKeysymPrefix advances a baseline by the pairs that went out`() {
        val keysyms = keysymsForEdit("abc", "axc")
        assertEquals("abc", applyKeysymPrefix("abc", keysyms, 0))
        assertEquals("ab", applyKeysymPrefix("abc", keysyms, 1))
        assertEquals("a", applyKeysymPrefix("abc", keysyms, 2))
        assertEquals("ax", applyKeysymPrefix("abc", keysyms, 3))
        assertEquals("axc", applyKeysymPrefix("abc", keysyms, keysyms.size))
    }

    @Test
    fun `applyKeysymPrefix applied in full lands on the target`() {
        for ((previous, current) in listOf(
            "" to "abc",
            "abc" to "",
            "a\uD83D\uDE00" to "\uD83D\uDE03b",
            "hello" to "hello world",
        )) {
            val keysyms = keysymsForEdit(previous, current)
            assertEquals(current, applyKeysymPrefix(previous, keysyms, keysyms.size))
        }
    }

    @Test
    fun `scaleToFramebuffer clamps to the framebuffer`() {
        assertEquals(479 to 150, scaleToFramebuffer(200f, 50f, 100f, 100f, 480, 300))
        assertEquals(0 to 0, scaleToFramebuffer(-10f, -10f, 100f, 100f, 480, 300))
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = java.util.zip.Deflater()
        deflater.setInput(data)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(256)
        while (!deflater.finished()) {
            val n = deflater.deflate(chunk)
            out.write(chunk, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun rgb(vararg pixels: Triple<Int, Int, Int>): ByteArray =
        pixels.flatMap { listOf(it.first.toByte(), it.second.toByte(), it.third.toByte()) }.toByteArray()

    private fun rect(x: Int, y: Int, w: Int, h: Int, encoding: Int, payload: ByteArray): ByteArray =
        rectHeader(x, y, w, h, encoding) + payload

    /** One ZRLE palette row: indices packed MSB-first, padded to a byte boundary. */
    private fun packedPaletteRow(indices: List<Int>, bits: Int): ByteArray {
        val out = mutableListOf<Byte>()
        var byte = 0
        var used = 0
        for (index in indices) {
            byte = (byte shl bits) or index
            used += bits
            if (used == 8) {
                out += byte.toByte()
                byte = 0
                used = 0
            }
        }
        if (used > 0) out += (byte shl (8 - used)).toByte()
        return out.toByteArray()
    }

    /** A ZRLE packed-palette tile: subencoding, palette, then one packed row per row. */
    private fun zrlePaletteTile(
        palette: List<Triple<Int, Int, Int>>,
        rows: List<List<Int>>,
        bits: Int,
    ): ByteArray =
        byteArrayOf(palette.size.toByte()) + rgb(*palette.toTypedArray()) +
            rows.flatMap { packedPaletteRow(it, bits).toList() }.toByteArray()

    /** Tight's variable length prefix. */
    private fun tightLen(length: Int): ByteArray = when {
        length < 128 -> byteArrayOf(length.toByte())
        length < 16384 -> byteArrayOf((length and 0x7F or 0x80).toByte(), (length shr 7).toByte())
        else -> byteArrayOf((length and 0x7F or 0x80).toByte(), (length shr 7 and 0x7F or 0x80).toByte(), (length shr 14).toByte())
    }

    @Test
    fun `Zlib decodes 4-byte pixels`() {
        val (session, _) = handshake(2, 1)
        val raw = byteArrayOf(255.toByte(), 0, 0, 0, 0, 255.toByte(), 0, 0)
        val step = session.feed(fbu(rect(0, 0, 2, 1, 6, u32(deflate(raw).size) + deflate(raw))))
        assertTrue(step.events.any { it is RfbEvent.Updated })
        assertArrayEquals(intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()), session.pixels)
    }

    @Test
    fun `Tight fill paints one colour`() {
        val (session, _) = handshake(2, 2)
        session.feed(fbu(rect(0, 0, 2, 2, 7, byteArrayOf(0x80.toByte(), 10, 20, 30))))
        assertArrayEquals(IntArray(4) { 0xFF0A141E.toInt() }, session.pixels)
    }

    @Test
    fun `Tight copy sends small rects uncompressed`() {
        val (session, _) = handshake(2, 1)
        session.feed(fbu(rect(0, 0, 2, 1, 7, byteArrayOf(0) + rgb(Triple(1, 2, 3), Triple(4, 5, 6)))))
        assertArrayEquals(intArrayOf(0xFF010203.toInt(), 0xFF040506.toInt()), session.pixels)
    }

    @Test
    fun `Tight copy inflates larger rects`() {
        val (session, _) = handshake(4, 4)
        val data = ByteArray(48) { it.toByte() }
        session.feed(fbu(rect(0, 0, 4, 4, 7, byteArrayOf(0) + tightLen(deflate(data).size) + deflate(data))))
        assertEquals(0xFF000102.toInt(), session.pixels[0])
        assertEquals(0xFF030405.toInt(), session.pixels[1])
        assertEquals(0xFF2D2E2F.toInt(), session.pixels[15])
    }

    @Test
    fun `Tight copy survives a byte-by-byte feed`() {
        val (session, _) = handshake(4, 4)
        val data = ByteArray(48) { (it * 3).toByte() }
        val message = fbu(rect(0, 0, 4, 4, 7, byteArrayOf(0) + tightLen(deflate(data).size) + deflate(data)))
        for (byte in message) session.feed(byteArrayOf(byte))
        assertEquals(0xFF000306.toInt(), session.pixels[0])
        assertEquals(0xFF090C0F.toInt(), session.pixels[1])
    }

    @Test
    fun `Tight palette packs two colours one bit per pixel`() {
        val (session, _) = handshake(4, 1)
        val payload = byteArrayOf(0x40.toByte(), 1, 1) + rgb(Triple(255, 0, 0), Triple(0, 255, 0)) + byteArrayOf(0x50)
        session.feed(fbu(rect(0, 0, 4, 1, 7, payload)))
        assertArrayEquals(
            intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt()),
            session.pixels,
        )
    }

    @Test
    fun `Tight palette indexes three colours one byte per pixel`() {
        val (session, _) = handshake(3, 1)
        val payload = byteArrayOf(0x40.toByte(), 1, 2) + rgb(Triple(1, 0, 0), Triple(0, 2, 0), Triple(0, 0, 3)) + byteArrayOf(0, 1, 2)
        session.feed(fbu(rect(0, 0, 3, 1, 7, payload)))
        assertArrayEquals(intArrayOf(0xFF010000.toInt(), 0xFF000200.toInt(), 0xFF000003.toInt()), session.pixels)
    }

    @Test
    fun `Tight gradient undoes the prediction`() {
        val (session, _) = handshake(2, 2)
        val residuals = rgb(
            Triple(10, 20, 30), Triple(5, 5, 5),
            Triple(2, 2, 2), Triple(3, 3, 3),
        )
        session.feed(fbu(rect(0, 0, 2, 2, 7, byteArrayOf(0x40.toByte(), 2) + tightLen(deflate(residuals).size) + deflate(residuals))))
        assertArrayEquals(
            intArrayOf(0xFF0A141E.toInt(), 0xFF0F1923.toInt(), 0xFF0C1620.toInt(), 0xFF141E28.toInt()),
            session.pixels,
        )
    }

    @Test
    fun `Tight NoZlib copy sends raw pixels with no length prefix`() {
        val (session, _) = handshake(2, 1)
        session.feed(fbu(rect(0, 0, 2, 1, 7, byteArrayOf(0xA0.toByte()) + rgb(Triple(1, 2, 3), Triple(4, 5, 6)))))
        assertArrayEquals(intArrayOf(0xFF010203.toInt(), 0xFF040506.toInt()), session.pixels)
    }

    @Test
    fun `Tight NoZlib with a filter id decodes palette and gradient raw`() {
        val (session, _) = handshake(4, 1)
        val palettePayload = byteArrayOf(0xE0.toByte(), 1, 1) +
            rgb(Triple(255, 0, 0), Triple(0, 255, 0)) + byteArrayOf(0x50)
        session.feed(fbu(rect(0, 0, 4, 1, 7, palettePayload)))
        assertArrayEquals(
            intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt()),
            session.pixels,
        )

        val (other, _) = handshake(2, 2)
        val residuals = rgb(
            Triple(10, 20, 30), Triple(5, 5, 5),
            Triple(2, 2, 2), Triple(3, 3, 3),
        )
        other.feed(fbu(rect(0, 0, 2, 2, 7, byteArrayOf(0xE0.toByte(), 2) + residuals)))
        assertArrayEquals(
            intArrayOf(0xFF0A141E.toInt(), 0xFF0F1923.toInt(), 0xFF0C1620.toInt(), 0xFF141E28.toInt()),
            other.pixels,
        )
    }

    @Test
    fun `a Tight palette index past the palette fails instead of crashing`() {
        val (session, _) = handshake(2, 1)
        // Three colours, one byte per pixel: the index 5 is past the palette.
        val payload = byteArrayOf(0x40.toByte(), 1, 2) +
            rgb(Triple(1, 0, 0), Triple(0, 2, 0), Triple(0, 0, 3)) + byteArrayOf(5, 0)
        val step = session.feed(fbu(rect(0, 0, 2, 1, 7, payload)))
        assertTrue(step.events.any { it is RfbEvent.Failed })
    }

    @Test
    fun `ZRLE raw tile decodes 3-byte pixels`() {
        val (session, _) = handshake(2, 1)
        val inflated = byteArrayOf(0) + rgb(Triple(9, 8, 7), Triple(6, 5, 4))
        session.feed(fbu(rect(0, 0, 2, 1, 16, u32(deflate(inflated).size) + deflate(inflated))))
        assertArrayEquals(intArrayOf(0xFF090807.toInt(), 0xFF060504.toInt()), session.pixels)
    }

    @Test
    fun `ZRLE solid tile fills`() {
        val (session, _) = handshake(3, 2)
        val inflated = byteArrayOf(1) + rgb(Triple(7, 7, 7))
        session.feed(fbu(rect(0, 0, 3, 2, 16, u32(deflate(inflated).size) + deflate(inflated))))
        assertArrayEquals(IntArray(6) { 0xFF070707.toInt() }, session.pixels)
    }

    @Test
    fun `ZRLE palette tile unpacks bit-packed indices`() {
        val (session, _) = handshake(4, 1)
        val inflated = byteArrayOf(2) + rgb(Triple(255, 0, 0), Triple(0, 255, 0)) + byteArrayOf(0x50)
        session.feed(fbu(rect(0, 0, 4, 1, 16, u32(deflate(inflated).size) + deflate(inflated))))
        assertArrayEquals(
            intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt()),
            session.pixels,
        )
    }

    @Test
    fun `ZRLE palette tiles restart packing on each row`() {
        val palette = listOf(Triple(255, 0, 0), Triple(0, 255, 0))
        val (session, _) = handshake(4, 2)
        val inflated = zrlePaletteTile(palette, listOf(listOf(1, 0, 1, 0), listOf(0, 1, 0, 1)), 1)
        session.feed(fbu(rect(0, 0, 4, 2, 16, u32(deflate(inflated).size) + deflate(inflated))))
        assertArrayEquals(
            intArrayOf(
                0xFF00FF00.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFFFF0000.toInt(),
                0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(),
            ),
            session.pixels,
        )
    }

    @Test
    fun `ZRLE palette tiles decode rows ending exactly on a byte boundary`() {
        val palette = listOf(Triple(255, 0, 0), Triple(0, 255, 0))
        val (session, _) = handshake(8, 2)
        val inflated = zrlePaletteTile(palette, listOf(List(8) { it % 2 }, List(8) { 1 - it % 2 }), 1)
        session.feed(fbu(rect(0, 0, 8, 2, 16, u32(deflate(inflated).size) + deflate(inflated))))
        assertArrayEquals(
            intArrayOf(
                0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(),
                0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(),
                0xFF00FF00.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFFFF0000.toInt(),
                0xFF00FF00.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFFFF0000.toInt(),
            ),
            session.pixels,
        )
    }

    @Test
    fun `ZRLE palette tiles unpack two and four bit indices across rows`() {
        val three = listOf(Triple(1, 0, 0), Triple(0, 2, 0), Triple(0, 0, 3))
        val (session, _) = handshake(3, 2)
        val inflated = zrlePaletteTile(three, listOf(listOf(0, 1, 2), listOf(2, 1, 0)), 2)
        session.feed(fbu(rect(0, 0, 3, 2, 16, u32(deflate(inflated).size) + deflate(inflated))))
        assertArrayEquals(
            intArrayOf(
                0xFF010000.toInt(), 0xFF000200.toInt(), 0xFF000003.toInt(),
                0xFF000003.toInt(), 0xFF000200.toInt(), 0xFF010000.toInt(),
            ),
            session.pixels,
        )

        val five = listOf(
            Triple(1, 0, 0), Triple(0, 2, 0), Triple(0, 0, 3), Triple(4, 0, 0), Triple(0, 5, 0),
        )
        val (other, _) = handshake(3, 2)
        val otherInflated = zrlePaletteTile(five, listOf(listOf(0, 4, 1), listOf(3, 2, 4)), 4)
        other.feed(fbu(rect(0, 0, 3, 2, 16, u32(deflate(otherInflated).size) + deflate(otherInflated))))
        assertArrayEquals(
            intArrayOf(
                0xFF010000.toInt(), 0xFF000500.toInt(), 0xFF000200.toInt(),
                0xFF040000.toInt(), 0xFF000003.toInt(), 0xFF000500.toInt(),
            ),
            other.pixels,
        )
    }

    @Test
    fun `a ZRLE palette index past the palette fails instead of crashing`() {
        val (session, _) = handshake(2, 1)
        // Three colours use two bits; 0xC0 puts index 3 in the first slot.
        val inflated = byteArrayOf(3) + rgb(Triple(1, 0, 0), Triple(0, 2, 0), Triple(0, 0, 3)) + byteArrayOf(0xC0.toByte())
        val step = session.feed(fbu(rect(0, 0, 2, 1, 16, u32(deflate(inflated).size) + deflate(inflated))))
        assertTrue(step.events.any { it is RfbEvent.Failed })
    }

    @Test
    fun `a ZRLE plain RLE run past the tile fails instead of painting over it`() {
        val (session, _) = handshake(2, 1)
        // A run of 4 in a 2-pixel tile.
        val inflated = byteArrayOf(128.toByte()) + rgb(Triple(1, 2, 3)) + byteArrayOf(3)
        val step = session.feed(fbu(rect(0, 0, 2, 1, 16, u32(deflate(inflated).size) + deflate(inflated))))
        assertTrue(step.events.any { it is RfbEvent.Failed })
    }

    @Test
    fun `ZRLE RLE tile runs one colour`() {
        val (session, _) = handshake(4, 1)
        val inflated = byteArrayOf(128.toByte()) + rgb(Triple(1, 2, 3)) + byteArrayOf(3)
        session.feed(fbu(rect(0, 0, 4, 1, 16, u32(deflate(inflated).size) + deflate(inflated))))
        assertArrayEquals(IntArray(4) { 0xFF010203.toInt() }, session.pixels)
    }

    @Test
    fun `ZRLE RLE-palette tile runs palette indices`() {
        val (session, _) = handshake(4, 1)
        val inflated = byteArrayOf(130.toByte()) + rgb(Triple(255, 0, 0), Triple(0, 255, 0)) + byteArrayOf(129.toByte(), 3)
        session.feed(fbu(rect(0, 0, 4, 1, 16, u32(deflate(inflated).size) + deflate(inflated))))
        assertArrayEquals(IntArray(4) { 0xFF00FF00.toInt() }, session.pixels)
    }

    @Test
    fun `an update asks for the next one as soon as it starts`() {
        val (session, _) = handshake(4, 2)
        val step = session.feed(fbu(rawRect(0, 0, 1, 1, listOf(0xFFFF0000.toInt()))))
        assertEquals(1, step.outgoing.size)
        assertArrayEquals(byteArrayOf(3, 1, 0, 0, 0, 0, 0, 4, 0, 2), step.outgoing.single())
    }

    @Test
    fun `two updates in one feed report both, ending on the second`() {
        val (session, _) = handshake(2, 1)
        val step = session.feed(
            fbu(rawRect(0, 0, 2, 1, listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()))) +
                fbu(rawRect(0, 0, 2, 1, listOf(0xFF0000FF.toInt(), 0xFFFFFFFF.toInt()))),
        )
        assertEquals(2, step.events.filterIsInstance<RfbEvent.Updated>().size)
        assertArrayEquals(intArrayOf(0xFF0000FF.toInt(), 0xFFFFFFFF.toInt()), session.pixels)
    }
}
