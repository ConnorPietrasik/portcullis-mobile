package top.pietrasik.portcullis.feature.servitor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.Test

/** Reading a frame's body: what the transcript draws, and what a withheld body leaves behind. */
class FramesTest {

    // Size from characters, padded or not: count groups, not padding.
    @Test
    fun `a body's size is its characters, padded or not`() {
        assertEquals(0, decodedSize(""))
        assertEquals(1, decodedSize("QQ=="))
        assertEquals(2, decodedSize("AAA="))
        assertEquals(3, decodedSize("AAAA"))
        assertEquals(1, decodedSize("QQ"))
        assertEquals(2, decodedSize("AAA"))
        assertEquals(3, decodedSize("AAAA"))
        assertEquals(4, decodedSize("AAABAA"))
        assertEquals(5, decodedSize("AAABAQA"))
    }

    // A picture rides the body it came in, so its bytes are the decoded body rather than a claim.
    @Test
    fun `a carried picture keeps its bytes and a withheld one keeps only its meter`() {
        val frame = """{"toolCallId":"c1","content":[{"type":"text","text":"here"},{"type":"image","mimeType":"image/png","data":"AAABAQA"}]}"""
        val carried = Output.of(frame.bodyOrNull(), "content")

        assertEquals("here", carried.text)
        assertEquals(5, carried.images.single().bytes)
        assertEquals("image/png", carried.images.single().mime)
        assertEquals("AAABAQA", carried.images.single().data)

        // The projection replaces the key with an empty object and leaves its claim and meters beside it.
        val withheld = Output.of("""{"content":{},"content_chars":900,"images":[{"mime":"image/webp","bytes":2048}]}""".bodyOrNull(), "content")
        assertEquals("", withheld.text)
        assertEquals(900, withheld.chars)
        assertEquals(listOf("image/webp"), withheld.images.map { it.mime })
        assertNull(withheld.images.single().data)
    }

    // Envelope gone: size and meters ride the frame.
    @Test
    fun `a withheld envelope keeps the meters left on the frame`() {
        val withheld = frameOutput(
            """{"result":{},"result_chars":900,"images":[{"mime":"image/png","bytes":2048}]}""".bodyOrNull()!!,
            "result",
        )
        assertEquals(900, withheld.chars)
        assertEquals(listOf("image/png"), withheld.images.map { it.mime })
        assertEquals(2048, withheld.images.single().bytes)
        assertNull(withheld.images.single().data)

        val picturesOnly = frameOutput(
            """{"result":{},"images":[{"mime":"image/webp","bytes":1024}]}""".bodyOrNull()!!,
            "result",
        )
        assertNull(picturesOnly.chars)
        assertEquals(listOf("image/webp"), picturesOnly.images.map { it.mime })
    }

    // A kept envelope passes through verbatim, with no size left beside it.
    @Test
    fun `a kept envelope reads its text and no size`() {
        val kept = frameOutput(
            """{"result":{"content":[{"type":"text","text":"x"}]},"isError":false}""".bodyOrNull()!!,
            "result",
        )
        assertEquals("x", kept.text)
        assertNull(kept.chars)
    }
}
