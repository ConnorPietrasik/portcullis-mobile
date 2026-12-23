package top.pietrasik.portcullis.feature.servitor

import android.content.Context
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.pietrasik.portcullis.core.network.Metering

internal val Context.servitorStore by preferencesDataStore(name = "servitor")

/** The two kinds of body the phone can be told to stop asking for. */
enum class BodyKind { Tools, Reasoning }

/** What a kind is worth asking for. [Auto] is the only one that reads the link. */
enum class BodyPolicy { Auto, Always, Never }

/** Whether [policy] asks for a body on [metering]: only [Auto] reads the link. */
internal fun BodyPolicy.asks(metering: Metering): Boolean = when (this) {
    BodyPolicy.Always -> true
    BodyPolicy.Never -> false
    BodyPolicy.Auto -> metering == Metering.Unmetered
}

/** Categories the opening ask carries; `compaction` rides reasoning (no per-marker ask exists). */
internal fun openingAsk(tools: BodyPolicy, reasoning: BodyPolicy, metering: Metering): List<String> = buildList {
    if (tools.asks(metering)) add(Ask.Tools)
    if (reasoning.asks(metering)) {
        add(Ask.Thinking)
        add(Ask.Compaction)
    }
}

/** `?want=` entries, one per parameter. Unknown entries are a 400, so spellings live here only. */
object Ask {

    /** Every tool body of the run: each call's arguments and its output. */
    const val Tools = "tools"

    /** Every message's reasoning. */
    const val Thinking = "thinking"

    /** Every compaction summary. No per-marker entry exists — `think:` names a message's reasoning. */
    const val Compaction = "compaction"

    /** One call's bodies, and no other's. */
    fun call(toolCallId: String) = "tool:$toolCallId"

    /** One message's reasoning. The tail refuses it: a frame names no message. */
    fun message(entryId: String) = "think:$entryId"

    /** Whether [entry] is one only a snapshot can honour, so the tail is opened without it. */
    fun isMessage(entry: String) = entry.startsWith(Message)

    private const val Message = "think:"
}

/** The two body settings, in this feature's own store. [store] is a parameter so tests use their own file. */
class Bodies(private val store: DataStore<Preferences>) {

    constructor(context: Context) : this(context.servitorStore)

    private val _ready = mutableStateOf(false)

    /** False until the first snapshot is read. */
    val ready: State<Boolean> = _ready

    private val stored = mutableStateMapOf<BodyKind, BodyPolicy>()

    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    init {
        scope.launch {
            // A store that throws leaves the defaults standing.
            val saved = runCatching { store.data.first() }.getOrNull()
            BodyKind.entries.forEach { kind ->
                // Don't overwrite a choice made before this read landed.
                if (kind in stored) return@forEach
                val value = saved?.get(stringPreferencesKey(kind.name)) ?: return@forEach
                BodyPolicy.entries.firstOrNull { it.name == value }?.let { stored[kind] = it }
            }
            _ready.value = true
        }
    }

    fun policy(kind: BodyKind): BodyPolicy = stored[kind] ?: BodyPolicy.Auto

    fun choose(kind: BodyKind, policy: BodyPolicy) {
        stored[kind] = policy
        // A failed write costs the choice at next launch, not now.
        scope.launch { runCatching { store.edit { it[stringPreferencesKey(kind.name)] = policy.name } } }
    }
}
