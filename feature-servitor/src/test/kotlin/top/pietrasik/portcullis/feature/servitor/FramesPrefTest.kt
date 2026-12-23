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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Frames are off until chosen, and the choice outlives the holder. */
@OptIn(ExperimentalCoroutinesApi::class)
class FramesPrefTest {

    private val store = MemoryStore()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `frames are off by default`() {
        val frames = FramesPref(store)
        assertTrue(frames.ready.value)
        assertFalse(frames.on.value)
    }

    @Test
    fun `a choice is read back by the next holder`() {
        FramesPref(store).choose(true)
        val next = FramesPref(store)
        assertTrue(next.ready.value)
        assertTrue(next.on.value)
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
