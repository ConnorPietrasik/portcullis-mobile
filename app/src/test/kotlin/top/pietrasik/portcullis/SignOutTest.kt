package top.pietrasik.portcullis

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import mockwebserver3.junit5.StartStop
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import top.pietrasik.portcullis.core.auth.Authelia
import top.pietrasik.portcullis.core.auth.SessionCookieJar
import top.pietrasik.portcullis.core.auth.SessionStore

/**
 * What a 401 is allowed to destroy. Signing out costs a password and a code, so the portal's own
 * answer is what decides, and the three answers are not the same thing.
 */
class SignOutTest {

    @StartStop
    private val server = MockWebServer()

    private lateinit var signOut: SignOut

    private val jar = SessionCookieJar(InMemoryStore())

    @BeforeEach
    fun setUp() {
        val http = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).build()
        signOut = SignOut(Authelia(server.url("/"), http), jar)
    }

    private fun portal(level: Int) = MockResponse.Builder()
        .code(200)
        .addHeader("Content-Type", "application/json")
        .body("""{"status":"OK","data":{"username":"p","authentication_level":$level}}""")
        .build()

    private fun sessionCookie() = jar.loadForRequest("https://panel.pietrasik.top/".toHttpUrl())

    // A live session stays: one endpoint's 401 is not the portal's verdict.
    @Test
    fun `a session the portal still holds is left alone`() = runTest {
        server.enqueue(portal(2))

        assertEquals(false, signOut.ifGone())
        assertEquals("/api/state", server.takeRequest().target)
        assertNull(sessionCookie().firstOrNull())
    }

    @Test
    fun `a session the portal calls anonymous is ended`() = runTest {
        server.enqueue(portal(0))
        server.enqueue(MockResponse.Builder().code(200).build())

        assertEquals(true, signOut.ifGone())
        assertEquals("/api/state", server.takeRequest().target)
        assertEquals("/api/logout", server.takeRequest().target)
    }

    // Not being able to ask is not the same as being told no.
    @Test
    fun `a portal that does not answer leaves the session standing`() = runTest {
        server.enqueue(
            MockResponse.Builder().code(500).body("{}").onResponseBody(SocketEffect.CloseSocket()).build(),
        )

        assertEquals(false, signOut.ifGone())
    }

    // Asked for by name, the portal is not consulted at all.
    @Test
    fun `an explicit sign out ends the session without asking`() = runTest {
        server.enqueue(MockResponse.Builder().code(200).build())

        signOut()

        assertEquals("/api/logout", server.takeRequest().target)
    }

    private class InMemoryStore : SessionStore {
        private var cookie: Cookie? = null
        override fun save(cookie: Cookie) {
            this.cookie = cookie
        }

        override fun load(): Cookie? = cookie

        override fun clear() {
            cookie = null
        }
    }
}
