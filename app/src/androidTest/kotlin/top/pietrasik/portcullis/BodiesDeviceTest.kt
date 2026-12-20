package top.pietrasik.portcullis

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import top.pietrasik.portcullis.feature.servitor.BodyKind
import top.pietrasik.portcullis.feature.servitor.BodyPolicy
import top.pietrasik.portcullis.feature.servitor.Bodies
import java.io.File

/** DataStore half of the body settings; the ask rule is pinned by BodiesTest. */
@RunWith(AndroidJUnit4::class)
class BodiesDeviceTest {

    // `choose` writes without waiting, so wait for the write to land.
    @Test
    fun aChoiceSurvivesTheStore() {
        val first = Bodies(store)
        awaitReady(first)
        val wanted = if (first.policy(BodyKind.Tools) == BodyPolicy.Never) BodyPolicy.Always else BodyPolicy.Never

        first.choose(BodyKind.Tools, wanted)
        // The in-memory answer is immediate; the store's is not.
        assertEquals(wanted, first.policy(BodyKind.Tools))

        assertEquals(wanted, awaitChoice(BodyKind.Tools, wanted))
        assertEquals(BodyPolicy.Auto, Bodies(store).also(::awaitReady).policy(BodyKind.Reasoning))
    }

    /** This run's own store, in cache; one instance, since two on one file lock each other out. */
    private val store by lazy {
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "servitor-test.preferences_pb")
        file.delete()
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + Job())) { file }
    }

    /** Read [kind] back until it says [wanted]. */
    private fun awaitChoice(kind: BodyKind, wanted: BodyPolicy): BodyPolicy {
        var last = wanted
        repeat(100) {
            val reader = Bodies(store)
            awaitReady(reader)
            last = reader.policy(kind)
            if (last == wanted) return last
            Thread.sleep(50)
        }
        throw AssertionError("the store never took $wanted for $kind, last read $last")
    }

    /** Wait for the first snapshot. */
    private fun awaitReady(bodies: Bodies) {
        repeat(100) {
            if (bodies.ready.value) return
            Thread.sleep(50)
        }
        throw AssertionError("the store never answered")
    }
}
