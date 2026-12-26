package top.pietrasik.portcullis.core.auth

import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM over the session cookie, blob = IV ‖ ciphertext.
 *
 * The key is supplied by the caller so this stays testable off-device; on Android it is an
 * AndroidKeyStore key that cannot be exported.
 *
 * The IV is never supplied on encrypt: AndroidKeyStore rejects a caller-provided one. Leaving it to
 * the provider gives a random IV on both platforms, and [Cipher.getIV] hands it back to prefix.
 */
class SessionCipher(private val key: SecretKey) {

    fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key)
        }
        val iv = requireNotNull(cipher.iv) { "provider did not choose an IV" }
        return iv + cipher.doFinal(plain)
    }

    fun open(blob: ByteArray): ByteArray {
        require(blob.size >= MIN_BLOB_BYTES) { "blob is too short to hold an IV" }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
        }
        return cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        /** Shortest blob [open] accepts, for a caller holding a blob read off disk. */
        const val MIN_BLOB_BYTES = IV_BYTES + 1
    }
}
