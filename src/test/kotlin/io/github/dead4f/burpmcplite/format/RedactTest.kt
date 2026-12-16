package io.github.dead4f.burpmcplite.format

import kotlin.test.Test
import kotlin.test.assertEquals

class RedactTest {

    @Test fun `non-auth headers pass through untouched`() {
        assertEquals("text/html", Redact.redactValue("Content-Type", "text/html"))
        assertEquals("42", Redact.redactValue("Content-Length", "42"))
    }

    @Test fun `Authorization value becomes length stub`() {
        val v = "Bearer abcdef.ghijkl.mnopqr"
        assertEquals("<redacted ${v.length}c>", Redact.redactValue("Authorization", v))
    }

    @Test fun `Cookie preserves names and redacts values regardless of case`() {
        val v = "session=abcdef; csrf=xyz"
        assertEquals("session=<redacted 6c>; csrf=<redacted 3c>", Redact.redactValue("cookie", v))
        assertEquals("session=<redacted 6c>; csrf=<redacted 3c>", Redact.redactValue("COOKIE", v))
    }

    @Test fun `Cookie handles base64 equals empty values and malformed tokens`() {
        val v = "empty=; token=abc==; baretoken; "
        assertEquals("empty=; token=<redacted 5c>; <redacted 9c>", Redact.redactValue("Cookie", v))
    }

    @Test fun `Set-Cookie preserves name and attributes while redacting value`() {
        val v = "ttwid=secret123; Path=/; Domain=example.com; Max-Age=3600; HttpOnly; Secure; SameSite=None"
        assertEquals(
            "ttwid=<redacted 9c>; Path=/; Domain=example.com; Max-Age=3600; HttpOnly; Secure; SameSite=None",
            Redact.redactValue("Set-Cookie", v),
        )
    }

    @Test fun `Set-Cookie preserves empty value deletion and Expires commas`() {
        val v = "sid=; Path=/; Expires=Sun, 14-Feb-2027 15:39:36 GMT; Max-Age=0; HttpOnly; Secure; Partitioned"
        assertEquals(v, Redact.redactValue("set-cookie", v))
    }

    @Test fun `Set-Cookie without attributes or malformed pair`() {
        assertEquals("sid=<redacted 6c>", Redact.redactValue("Set-Cookie", "sid=xyz123"))
        assertEquals("<redacted 8c>; HttpOnly", Redact.redactValue("Set-Cookie", "rawtoken; HttpOnly"))
    }

    @Test fun `empty redactable value yields generic stub`() {
        assertEquals("<redacted>", Redact.redactValue("Authorization", ""))
        assertEquals("<redacted>", Redact.redactValue("Cookie", ""))
        assertEquals("<redacted>", Redact.redactValue("Cookie", " ; "))
        assertEquals("<redacted>", Redact.redactValue("Set-Cookie", ""))
    }

    @Test fun `apply false leaves headers untouched`() {
        val h = listOf("Authorization" to "Bearer x", "Content-Type" to "text/plain")
        assertEquals(h, Redact.apply(h, redact = false))
    }

    @Test fun `apply true redacts matching headers only`() {
        val h = listOf("Authorization" to "Bearer x", "Content-Type" to "text/plain")
        val out = Redact.apply(h, redact = true)
        assertEquals("<redacted 8c>", out[0].second)
        assertEquals("text/plain", out[1].second)
    }
}
