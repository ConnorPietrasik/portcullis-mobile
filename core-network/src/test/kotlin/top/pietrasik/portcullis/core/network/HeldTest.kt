package top.pietrasik.portcullis.core.network

import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The pair a 304 has to name, and the request the validator goes on. */
class HeldTest {

    private fun get() = Request.Builder().url("http://127.0.0.1/api/v1/sessions")

    @Test
    fun `a route that has not answered revalidates nothing`() {
        val held = Held<String>()

        assertNull(held.body)
        assertNull(held.revalidating(get()).build().header("If-None-Match"))
    }

    @Test
    fun `a success is kept whole, and nothing else displaces it`() {
        val held = Held<String>()
        held.remember(ApiResponse.Success("one", "\"rows-7\""))

        assertEquals("one", held.body)
        assertEquals("\"rows-7\"", held.revalidating(get()).build().header("If-None-Match"))

        held.remember(ApiResponse.NotModified)
        held.remember(ApiResponse.Refused(403, null))
        held.remember(ApiResponse.NoContent)

        assertEquals("one", held.body)
        assertEquals("\"rows-7\"", held.revalidating(get()).build().header("If-None-Match"))
    }

    // A delta replaces the body in place and keeps the validator that issued it.
    @Test
    fun `a delta replaces the body and keeps the validator`() {
        val held = Held<String>()
        held.remember(ApiResponse.Success("one", "\"rows-7\""))

        assertEquals("two", held.apply { "two" })

        assertEquals("two", held.body)
        assertEquals("\"rows-7\"", held.revalidating(get()).build().header("If-None-Match"))
        assertTrue(held.deltaApplied)
    }

    // A 304 after a delta names the pre-delta body, so the pair drops and the next fetch is unconditional.
    @Test
    fun `a 304 after a delta drops the pair`() {
        val held = Held<String>()
        held.remember(ApiResponse.Success("one", "\"rows-7\""))
        held.apply { "two" }

        held.remember(ApiResponse.NotModified)

        assertNull(held.body)
        assertNull(held.revalidating(get()).build().header("If-None-Match"))
        assertFalse(held.deltaApplied)
    }

    // An atomic delta keeps the validator, sets the delta flag, and reports the new body.
    @Test
    fun `apply transforms the held body in place and keeps the validator`() {
        val held = Held<String>()
        held.remember(ApiResponse.Success("one", "\"rows-7\""))

        assertEquals("ONE", held.apply { it.uppercase() })
        assertEquals("ONE", held.body)
        assertEquals("\"rows-7\"", held.revalidating(get()).build().header("If-None-Match"))
        assertTrue(held.deltaApplied)
    }

    // A transform that declines leaves the pair alone, as does one on an empty Held.
    @Test
    fun `apply declines leave the held pair alone`() {
        val held = Held<String>()
        held.remember(ApiResponse.Success("one", "\"rows-7\""))

        assertNull(held.apply { null })
        assertEquals("one", held.body)
        assertFalse(held.deltaApplied)

        assertNull(Held<String>().apply { "two" })
    }

    // A route that answers without a validator has nothing to send, and inventing one would ask for
    // a 304 the server cannot honour.
    @Test
    fun `a success that carried no validator revalidates nothing`() {
        val held = Held<String>()
        held.remember(ApiResponse.Success("one", null))

        assertEquals("one", held.body)
        assertNull(held.revalidating(get()).build().header("If-None-Match"))
    }
}
