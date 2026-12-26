package top.pietrasik.portcullis.core.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.network.Metering
import top.pietrasik.portcullis.core.network.PollCadence

/** Intervals default per link, and a choice outlives the holder that made it. */
@OptIn(ExperimentalCoroutinesApi::class)
class PollCadencesTest {

    private val store = MemoryStore()
    private val link = MutableStateFlow(Metering.Unmetered)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `an endpoint nobody chose keeps its own defaults`() {
        val cadences = PollCadences(store, link)
        assertEquals(Probe.default, cadences.cadence(Probe))
    }

    // The point of the pair: the same endpoint reads differently on the two links, and the store
    // holds both figures rather than whichever one happened to be in use when it was chosen.
    @Test
    fun `a choice is read back per link`() {
        val cadences = PollCadences(store, link)
        cadences.choose(Probe, PollCadence(2_000L, 60_000L))

        val next = PollCadences(store, link)
        assertEquals(PollCadence(2_000L, 60_000L), next.cadence(Probe))
    }

    // Two endpoints share one file, so one's write must not reach the other's row.
    @Test
    fun `one endpoint's choice leaves the other alone`() {
        val cadences = PollCadences(store, link)
        cadences.choose(Probe, PollCadence(2_000L, 60_000L))

        assertEquals(Other.default, cadences.cadence(Other))
    }

    @Test
    fun `the ready gate lifts once the first snapshot is read`() {
        assertEquals(true, PollCadences(store, link).ready.value)
    }

    private object Probe : PollEndpoint {
        override val key = "probe"
        override val default = PollCadence(5_000L, 30_000L)
    }

    private object Other : PollEndpoint {
        override val key = "other"
        override val default = PollCadence(10_000L, 120_000L)
    }

    private class MemoryStore : DataStore<Preferences> {
        private val state = MutableStateFlow<Preferences>(emptyPreferences())

        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            val updated = transform(state.value)
            state.value = updated
            return updated
        }
    }
}
