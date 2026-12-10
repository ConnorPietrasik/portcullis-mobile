package top.pietrasik.portcullis.core.auth

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/** Where the session cookie is kept between launches. */
interface SessionStore {
    fun save(cookie: Cookie)
    fun load(): Cookie?
    fun clear()
}

/** [SessionStore] with no persistence, for tests and for "do not remember me". */
class InMemorySessionStore : SessionStore {
    private var cookie: Cookie? = null
    override fun save(cookie: Cookie) { this.cookie = cookie }
    override fun load(): Cookie? = cookie
    override fun clear() { cookie = null }
}

/**
 * Keeps the `authelia_session` cookie alive across launches.
 *
 * OkHttp's own jar is per-client and in-memory, and the session has to outlive the process — that
 * is the whole point of `keepMeLoggedIn`. The cookie is stored in its [SessionStore] and re-sent
 * to any host it matches, so one login covers every service behind the proxy.
 *
 * The session is decrypted once and then served from memory. Reading it back is a Keystore round
 * trip guarded by an authentication window, so re-reading per request would tie every call to how
 * recently the user last authenticated.
 */
class SessionCookieJar(private val store: SessionStore) : CookieJar {

    @Volatile private var session: Cookie? = null

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val cookie = session ?: store.load()?.also { session = it }
        return cookie?.takeIf { it.matches(url) }?.let(::listOf) ?: emptyList()
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        cookies.firstOrNull { it.name == SESSION_COOKIE }?.let {
            store.save(it)
            session = it
        }
    }

    /** Drops the stored session without contacting the server. */
    fun forget() {
        store.clear()
        session = null
    }

    private companion object {
        const val SESSION_COOKIE = "authelia_session"
    }
}