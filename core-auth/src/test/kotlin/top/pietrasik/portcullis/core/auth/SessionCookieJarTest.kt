package top.pietrasik.portcullis.core.auth

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionCookieJarTest {

    private val store = InMemorySessionStore()
    private val jar = SessionCookieJar(store)

    /** Counts vault reads, which on device are Keystore round trips behind an auth window. */
    private class CountingStore(private val delegate: SessionStore) : SessionStore {
        var reads = 0
        override fun save(cookie: Cookie) = delegate.save(cookie)
        override fun load(): Cookie? {
            reads++
            return delegate.load()
        }

        override fun clear() = delegate.clear()
    }

    /** The vault with its authentication window shut, which is how a save is refused on device. */
    private class RefusingStore(private val delegate: SessionStore) : SessionStore {
        var refuses = true
        override fun save(cookie: Cookie) {
            if (refuses) throw SessionLockedException()
            delegate.save(cookie)
        }

        override fun load(): Cookie? = delegate.load()

        override fun clear() = delegate.clear()
    }

    private val sessionUrl = "https://panel.pietrasik.top/".toHttpUrl()

    private fun session(value: String = "abc", domain: String = "pietrasik.top") =
        Cookie.Builder().name("authelia_session").value(value).domain(domain).path("/").build()

    @Test
    fun `the session cookie is kept and re-sent to a sibling service`() {
        jar.saveFromResponse(sessionUrl, listOf(session()))

        val sent = jar.loadForRequest("https://servitor.pietrasik.top/api/v1/sessions".toHttpUrl())
        assertEquals(listOf(session()), sent)
    }

    // The cookie is scoped to the apex domain, so a host outside it must not receive it.
    @Test
    fun `a host outside the cookie domain gets nothing`() {
        jar.saveFromResponse(sessionUrl, listOf(session()))

        assertTrue(jar.loadForRequest("https://example.com/".toHttpUrl()).isEmpty())
    }

    @Test
    fun `a host-only cookie is not widened to siblings`() {
        val hostOnly = Cookie.Builder()
            .name("authelia_session").value("abc").hostOnlyDomain("panel.pietrasik.top").path("/").build()
        jar.saveFromResponse(sessionUrl, listOf(hostOnly))

        assertTrue(jar.loadForRequest("https://servitor.pietrasik.top/".toHttpUrl()).isEmpty())
    }

    @Test
    fun `only the session cookie is stored`() {
        val other = Cookie.Builder().name("other").value("x").domain("pietrasik.top").path("/").build()
        jar.saveFromResponse(sessionUrl, listOf(other, session("keep")))

        assertEquals("keep", store.load()?.value)
    }

    // The TOTP call regenerates the cookie; the second one has to win or the session is level 1.
    @Test
    fun `a regenerated cookie replaces the first`() {
        jar.saveFromResponse(sessionUrl, listOf(session("first")))
        jar.saveFromResponse(sessionUrl, listOf(session("second")))

        assertEquals("second", store.load()?.value)
    }

    @Test
    fun `forgetting drops it`() {
        jar.saveFromResponse(sessionUrl, listOf(session()))
        jar.forget()

        assertNull(store.load())
        assertTrue(jar.loadForRequest(sessionUrl).isEmpty())
    }

    // Reading the vault is a Keystore call guarded by an authentication window, so serving it from
    // memory is what lets one unlock cover a whole session instead of prompting per request.
    @Test
    fun `a saved session needs no vault read at all`() {
        val counting = CountingStore(store)
        val jar = SessionCookieJar(counting)
        jar.saveFromResponse(sessionUrl, listOf(session()))

        repeat(5) { jar.loadForRequest("https://servitor.pietrasik.top/".toHttpUrl()) }

        assertEquals(0, counting.reads)
    }

    @Test
    fun `a cold jar reads the vault once and then serves from memory`() {
        val counting = CountingStore(store)
        store.save(session())
        val jar = SessionCookieJar(counting)

        repeat(5) { jar.loadForRequest(sessionUrl) }

        assertEquals(1, counting.reads)
    }

    @Test
    fun `forgetting also drops the in-memory session`() {
        val counting = CountingStore(store)
        store.save(session())
        val jar = SessionCookieJar(counting)

        jar.loadForRequest(sessionUrl)
        jar.forget()

        assertTrue(jar.loadForRequest(sessionUrl).isEmpty())
    }

    // Authelia refreshes the cookie as it nears expiry, so an ordinary poll can answer Set-Cookie
    // and reach save() with the window shut. The request that carried it has nothing to do with the
    // vault, and must not fail on a session it cannot write down.
    @Test
    fun `a refused save keeps the session the jar was given`() {
        val jar = SessionCookieJar(RefusingStore(store))

        jar.saveFromResponse(sessionUrl, listOf(session("refreshed")))

        assertEquals(listOf(session("refreshed")), jar.loadForRequest(sessionUrl))
    }

    @Test
    fun `a refused save is reported rather than thrown`() {
        val jar = SessionCookieJar(RefusingStore(store))

        jar.saveFromResponse(sessionUrl, listOf(session()))

        assertTrue(jar.persistFailure is SessionLockedException)
    }

    // The screen asks after its own call, so it must not read a refusal from an earlier attempt
    // once the window has opened and a later save landed.
    @Test
    fun `a save that lands clears an earlier refusal`() {
        val refusing = RefusingStore(store)
        val jar = SessionCookieJar(refusing)
        jar.saveFromResponse(sessionUrl, listOf(session("first")))

        refusing.refuses = false
        jar.saveFromResponse(sessionUrl, listOf(session("second")))

        assertNull(jar.persistFailure)
        assertEquals("second", store.load()?.value)
    }
}
