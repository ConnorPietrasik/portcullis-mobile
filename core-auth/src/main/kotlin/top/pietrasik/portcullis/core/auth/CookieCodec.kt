package top.pietrasik.portcullis.core.auth

import okhttp3.Cookie
import java.net.URLDecoder
import java.net.URLEncoder

private const val FIELD = '\t'

/**
 * The session cookie as one line of `name=value` pairs.
 *
 * Cookie field values are percent-encoded, so a value containing the separator or a newline
 * survives a round trip and a malformed line is rejected rather than half-parsed.
 */
internal object CookieCodec {

    fun encode(cookie: Cookie): String = listOf(
        "name" to cookie.name,
        "value" to cookie.value,
        "domain" to cookie.domain,
        "hostOnly" to cookie.hostOnly.toString(),
        "path" to cookie.path,
        "expiresAt" to cookie.expiresAt.toString(),
        "secure" to cookie.secure.toString(),
        "httpOnly" to cookie.httpOnly.toString(),
        "sameSite" to (cookie.sameSite ?: ""),
    ).joinToString(FIELD.toString()) { (key, value) -> "$key=${escape(value)}" }

    fun decode(line: String): Cookie? {
        val fields = line.split(FIELD).associate { pair ->
            pair.substringBefore('=') to unescape(pair.substringAfter('=', ""))
        }.toMutableMap()

        val name = fields.remove("name")?.takeIf { it.isNotEmpty() } ?: return null
        val value = fields.remove("value") ?: return null
        val domain = fields.remove("domain")?.takeIf { it.isNotEmpty() }
        val hostOnly = fields.remove("hostOnly")?.toBoolean() ?: false
        val path = fields.remove("path")?.takeIf { it.isNotEmpty() } ?: "/"
        val expiresAt = fields.remove("expiresAt")?.toLongOrNull() ?: -1L
        val secure = fields.remove("secure")?.toBoolean() ?: false
        val httpOnly = fields.remove("httpOnly")?.toBoolean() ?: false
        val sameSite = fields.remove("sameSite")?.takeIf { it.isNotEmpty() }

        if (fields.isNotEmpty() || domain == null) return null

        return Cookie.Builder()
            .name(name)
            .value(value)
            .also { builder ->
                if (hostOnly) builder.hostOnlyDomain(domain) else builder.domain(domain)
            }
            .path(path)
            .expiresAt(expiresAt)
            .apply { if (secure) secure() }
            .apply { if (httpOnly) httpOnly() }
            .apply { sameSite?.let { sameSite(it) } }
            .build()
    }

    private fun escape(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun unescape(value: String): String = URLDecoder.decode(value, "UTF-8")
}
