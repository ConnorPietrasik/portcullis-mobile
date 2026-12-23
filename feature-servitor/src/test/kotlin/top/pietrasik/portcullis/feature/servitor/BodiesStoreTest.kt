package top.pietrasik.portcullis.feature.servitor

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

/** Bodies are Auto until chosen, and the choice outlives the holder. */
@OptIn(ExperimentalCoroutinesApi::class)
class BodiesStoreTest {

    private val store = MemoryStore()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `bodies are auto by default`() {
        val bodies = Bodies(store)
        assertEquals(BodyPolicy.Auto, bodies.policy(BodyKind.Tools))
        assertEquals(BodyPolicy.Auto, bodies.policy(BodyKind.Reasoning))
    }

    @Test
    fun `a choice is read back by the next holder`() {
        Bodies(store).choose(BodyKind.Tools, BodyPolicy.Never)
        val next = Bodies(store)
        assertEquals(BodyPolicy.Never, next.policy(BodyKind.Tools))
        assertEquals(BodyPolicy.Auto, next.policy(BodyKind.Reasoning))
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
