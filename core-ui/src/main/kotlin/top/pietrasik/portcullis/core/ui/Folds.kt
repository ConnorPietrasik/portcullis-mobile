package top.pietrasik.portcullis.core.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val Context.foldStore by preferencesDataStore(name = "folds")

/**
 * Which sections are open, on disk. `rememberSaveable` survives a rotation and a trip to another
 * screen, but not the process being killed. Every change is written through as it is made.
 */
class Folds(context: Context) {

    private val store = context.foldStore

    private val _ready = mutableStateOf(false)

    /** False until the first snapshot is in. */
    val ready: State<Boolean> = _ready

    /** Nothing cancels this scope: a fold is worth keeping when it is made, not only while a screen is up. */
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    private val stored = mutableStateMapOf<String, Boolean>()

    init {
        scope.launch {
            // A store that throws is folds nobody chose: the defaults stand rather than a crash, and the gate lifts.
            val saved = runCatching { store.data.first() }.getOrNull()
            saved?.asMap()?.forEach { (key, value) ->
                (value as? Boolean)?.let { stored[key.name] = it }
            }
            _ready.value = true
        }
    }

    /** [key]'s fold as state. Screens reach it through [rememberFold]. */
    internal fun state(key: String, defaultOpen: Boolean): MutableState<Boolean> = Fold(key, defaultOpen)

    private fun put(key: String, open: Boolean) {
        stored[key] = open
        // A failed write costs the fold at the next launch, not now: the toggle already stands in memory.
        scope.launch { runCatching { store.edit { it[booleanPreferencesKey(key)] = open } } }
    }

    /** One fold, reading and writing the store rather than a copy of it. */
    private inner class Fold(private val key: String, private val defaultOpen: Boolean) : MutableState<Boolean> {

        override var value: Boolean
            get() = stored[key] ?: defaultOpen
            set(newValue) = put(key, newValue)

        override fun component1() = value

        override fun component2(): (Boolean) -> Unit = { value = it }
    }
}

/**
 * A section's fold, as state a call site holds with `by`: `var open by rememberFold(folds, key, true)`.
 * [defaultOpen] is what a fresh install shows.
 */
@Composable
fun rememberFold(folds: Folds, key: String, defaultOpen: Boolean): MutableState<Boolean> =
    remember(folds, key, defaultOpen) { folds.state(key, defaultOpen) }
