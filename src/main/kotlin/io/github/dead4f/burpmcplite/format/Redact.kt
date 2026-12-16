package io.github.dead4f.burpmcplite.format

/**
 * Header-value redaction. Default-redact a small set of auth/secret-bearing
 * header values to `<redacted Nc>` so the model can still see "auth is
 * present" without burning tokens on the bytes.
 *
 * `Cookie` preserves cookie names and redacts only non-empty values
 * (`name=<redacted Nc>`). `Set-Cookie` preserves the cookie name and all
 * attributes (`Path`, `Domain`, `HttpOnly`, `Secure`, `SameSite`, ...) while
 * redacting only non-empty values.
 */
object Redact {
    val DEFAULT_REDACT_NAMES: Set<String> = setOf(
        "authorization",
        "proxy-authorization",
        "cookie",
        "set-cookie",
        "x-api-key",
        "x-auth-token",
        "x-csrf-token",
        "x-access-token",
    )

    fun redactValue(name: String, value: String): String {
        val lname = name.lowercase()
        if (lname !in DEFAULT_REDACT_NAMES) return value
        if (value.isEmpty()) return "<redacted>"
        return when (lname) {
            "cookie" -> redactCookieHeader(value)
            "set-cookie" -> redactSetCookieHeader(value)
            else -> "<redacted ${value.length}c>"
        }
    }

    private fun redactCookiePair(rawPair: String): String {
        val pair = rawPair.trim()
        if (pair.isEmpty()) return ""
        val eq = pair.indexOf('=')
        if (eq < 0) return "<redacted ${pair.length}c>"
        val key = pair.substring(0, eq).trim()
        val valPart = pair.substring(eq + 1).trim()
        if (valPart.isEmpty()) return "$key="
        return "$key=<redacted ${valPart.length}c>"
    }

    private fun redactCookieHeader(value: String): String {
        val parts = value.split(';').mapNotNull { seg ->
            redactCookiePair(seg).ifEmpty { null }
        }
        return if (parts.isEmpty()) "<redacted>" else parts.joinToString("; ")
    }

    private fun redactSetCookieHeader(value: String): String {
        val semi = value.indexOf(';')
        if (semi < 0) {
            return redactCookiePair(value).ifEmpty { "<redacted>" }
        }
        val head = redactCookiePair(value.substring(0, semi)).ifEmpty { "<redacted>" }
        val attrs = value.substring(semi + 1)
            .split(';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (attrs.isEmpty()) head else "$head; ${attrs.joinToString("; ")}"
    }

    fun apply(headers: List<Header>, redact: Boolean): List<Header> =
        if (!redact) headers else headers.map { (k, v) -> k to redactValue(k, v) }
}
