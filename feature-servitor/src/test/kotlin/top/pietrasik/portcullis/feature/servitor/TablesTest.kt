package top.pietrasik.portcullis.feature.servitor

import org.intellij.markdown.flavours.gfm.GFMElementTypes.HEADER
import org.intellij.markdown.flavours.gfm.GFMElementTypes.ROW
import org.intellij.markdown.flavours.gfm.GFMElementTypes.TABLE
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes.CELL
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TablesTest {
    @Test
    fun `a column is as wide as its longest word`() {
        // A heading wraps at its spaces, so it does not set the width; a word in it does.
        assertEquals(5, columnChars(listOf("1", "146"), "Moons"))
        assertEquals(8, columnChars(listOf("4,879", "139,820"), "Diameter (km)"))
        // A cell may hold more than one word, and only the longest of them is asked for.
        assertEquals(4, columnChars(listOf("New York"), "City"))
        assertEquals(7, columnChars(listOf("Mercury"), "Planet"))
    }

    @Test
    fun `the room left over is shared in proportion to the words`() {
        val width = widthsOf(listOf(1, 7), character = 10f, padding = 0f, room = 100f)
        assertWidths(listOf(12.5f, 87.5f), width)
        assertEquals(100f, width.sum())
    }

    @Test
    fun `a column is never narrower than its longest word`() {
        val width = widthsOf(listOf(5, 8), character = 10f, padding = 0f, room = 40f)
        assertWidths(listOf(50f, 80f), width)
        assert(width.sum() > 40f)
    }

    @Test
    fun `padding is taken out of the room before it is shared`() {
        val width = widthsOf(listOf(1, 3), character = 10f, padding = 20f, room = 100f)
        assertWidths(listOf(15f, 45f), width)
        assertEquals(100f, width.sum() + 20f * 2)
    }

    private val markdown = "| Planet | Diameter (km) |\n| --- | --- |\n| Mercury | 4,879 |\n| Earth | 12,742 |\n"

    /** The table's cells, read the way [WeightedTable] reads them. */
    private fun parsed(): Pair<List<ASTNode>, List<List<ASTNode>>> {
        // The parser's non-deprecated entry points take a CharSequence and a CancellationToken.
        val source: CharSequence = markdown
        val table = MarkdownParser(GFMFlavourDescriptor(), cancellationToken = CancellationToken.NonCancellable)
            .buildMarkdownTreeFromString(source)
            .children
            .first { it.type == TABLE }
        val heading = table.children.first { it.type == HEADER }.children.filter { it.type == CELL }
        val body = table.children.filter { it.type == ROW }.map { row -> row.children.filter { it.type == CELL } }
        return heading to body
    }

    // Parser gives offsets into the content, padding included; split on whitespace.
    @Test
    fun `a cell is read out of the content by the offsets the parser gave it`() {
        val (heading, body) = parsed()

        assertEquals(listOf(" Planet ", " Diameter (km) "), heading.map { cellText(markdown, it) })
        assertEquals(
            listOf(listOf(" Mercury ", " 4,879 "), listOf(" Earth ", " 12,742 ")),
            body.map { row -> row.map { cellText(markdown, it) } },
        )
    }

    // The padding the slice carries is not counted: a column is as wide as its longest word.
    @Test
    fun `a parsed table weighs each column by its longest word`() {
        val (heading, body) = parsed()

        val chars = (0 until heading.size).map { column ->
            val cells = body.mapNotNull { row -> row.getOrNull(column)?.let { cellText(markdown, it) } }
            columnChars(cells, heading.getOrNull(column)?.let { cellText(markdown, it) })
        }
        // "Mercury" sets the first column and "Diameter" the second, whatever the padding around them.
        assertEquals(listOf(7, 8), chars)
    }

    private fun assertWidths(expected: List<Float>, actual: List<Float>) {
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (want, got) -> assertEquals(want, got, 0.01f) }
    }
}
