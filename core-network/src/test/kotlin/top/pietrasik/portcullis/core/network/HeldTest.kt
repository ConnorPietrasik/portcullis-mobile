package top.pietrasik.portcullis.core.network

import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
