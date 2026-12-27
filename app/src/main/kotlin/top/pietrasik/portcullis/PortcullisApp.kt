package top.pietrasik.portcullis

import android.app.Application
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dagger.Module
import dagger.Provides
import coil3.ImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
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
import top.pietrasik.portcullis.core.network.NetworkMetering
import top.pietrasik.portcullis.core.network.XhrHint
import top.pietrasik.portcullis.core.ui.Folds
import top.pietrasik.portcullis.core.ui.PollCadences
import top.pietrasik.portcullis.feature.panel.PageLimit
import top.pietrasik.portcullis.feature.panel.PanelApi
import top.pietrasik.portcullis.feature.servitor.Bodies
import top.pietrasik.portcullis.feature.servitor.FramesPref
import top.pietrasik.portcullis.feature.servitor.Downloads
import top.pietrasik.portcullis.feature.servitor.Uploads
import top.pietrasik.portcullis.feature.servitor.SeenOutbox
import top.pietrasik.portcullis.feature.servitor.Sends
import top.pietrasik.portcullis.feature.servitor.ServitorApi
import top.pietrasik.portcullis.feature.servitor.ThumbFetcher
import javax.inject.Inject
import javax.inject.Singleton

/** The Application, and the only thing that starts the callbacks running for the life of the process. */
@HiltAndroidApp
class PortcullisApp : Application() {

    @Inject
    lateinit var lan: LanOverride

    @Inject
    lateinit var metering: NetworkMetering

    override fun onCreate() {
        super.onCreate()
        lan.start()
        metering.start() // At process start, before any screen reads the conservative default.
    }
}

/**
 * Every binding, and the only place that names a product or its host.
 *
 * These are `@Provides` rather than `@Inject constructor` because the arguments worth deciding are
 * policy — which host an API talks to, whether the vault's key asks for a biometric.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    // A device with no screen lock can never satisfy a gated key, so the session is stored
    // ungated there rather than not at all. DEV_UNLOCK ungates it on purpose: a prompt nobody is
    // watching for has no one to answer it.
    @Provides
    @Singleton
    fun sessionStore(@ApplicationContext context: Context): KeystoreSessionStore =
        KeystoreSessionStore(
            context,
            requireUnlock = !BuildConfig.DEV_UNLOCK &&
                SessionUnlock.availability(context) == UnlockAvailability.Available,
        )

    @Provides
    @Singleton
    fun sessionCookies(vault: KeystoreSessionStore): SessionCookieJar = SessionCookieJar(vault)

    @Provides
    @Singleton
    fun folds(@ApplicationContext context: Context): Folds = Folds(context)

    @Provides
    @Singleton
    fun pageLimit(@ApplicationContext context: Context): PageLimit = PageLimit(context)

    @Provides
    @Singleton
    fun bodies(@ApplicationContext context: Context): Bodies = Bodies(context)

    @Provides
    @Singleton
    fun frames(@ApplicationContext context: Context): FramesPref = FramesPref(context)

    @Provides
    @Singleton
    fun pollCadences(@ApplicationContext context: Context, metering: NetworkMetering): PollCadences =
        PollCadences(context, metering)

    @Provides
    @Singleton
    fun lan(@ApplicationContext context: Context): LanOverride =
        LanOverride(context, DOMAIN, BuildConfig.LAN_SERVER_IP)

    @Provides
    @Singleton
    fun networkMetering(@ApplicationContext context: Context): NetworkMetering =
        NetworkMetering(context)

    /**
     * One client for every service: the DNS override, the cookie jar and the XHR hint all live on
     * it, and the session *is* the cookie that jar holds, so a second client would be a second,
     * separately unauthenticated identity.
     */
    @Provides
    @Singleton
    fun httpClient(lan: LanOverride, cookies: SessionCookieJar): OkHttpClient =
        OkHttpClient.Builder()
            .dns(lan.dns)
            .cookieJar(cookies)
            .addInterceptor(XhrHint)
            .build()

    @Provides
    @Singleton
    fun authelia(http: OkHttpClient): Authelia = Authelia(PORTAL, http)

    @Provides
    @Singleton
    fun api(http: OkHttpClient): ApiClient = ApiClient(http)

    @Provides
    @Singleton
    fun thumbs(http: OkHttpClient): ThumbFetcher = ThumbFetcher(http, SERVITOR_API)

    // Coil over the one client. Thumbs sit ahead of OkHttp and revalidate by ETag.
    @Provides
    @Singleton
    fun imageLoader(http: OkHttpClient, @ApplicationContext context: Context, thumbs: ThumbFetcher): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(thumbs.keyer)
                add(thumbs)
                add(OkHttpNetworkFetcherFactory(callFactory = { http }))
            }
            .build()

    @OptIn(UnstableApi::class)
    @Provides
    @Singleton
    fun mediaSources(http: OkHttpClient): MediaSource.Factory =
        ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(http))

    @Provides
    @Singleton
    fun panel(api: ApiClient): PanelApi = PanelApi(api, PANEL_API)

    @Provides
    @Singleton
    fun servitor(api: ApiClient, thumbs: ThumbFetcher): ServitorApi = ServitorApi(api, SERVITOR_API, thumbs)

    @Provides
    @Singleton
    fun seenOutbox(): SeenOutbox = SeenOutbox()

    @Provides
    @Singleton
    fun downloads(): Downloads = Downloads()

    @Provides
    @Singleton
    fun uploads(): Uploads = Uploads()

    @Provides
    @Singleton
    fun sends(): Sends = Sends()

    /** Every routed hostname ends in this, which is the only thing the override matches on. */
    const val DOMAIN = "pietrasik.top"

    /** Authelia's portal, at the host Traefik routes to it. */
    val PORTAL = "https://auth.$DOMAIN".toHttpUrl()

    /** The panel's API. Host-only bind behind the edge, so the same suffix rule reaches it. */
    val PANEL_API = "https://panel.$DOMAIN/api/".toHttpUrl()

    /**
     * Servitor's API. The route rewrites no path, so unlike [PANEL_API] the base carries no `/api/`
     * and each path states the version itself.
     */
    val SERVITOR_API = "https://servitor.$DOMAIN".toHttpUrl()
}

/**
 * Ends the session here and at the portal. The portal being unreachable is an ordinary outcome:
 * the local session goes either way.
 */
@Singleton
class SignOut @Inject constructor(
    private val authelia: Authelia,
    private val cookies: SessionCookieJar,
) {

    /** Ends the session whatever the portal makes of it. For when the user asks by name. */
    suspend operator fun invoke() = withContext(Dispatchers.IO) { end() }

    /**
     * Ends the session only once the portal has confirmed it is gone. A 401 from one endpoint is
     * not proof on its own, and signing out costs a password and a code, so a refusal the portal
     * will not corroborate leaves the session standing — including one it could not be asked about,
     * which is no more evidence than the refusal that prompted it. The user can still sign out.
     *
     * @return true when the session was ended.
     */
    suspend fun ifGone(): Boolean = withContext(Dispatchers.IO) {
        // Only a definite "gone" acts: a live session, or one the portal would not answer for.
        if (authelia.sessionLive() != false) return@withContext false
        end()
        true
    }

    private fun end() {
        try {
            authelia.logout()
        } catch (_: Exception) {
            // Nothing to recover: the cookie is gone from the device regardless.
        }
        // The jar's own forget(), not the vault's clear(): the session in memory has to go with
        // the copy at rest, or the client keeps sending a cookie that signed out.
        cookies.forget()
    }
}
