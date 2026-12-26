package top.pietrasik.portcullis

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.Cookie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import top.pietrasik.portcullis.core.auth.KeystoreSessionStore
import top.pietrasik.portcullis.core.auth.SessionCipher
import top.pietrasik.portcullis.core.auth.SessionLockedException
import top.pietrasik.portcullis.core.auth.StoredSession

// The vault is the part of :core-auth that cannot be tested off-device: AndroidKeyStore only
// exists on a phone, and a user-auth key only decrypts after an authentication event.
//
// It runs against a vault of its own, named below. It has to: every case here destroys what it
// writes, and `clear` deletes the key with it — a Keystore key does not come back, so a test
// sharing the app's vault would sign the phone out and leave no way to sign back in.
@RunWith(AndroidJUnit4::class)
class SessionVaultDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun cookie(expiresAt: Long = -1L) = Cookie.Builder()
        .name("authelia_session").value("test-value")
        .domain("pietrasik.top").path("/").secure().httpOnly().expiresAt(expiresAt).build()

    private fun store(requireUnlock: Boolean = false) =
        KeystoreSessionStore(context, requireUnlock = requireUnlock, name = VAULT).also { it.clear() }

    @Test
    fun anEmptyVaultIsAbsent() {
        assertEquals(StoredSession.Absent, store().read())
    }

    @Test
    fun aCookieRoundTripsThroughTheKeystore() {
        val vault = store()
        vault.save(cookie())

        assertEquals(StoredSession.Ready(cookie()), vault.read())
        vault.clear()
    }

    @Test
    fun theBlobIsNotThePlaintextCookie() {
        val vault = store()
        vault.save(cookie())

        val file = vault.blobFile
        assertTrue(file.exists())
        assertTrue(!file.readBytes().toString(Charsets.ISO_8859_1).contains("test-value"))
        vault.clear()
    }

    @Test
    fun aCorruptBlobIsUnusableRatherACrash() {
        val vault = store()
        vault.blobFile.writeBytes(ByteArray(64) { it.toByte() })

        assertEquals(StoredSession.Unusable, vault.read())
        vault.clear()
    }

    // Short enough that open() refuses it outright rather than failing to authenticate it.
    @Test
    fun aTruncatedBlobIsUnusableRatherACrash() {
        val vault = store()
        listOf(0, SessionCipher.MIN_BLOB_BYTES - 1).forEach { size ->
            vault.blobFile.writeBytes(ByteArray(size))

            assertEquals(StoredSession.Unusable, vault.read())
        }
        vault.clear()
    }

    @Test
    fun anExpiredCookieIsDropped() {
        val vault = store()
        vault.save(cookie(expiresAt = System.currentTimeMillis() - 60_000))

        assertEquals(StoredSession.Absent, vault.read())
        vault.clear()
    }

    // Refusal cannot be asserted from a test: whether the window is open depends on when the user
    // last authenticated, so an assertion either way is a coin flip. What must hold regardless is
    // that the vault only ever hands back the cookie it was given.
    @Test
    fun aUserAuthVaultNeverInventsASession() {
        val vault = store(requireUnlock = true)
        try {
            vault.save(cookie())
        } catch (_: SessionLockedException) {
            // Window shut, which is a legitimate outcome and not a failure.
        }

        val state = vault.read()
        if (state is StoredSession.Ready) {
            assertEquals(cookie(), state.cookie)
        }
        vault.clear()
    }

    private companion object {
        /** A vault of the test's own, so none of the above reaches the one the phone is signed in with. */
        const val VAULT = "androidTest"
    }
}
