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

    /**
     * What the store threw on the last save, or null when the copy at rest is the session in
     * memory.
     *
     * OkHttp saves from inside the request that carried the cookie, so a refusal is a value rather
     * than a throw: the session in memory is valid, and only the copy at rest is stale.
     */
    @Volatile var persistFailure: Exception? = null
        private set

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val cookie = session ?: store.load()?.also { session = it }
        return cookie?.takeIf { it.matches(url) }?.let(::listOf) ?: emptyList()
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        cookies.firstOrNull { it.name == SESSION_COOKIE }?.let {
            session = it
            try {
                store.save(it)
                persistFailure = null
            } catch (e: Exception) {
                persistFailure = e
            }
        }
    }

    /** Drops the stored session without contacting the server. */
    fun forget() {
        store.clear()
        session = null
        persistFailure = null
    }

    private companion object {
        const val SESSION_COOKIE = "authelia_session"
    }
}
