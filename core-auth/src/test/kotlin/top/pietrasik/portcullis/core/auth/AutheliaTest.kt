package top.pietrasik.portcullis.core.auth

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.junit5.StartStop
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

// The shapes here are the ones the live portal answers with; the 401/403 pair in particular is
// what Authelia returns for a wrong password and a wrong TOTP.
class AutheliaTest {

    @StartStop
    private val server = MockWebServer()

    private lateinit var client: Authelia

    @BeforeEach
    fun setUp() {
        val http = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).build()
        client = Authelia(server.url("/"), http)
    }

    @Test
    fun `state reports the level and username`() {
        server.enqueue(
            json(
                200,
                """{"status":"OK","data":{"username":"p","authentication_level":2,""" +
                    """"factor_knowledge":false,"default_redirection_url":"https://pietrasik.top"}}""",
            ),
        )

        val state = client.state()
        assertEquals(Level.TwoFactor, state.level)
        assertEquals("p", state.username)
        assertEquals(true, state.signedIn)
    }

    // A 200 from /api/state with level 0 is what an anonymous caller gets, so the level is the
    // only thing that means anything.
    @Test
    fun `an anonymous 200 is not a session`() {
        server.enqueue(json(200, """{"status":"OK","data":{"username":"","authentication_level":0}}"""))

        assertEquals(Level.Anonymous, client.state().level)
    }

    @Test
    fun `first factor sends the body the portal expects`() {
        server.enqueue(json(200, """{"status":"OK","data":null}"""))
        server.enqueue(json(200, """{"status":"OK","data":{"username":"p","authentication_level":1}}"""))

        client.firstFactor("p", "hunter2", keepMeLoggedIn = true)

        val request = server.takeRequest()
        assertEquals("/api/firstfactor", request.target)
        assertEquals("XMLHttpRequest", request.headers["X-Requested-With"])
        val body = org.json.JSONObject(request.body!!.utf8())
        assertEquals("p", body.getString("username"))
        assertEquals("hunter2", body.getString("password"))
        assertEquals(true, body.getBoolean("keepMeLoggedIn"))
        assertEquals("", body.getString("targetURL"))
    }

    // The password alone leaves the session at level 1, which Traefik's two_factor policy rejects.
    @Test
    fun `a password alone stops at the second factor`() {
        server.enqueue(json(200, """{"status":"OK","data":null}"""))
        server.enqueue(json(200, """{"status":"OK","data":{"username":"p","authentication_level":1}}"""))

        val step = client.firstFactor("p", "hunter2", keepMeLoggedIn = false)
        assertEquals(LoginStep.NeedsSecondFactor("p"), step)
    }

    @Test
    fun `an account with no second factor is already authenticated`() {
        server.enqueue(json(200, """{"status":"OK","data":null}"""))
        server.enqueue(json(200, """{"status":"OK","data":{"username":"p","authentication_level":2}}"""))

        assertEquals(LoginStep.Authenticated, client.firstFactor("p", "hunter2", false))
    }

    @Test
    fun `a wrong password is a refusal, not an exception`() {
        server.enqueue(json(401, """{"status":"KO","message":"Authentication failed. Check your credentials."}"""))

        assertEquals(Refusal.BadCredentials, (client.firstFactor("p", "bad", false) as LoginStep.Failed).refusal)
    }

    @Test
    fun `a wrong totp is a refusal`() {
        server.enqueue(json(403, """{"status":"KO","message":"Invalid TOTP token"}"""))

        assertEquals(Refusal.BadCode, (client.secondFactorTotp("000000") as LoginStep.Failed).refusal)
    }

    @Test
    fun `the totp body carries the token`() {
        server.enqueue(json(403, """{"status":"KO"}"""))

        client.secondFactorTotp("123456")

        assertEquals("123456", org.json.JSONObject(server.takeRequest().body!!.utf8()).getString("token"))
    }

    @Test
    fun `a successful totp authenticates`() {
        server.enqueue(json(200, """{"status":"OK","data":null}"""))
        server.enqueue(json(200, """{"status":"OK","data":{"username":"p","authentication_level":2}}"""))

        assertEquals(LoginStep.Authenticated, client.secondFactorTotp("123456"))
    }

    @Test
    fun `rate limiting keeps its retry window`() {
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "30").build())

        val step = client.firstFactor("p", "hunter2", false) as LoginStep.Failed
        assertEquals(Refusal.RateLimited, step.refusal)
        assertEquals(30L, step.retryAfterSeconds)
    }

    // The container reaches the server by a pinned /etc/hosts entry; nothing listens here.
    @Test
    fun `a closed port is unreachable rather than a server error`() {
        val offline = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).build()
        val nowhere = Authelia("http://127.0.0.1:1/".toHttpUrl(), offline)

        val step = nowhere.firstFactor("p", "x", keepMeLoggedIn = false)
        assertEquals(Refusal.Unreachable, (step as LoginStep.Failed).refusal)
    }

    @Test
    fun `logout posts and does not care about the answer`() {
        server.enqueue(json(200, """{"status":"OK","data":null}"""))
        client.logout()
        assertEquals("/api/logout", server.takeRequest().target)
    }

    // The 401 that signs a user out is one endpoint's opinion; only the portal's own answer is
    // evidence, and an unanswered question must not be read as a verdict.
    @Test
    fun `a live session is confirmed by the portal`() {
        server.enqueue(json(200, """{"status":"OK","data":{"username":"p","authentication_level":2}}"""))

        assertEquals(true, client.sessionLive())
    }

    @Test
    fun `an anonymous portal refutes the session`() {
        server.enqueue(json(200, """{"status":"OK","data":{"username":"","authentication_level":0}}"""))

        assertEquals(false, client.sessionLive())
    }

    @Test
    fun `a portal that does not answer says nothing about the session`() {
        server.enqueue(MockResponse.Builder().code(500).build())

        assertEquals(null, client.sessionLive())
    }

    @Test
    fun `a non-JSON answer says nothing about the session`() {
        server.enqueue(json(200, "<html>not the portal</html>"))

        assertEquals(null, client.sessionLive())
    }

    private fun json(code: Int, body: String) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
}
