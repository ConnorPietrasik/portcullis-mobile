package top.pietrasik.portcullis.feature.panel

import android.content.Context
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val Context.genStore by preferencesDataStore(name = "gen")

/**
 * The pages the route serves. Outside them it clamps rather than refusing, so the settings gate the
 * stored value to a page the gallery is given.
 */
internal val PageRange = 1..200

/**
 * How many records the gallery lists at once, on disk.
 *
 * The filter, the search and the recency window are not remembered: those are questions asked of the
 * moment, while this is a standing choice about how much of the answer to fetch over a metered link.
 *
 * The gen feature's own store rather than a `:core-*` one, so lifting the feature into a standalone
 * APK takes its settings with it.
 */
class PageLimit(context: Context) {

    private val store = context.genStore

    private val _ready = mutableStateOf(false)

    /** False until the first snapshot is in, so the gallery does not ask on the default first. */
    val ready: State<Boolean> = _ready

    private val _limit = mutableStateOf(PanelApi.JOB_PAGE)

    /** How many records a window of the history asks for. */
    val limit: State<Int> = _limit

    /** Nothing cancels this scope: a choice is worth keeping when it is made, not only while a screen is up. */
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    init {
        scope.launch {
            // A store that throws is a choice nobody made: the default stands rather than a crash.
            val saved = runCatching { store.data.first() }.getOrNull()
            saved?.get(intPreferencesKey(LIMIT))?.let { _limit.value = it }
            _ready.value = true
        }
    }

    /** Lists [count] from now on. */
    fun choose(count: Int) {
        _limit.value = count
        // A failed write costs the choice at the next launch, not now: the row is already lit.
        scope.launch { runCatching { store.edit { it[intPreferencesKey(LIMIT)] = count } } }
    }

    private companion object {
        const val LIMIT = "gallery.page"
    }
}
