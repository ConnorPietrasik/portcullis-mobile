package top.pietrasik.portcullis.core.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.pietrasik.portcullis.core.network.Metering
import top.pietrasik.portcullis.core.network.NetworkMetering
import top.pietrasik.portcullis.core.network.PollCadence

private val Context.cadenceStore by preferencesDataStore(name = "cadences")

/** Endpoints and defaults live with the feature that polls them. */
interface PollEndpoint {
    /** Store key. Stable: stored intervals outlive renames. */
    val key: String

    val default: PollCadence
}

/** Poll intervals chosen on this phone, per endpoint and link. */
class PollCadences(
    private val store: DataStore<Preferences>,
    metering: StateFlow<Metering>,
) {

    constructor(context: Context, metering: NetworkMetering) : this(context.cadenceStore, metering.metering)

    private val _chosen = mutableStateMapOf<String, PollCadence>()

    private val _ready = mutableStateOf(false)

    /** False until the first snapshot is read. */
    val ready: State<Boolean> = _ready

    val link: StateFlow<Metering> = metering

    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    init {
        scope.launch {
            val saved = runCatching { store.data.first() }.getOrNull()
            saved?.asMap()?.keys?.filter { it.name.endsWith(WIFI) }?.forEach { key ->
                val endpoint = key.name.removeSuffix(WIFI)
                val wifi = saved[longPreferencesKey("$endpoint$WIFI")] ?: return@forEach
                val cellular = saved[longPreferencesKey("$endpoint$CELLULAR")] ?: return@forEach
                _chosen[endpoint] = PollCadence(wifi, cellular)
            }
            _ready.value = true
        }
    }

    fun cadence(endpoint: PollEndpoint): PollCadence = _chosen[endpoint.key] ?: endpoint.default

    /** [endpoint]'s interval on the link in use. Recomposes on choice or link change, restarting polls. */
    @Composable
    fun millis(endpoint: PollEndpoint): Long {
        val chosen = _chosen[endpoint.key] ?: endpoint.default
        val link by this.link.collectAsState()
        return chosen.millis(link)
    }

    fun choose(endpoint: PollEndpoint, cadence: PollCadence) {
        _chosen[endpoint.key] = cadence
        // A failed write only costs the choice at next launch.
        scope.launch {
            runCatching {
                store.edit {
                    it[longPreferencesKey("${endpoint.key}$WIFI")] = cadence.wifi
                    it[longPreferencesKey("${endpoint.key}$CELLULAR")] = cadence.cellular
                }
            }
        }
    }

    private companion object {
        const val WIFI = ".wifi"
        const val CELLULAR = ".cellular"
    }
}
