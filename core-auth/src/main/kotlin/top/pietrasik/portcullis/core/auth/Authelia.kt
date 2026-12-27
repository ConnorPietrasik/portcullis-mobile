package top.pietrasik.portcullis.core.auth

import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

private val JSON = "application/json; charset=utf-8".toMediaType()
private val EMPTY = ByteArray(0).toRequestBody(JSON)

/** How far a sign-in got. */
enum class Level {
    Anonymous,
    OneFactor,
    TwoFactor,
    ;

    companion object {
        fun from(value: Int): Level = entries.firstOrNull { it.ordinal == value } ?: Anonymous
    }
}

data class AuthState(val level: Level, val username: String) {
    val signedIn: Boolean get() = level == Level.TwoFactor
}

/**
 * Why a factor was not accepted.
 *
 * [RateLimited] is the only one the server recovers from on its own; the others need the user to
 * try again. A wrong TOTP and an unauthenticated caller are both 403, so the code alone cannot
 * tell them apart — the caller is expected to already hold a level 1 session here.
 */
enum class Refusal {
    BadCredentials,
    BadCode,
    RateLimited,
    Server,
    Unreachable,
}

sealed interface LoginStep {
    data class NeedsSecondFactor(val username: String) : LoginStep
    data object Authenticated : LoginStep
    data class Failed(val refusal: Refusal, val retryAfterSeconds: Long? = null) : LoginStep
}

/**
 * Authelia's portal API.
 *
 * Both factor calls are required: the password alone leaves the session at level 1, which
 * Traefik's `two_factor` policy rejects.
 *
 * The client's cookie jar is the session, so it has to be shared with every other client the app
 * builds — see [SessionCookieJar].
 */
class Authelia(
    private val portal: HttpUrl,
    private val http: OkHttpClient,
) {

    /** The level of whatever session the cookie jar holds. A 200 alone does not mean signed in. */
    fun state(): AuthState {
        val data = when (val reply = send(api("state").get().build())) {
            is Reply.Ok -> reply.body.optJSONObject("data")
            is Reply.Rejected, is Reply.Down -> null
        } ?: return AuthState(Level.Anonymous, "")

        return AuthState(
            level = Level.from(data.optInt("authentication_level")),
            username = data.optString("username"),
        )
    }

    /**
     * Whether the portal still holds this session, or null when it could not be asked. Only a
     * definite answer is evidence: a portal that did not reply has said nothing about the session.
     */
    fun sessionLive(): Boolean? {
        val data = (send(api("state").get().build()) as? Reply.Ok)
            ?.body?.optJSONObject("data") ?: return null
        return Level.from(data.optInt("authentication_level")) == Level.TwoFactor
    }

    fun firstFactor(username: String, password: String, keepMeLoggedIn: Boolean): LoginStep {
        val body = JSONObject()
            .put("username", username)
            .put("password", password)
            .put("targetURL", "")
            .put("keepMeLoggedIn", keepMeLoggedIn)

        val reply = send(api("firstfactor").post(body.toString().toRequestBody(JSON)).build())
        if (reply is Reply.Rejected) return reply.refusal()
        if (reply is Reply.Down) return LoginStep.Failed(Refusal.Unreachable)

        // A 200 says the password was right, not how far that got us: an account without a second
        // factor is already at level 2. Read the level once; each state() costs a request.
        val state = state()
        return if (state.signedIn) {
            LoginStep.Authenticated
        } else {
            LoginStep.NeedsSecondFactor(state.username)
        }
    }

    fun secondFactorTotp(token: String): LoginStep {
        val body = JSONObject().put("token", token).toString().toRequestBody(JSON)
        val reply = send(api("secondfactor/totp").post(body).build())
        if (reply is Reply.Rejected) return reply.refusal()
        if (reply is Reply.Down) return LoginStep.Failed(Refusal.Unreachable)
        return if (state().signedIn) LoginStep.Authenticated else LoginStep.Failed(Refusal.Server)
    }

    /** Ends the session server-side. The cookie is already dead once this returns. */
    fun logout() {
        send(api("logout").post(EMPTY).build())
    }

    /**
     * Every request carries `X-Requested-With`, which is what turns the portal's redirect into the
     * 401 these methods act on.
     */
    private fun api(path: String): Request.Builder = Request.Builder()
        .url(requireNotNull(portal.resolve("/api/$path")) { "portal must be absolute: $portal" })
        .header("X-Requested-With", "XMLHttpRequest")

    private sealed interface Reply {
        data class Ok(val body: JSONObject) : Reply
        data class Rejected(val code: Int, val retryAfterSeconds: Long?) : Reply
        data class Down(val cause: IOException) : Reply
    }

    private fun send(request: Request): Reply = try {
        http.newCall(request).execute().use { response ->
            val text = response.body.string()
            if (response.isSuccessful) {
                Reply.Ok(JSONObject(text))
            } else {
                Reply.Rejected(response.code, response.header("Retry-After")?.toLongOrNull())
            }
        }
    } catch (io: IOException) {
        Reply.Down(io)
    } catch (bad: JSONException) {
        // A successful answer that is not JSON is no answer at all.
        Reply.Down(IOException("portal answered non-JSON", bad))
    }

    private fun Reply.refusal(): LoginStep.Failed = when (this) {
        is Reply.Rejected -> when (code) {
            401 -> LoginStep.Failed(Refusal.BadCredentials)
            403 -> LoginStep.Failed(Refusal.BadCode)
            429 -> LoginStep.Failed(Refusal.RateLimited, retryAfterSeconds)
            else -> LoginStep.Failed(Refusal.Server)
        }
        is Reply.Down -> LoginStep.Failed(Refusal.Unreachable)
        is Reply.Ok -> error("not a rejection")
    }
}
