package top.pietrasik.portcullis

import android.app.Application
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import top.pietrasik.portcullis.core.auth.Authelia
import top.pietrasik.portcullis.core.auth.KeystoreSessionStore
import top.pietrasik.portcullis.core.auth.SessionCookieJar
import top.pietrasik.portcullis.core.auth.SessionUnlock
import top.pietrasik.portcullis.core.auth.UnlockAvailability
import top.pietrasik.portcullis.core.network.ApiClient
import top.pietrasik.portcullis.core.network.LanOverride
import top.pietrasik.portcullis.feature.panel.PanelApi

/**
 * The composition root, and the only place that knows which products the app serves.
 *
 * One [OkHttpClient] serves every service: the LAN DNS override and the session cookie jar both
 * live on it, and the session *is* the cookie that jar holds, so a second client would be a
 * second, separately unauthenticated identity.
 */
class PortcullisApp : Application() {

    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this).also { it.lan.start() }
    }
}

class AppGraph(context: Context) {

    // A device with no screen lock can never satisfy a gated key, so the session is stored
    // ungated there rather than not at all. DEV_UNLOCK ungates it on purpose: a prompt nobody is
    // watching for has no one to answer it.
    private val gated = !BuildConfig.DEV_UNLOCK &&
        SessionUnlock.availability(context) == UnlockAvailability.Available

    val vault = KeystoreSessionStore(context, requireUnlock = gated)
    val cookies = SessionCookieJar(vault)
    val lan = LanOverride(context, DOMAIN, BuildConfig.LAN_SERVER_IP)

    val http: OkHttpClient = OkHttpClient.Builder()
        .dns(lan.dns)
        .cookieJar(cookies)
        .build()

    val authelia = Authelia(PORTAL, http)
    val api = ApiClient(http)
    val panel = PanelApi(api, PANEL_API)

    /**
     * Ends the session here and at the portal. The portal being unreachable is an ordinary
     * outcome: the local session goes either way.
     */
    suspend fun signOut() = withContext(Dispatchers.IO) {
        try {
            authelia.logout()
        } catch (_: Exception) {
            // Nothing to recover: the cookie is gone from the device regardless.
        }
        vault.clear()
    }

    companion object {
        /** Every routed hostname ends in this, which is the only thing the override matches on. */
        const val DOMAIN = "pietrasik.top"

        /** Authelia's portal, at the host Traefik routes to it. */
        val PORTAL = "https://auth.$DOMAIN".toHttpUrl()

        /** The panel's API. Host-only bind behind the edge, so the same suffix rule reaches it. */
        val PANEL_API = "https://panel.$DOMAIN/api/".toHttpUrl()
    }
}