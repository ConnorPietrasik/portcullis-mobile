package top.pietrasik.portcullis.core.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * The body every screen sits in: an edge-to-edge surface, a title, and room to breathe.
 *
 * [backdrop] is drawn under the safe insets, so it runs behind the system bars rather than
 * stopping short of them. [actions] sit level with the title, at the far edge. [scrollState] is
 * the scroll [scrollable] drives, for a caller that reads or moves it itself.
 */
@Composable
fun ScaffoldScreen(
    title: String,
    titleStyle: TextStyle = MaterialTheme.typography.headlineMedium,
    scrollable: Boolean = false,
    scrollState: ScrollState? = null,
    backdrop: @Composable BoxScope.() -> Unit = {},
    onTitleClick: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    onRefresh: (() -> Unit)? = null,
    refreshing: Boolean = false,
    body: @Composable ColumnScope.() -> Unit,
) {
    require(scrollState == null || scrollable) { "scrollState needs scrollable" }
    val top = remember { mutableIntStateOf(0) }
    CompositionLocalProvider(LocalBodyTop provides top) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxSize()) {
                backdrop()
                val column: @Composable () -> Unit = {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .safeDrawingPadding() // Bars, cutout and keyboard.
                            // Ahead of the scroll, so it stays put as the scroll moves.
                            .onGloballyPositioned { top.value = it.positionInWindow().y.roundToInt() }
                            .then(if (scrollable) Modifier.verticalScroll(scrollState ?: rememberScrollState()) else Modifier)
                            .padding(PaddingValues(horizontal = 24.dp, vertical = 8.dp)), // Insets are above.
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = title,
                                style = titleStyle,
                                modifier = Modifier.weight(1f)
                                    .then(if (onTitleClick == null) Modifier else Modifier.clickable { onTitleClick() }),
                            )
                            actions()
                        }
                        body()
                    }
                }
                if (onRefresh != null) {
                    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) { column() }
                } else {
                    column()
                }
            }
        }
    }
}

/** The y of a [ScaffoldScreen]'s scroll viewport in window coordinates — the origin an offset into the scroll is measured from. */
val LocalBodyTop = staticCompositionLocalOf<State<Int>> { error("no ScaffoldScreen above") }
