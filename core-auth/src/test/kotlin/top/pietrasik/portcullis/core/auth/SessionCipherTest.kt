package top.pietrasik.portcullis.core.auth

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class SessionCipherTest {

    private fun key(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private val cipher = SessionCipher(key())

    @Test
    fun `a blob round trips`() {
        val plain = "authelia_session=abc123".toByteArray()
        assertEquals(plain.toList(), cipher.open(cipher.seal(plain)).toList())
    }

    // Every seal must differ, or a repeated cookie is linkable.
    @Test
    fun `sealing twice does not repeat the IV`() {
        val plain = "same".toByteArray()
        assertFalse(cipher.seal(plain).contentEquals(cipher.seal(plain)))
    }

    @Test
    fun `a flipped ciphertext byte is rejected`() {
        val blob = cipher.seal("secret".toByteArray())
        blob[blob.size - 1] = (blob[blob.size - 1].toInt() xor 1).toByte()

        assertThrows(Exception::class.java) { cipher.open(blob) }
    }

    @Test
    fun `a truncated blob is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { cipher.open(ByteArray(4)) }
    }
}

class CookieCodecTest {

    private val url = "https://panel.pietrasik.top/".toHttpUrl()

    private fun cookie(
        name: String = "authelia_session",
        value: String = "abc",
        domain: String? = "pietrasik.top",
        hostOnly: Boolean = false,
        expiresAt: Long = -1L,
        secure: Boolean = true,
        httpOnly: Boolean = true,
        sameSite: String? = "Lax",
    ): Cookie = Cookie.Builder()
        .name(name)
        .value(value)
        .apply { if (hostOnly) hostOnlyDomain(domain!!) else domain(domain!!) }
        .path("/")
        .expiresAt(expiresAt)
        .apply { if (secure) secure() }
        .apply { if (httpOnly) httpOnly() }
        .apply { sameSite?.let { sameSite(it) } }
        .build()

    @Test
    fun `a cookie survives a round trip`() {
        val original = cookie(expiresAt = 1_900_000_000L)
        assertEquals(original, CookieCodec.decode(CookieCodec.encode(original)))
    }

    // A session cookie has no expiry; -1 has to survive as "no expiry" rather than become a date.
    @Test
    fun `a session cookie with no expiry round trips`() {
        assertEquals(cookie(), CookieCodec.decode(CookieCodec.encode(cookie(expiresAt = -1L))))
    }

    @Test
    fun `a value containing the separator and newlines survives`() {
        val tricky = cookie(value = "a\tb\nc=d; e=f %20 plus+space")
        assertEquals(tricky, CookieCodec.decode(CookieCodec.encode(tricky)))
    }

    @Test
    fun `a host-only cookie matches its own host and no other`() {
        val original = cookie(domain = "panel.pietrasik.top", hostOnly = true)
        val decoded = CookieCodec.decode(CookieCodec.encode(original))

        assertEquals(true, decoded?.hostOnly)
        assertEquals(true, decoded!!.matches(url))
        assertEquals(false, decoded.matches("https://servitor.pietrasik.top/".toHttpUrl()))
    }

    @Test
    fun `a line with no name is rejected`() {
        assertEquals(null, CookieCodec.decode("value=abc\tdomain=pietrasik.top"))
    }

    @Test
    fun `a line with an unknown field is rejected`() {
        assertEquals(null, CookieCodec.decode("name=a\tvalue=b\tdomain=pietrasik.top\tsneaky=1"))
    }

    @Test
    fun `a host-only cookie with no domain is rejected`() {
        assertEquals(null, CookieCodec.decode("name=a\tvalue=b\thostOnly=false"))
    }
}
