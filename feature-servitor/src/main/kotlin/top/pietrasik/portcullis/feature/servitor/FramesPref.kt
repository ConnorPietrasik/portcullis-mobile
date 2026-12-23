package top.pietrasik.portcullis.feature.servitor

import android.content.Context
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Whether browser frames are shown. Default off. [store] is a parameter so tests use their own. */
class FramesPref(private val store: DataStore<Preferences>) {

    constructor(context: Context) : this(context.servitorStore)

    private val _ready = mutableStateOf(false)

    /** False until the first snapshot is read. */
    val ready: State<Boolean> = _ready

    private val _on = mutableStateOf(false)

    val on: State<Boolean> = _on

    private var chosen = false

    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    init {
        scope.launch {
            // A store that throws leaves the default standing.
            val saved = runCatching { store.data.first() }.getOrNull()
            // Don't overwrite a choice made before this read landed.
            if (!chosen) saved?.get(FramesKey)?.let { _on.value = it }
            _ready.value = true
        }
    }

    fun choose(on: Boolean) {
        chosen = true
        _on.value = on
        // A failed write costs the choice at next launch, not now.
        scope.launch { runCatching { store.edit { it[FramesKey] = on } } }
    }

    private companion object {
        val FramesKey = booleanPreferencesKey("frames")
    }
}
