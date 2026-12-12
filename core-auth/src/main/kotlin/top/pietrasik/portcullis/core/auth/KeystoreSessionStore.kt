package top.pietrasik.portcullis.core.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import okhttp3.Cookie
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** The session key needs an authentication before it can be used. Prompt, then try again. */
class SessionLockedException : Exception("the session key needs an authentication")

/** What the vault holds, and what the caller has to do about it. */
sealed interface StoredSession {
    /** Nothing stored: sign in from scratch. */
    data object Absent : StoredSession

    /** Stored but encrypted under a key that needs the user: prompt, then read again. */
    data object Locked : StoredSession

    /** The cookie, ready to use. */
    data class Ready(val cookie: Cookie) : StoredSession

    /** Stored but undecryptable — a restore, or an enrollment change. Sign in again. */
    data object Unusable : StoredSession
}

/**
 * The session cookie, encrypted with a non-exportable AndroidKeyStore key.
 *
 * The blob lives in [Context.getNoBackupFilesDir] because a Keystore key does not survive a
 * restore: a blob copied to another phone is undecryptable, and [StoredSession.Unusable] is the
 * honest answer rather than a crash.
 *
 * [requireUnlock] binds the key to a biometric or device-credential check, so the stored session
 * cannot be read without one. Without it, anything running as the app can read the cookie — which
 * is the tradeoff to make deliberately, not by default.
 */
class KeystoreSessionStore(
    context: Context,
    private val requireUnlock: Boolean = true,
    private val unlockValiditySeconds: Int = UNLOCK_VALIDITY_SECONDS,
) : SessionStore {

    private val blob: File = File(context.noBackupFilesDir, BLOB)

    // A key's authorizations cannot be changed once it exists, so the two modes cannot share an
    // alias: whichever ran first would decide for the other.
    private val alias: String = if (requireUnlock) ALIAS_UNLOCKED else ALIAS_PLAIN
    override fun save(cookie: Cookie) {
        val sealed = try {
            cipher().seal(CookieCodec.encode(cookie).toByteArray())
        } catch (_: UserNotAuthenticatedException) {
            throw SessionLockedException()
        }
        blob.writeBytes(sealed)
    }

    override fun load(): Cookie? = (read() as? StoredSession.Ready)?.cookie

    /**
     * Drops the session, key and all: a key made under a different [requireUnlock] would otherwise
     * outlive the setting that asked for it.
     */
    override fun clear() {
        blob.delete()
        val keystore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        ALIASES.filter(keystore::containsAlias).forEach(keystore::deleteEntry)
    }

    fun read(): StoredSession {
        if (!blob.exists()) return StoredSession.Absent

        val plain = try {
            cipher().open(blob.readBytes())
        } catch (_: UserNotAuthenticatedException) {
            return StoredSession.Locked
        } catch (_: GeneralSecurityException) {
            return StoredSession.Unusable
        }

        val cookie = CookieCodec.decode(String(plain)) ?: return StoredSession.Unusable
        // OkHttp reports expiry in milliseconds, and a negative value means "session cookie".
        if (cookie.expiresAt in 0 until System.currentTimeMillis()) {
            clear()
            return StoredSession.Absent
        }
        return StoredSession.Ready(cookie)
    }

    private fun cipher(): SessionCipher = SessionCipher(key())

    private fun key(): SecretKey {
        val keystore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keystore.getKey(alias, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .apply {
                    if (requireUnlock) {
                        // setUserAuthenticationParameters alone does not require anything: without
                        // this flag the key is usable by anyone who can reach the app.
                        setUserAuthenticationRequired(true)
                        // A device credential is allowed alongside biometrics, so a sore thumb does
                        // not strand the user outside their own app.
                        setUserAuthenticationParameters(
                            unlockValiditySeconds,
                            KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                        )
                        setInvalidatedByBiometricEnrollment(true)
                        setUnlockedDeviceRequired(true)
                    }
                }
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS_UNLOCKED = "auth_session_unlocked"
        const val ALIAS_PLAIN = "auth_session"
        val ALIASES = listOf(ALIAS_UNLOCKED, ALIAS_PLAIN)
        const val BLOB = "session.blob"

        /**
         * Measured from the last authentication, so one prompt covers the following five minutes.
         * Longer means a phone picked up while unlocked stays readable for longer.
         */
        const val UNLOCK_VALIDITY_SECONDS = 300
    }
}
