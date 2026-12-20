package top.pietrasik.portcullis.feature.servitor

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.compose.LocalMarkdownColors
import com.mikepenz.markdown.compose.LocalMarkdownDimens
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.compose.elements.MarkdownDivider
import com.mikepenz.markdown.compose.elements.MarkdownTableBasicText
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes.HEADER
import org.intellij.markdown.flavours.gfm.GFMElementTypes.ROW
import org.intellij.markdown.flavours.gfm.GFMTokenTypes.CELL
import org.intellij.markdown.flavours.gfm.GFMTokenTypes.TABLE_SEPARATOR

/** Table weighed by each column's longest word; overflow scrolls sideways instead of breaking words. */
@Composable
internal fun WeightedTable(model: MarkdownComponentModel) {
    val content = model.content
    val style = model.typography.table
    val header = remember(model) { cells(model.node.children.filter { it.type == HEADER }.firstOrNull()) }
    val rows = remember(model) { model.node.children.filter { it.type == ROW }.map { cells(it) } }
    val ruled = remember(model) { model.node.children.any { it.type == TABLE_SEPARATOR } }
    // Weighed in characters (one face and size); markup counts, so bold cells come out a shade wide.
    val chars = remember(header, rows, content) {
        val columns = maxOf(header.size, rows.maxOfOrNull { it.size } ?: 0)
        (0 until columns).map { column ->
            val body = rows.mapNotNull { row -> row.getOrNull(column)?.let { cellText(content, it) } }
            columnChars(body, header.getOrNull(column)?.let { cellText(content, it) })
        }
    }
    // Average glyph width, scaled by font scale.
    val fontScale = LocalDensity.current.fontScale
    val size = style.fontSize.value
    val char = (if (size.isNaN()) 14f else size) * fontScale * Advance
    val padding = CellPadding.value * 2
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .background(
                LocalMarkdownColors.current.tableBackground,
                RoundedCornerShape(LocalMarkdownDimens.current.tableCornerSize),
            ),
    ) {
        val widths = widthsOf(chars, char, padding, maxWidth.value)
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            TableRow(header, content, style, widths)
            if (ruled) MarkdownDivider(Modifier.fillMaxWidth())
            rows.forEach { TableRow(it, content, style, widths) }
        }
    }
}

@Composable
private fun TableRow(cells: List<ASTNode>, content: String, style: TextStyle, width: List<Float>) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        cells.forEachIndexed { column, cell ->
            Column(Modifier.padding(CellPadding).width(width[column].dp)) {
                MarkdownTableBasicText(content, cell, style, maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip)
            }
        }
    }
}

private fun cells(node: ASTNode?) = node?.children.orEmpty().filter { it.type == CELL }

internal fun cellText(content: String, cell: ASTNode): String = content.substring(cell.startOffset, cell.endOffset)

/** Longest word in the heading or any cell. */
internal fun columnChars(cells: List<String>, heading: String?): Int =
    (cells + listOfNotNull(heading)).flatMap { it.words() }.maxOfOrNull { it.length } ?: 1

private fun String.words() = splitToSequence(' ', '\t', '\n', '\r')

/** Column widths: longest word each, spare room shared in proportion. */
internal fun widthsOf(chars: List<Int>, character: Float, padding: Float, room: Float): List<Float> {
    val words = chars.map { it * character }
    val ask = words.sum().coerceAtLeast(1f)
    val spare = (room - padding * chars.size - ask).coerceAtLeast(0f)
    return words.map { it + spare * (it / ask) }
}

private val CellPadding = 6.dp

// Average glyph advance; errs wide, since a short column breaks words.
private const val Advance = 0.62f
