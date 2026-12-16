package io.github.dead4f.burpmcplite.tools

import io.github.dead4f.burpmcplite.snapshot.FakeWebSocketSource
import io.github.dead4f.burpmcplite.snapshot.WebSocketEntry
import io.github.dead4f.burpmcplite.snapshot.WsDirection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebSocketToolTest {

    private fun entry(
        id: Int,
        wsId: Int = 1,
        dir: WsDirection = WsDirection.CLIENT_TO_SERVER,
        host: String = "ws.example.com",
        path: String = "/im/v1",
        payload: ByteArray = """{"type":"ping"}""".toByteArray(Charsets.UTF_8),
        upgradeHeaders: List<Pair<String, String>> = listOf(
            "Host" to host,
            "Origin" to "https://example.com",
            "Cookie" to "sid=supersecret; csrf=tok123",
            "Authorization" to "Bearer jwt-token",
        ),
        edited: Boolean = false,
        notes: String? = null,
    ): WebSocketEntry = WebSocketEntry(
        id = id,
        webSocketId = wsId,
        direction = dir,
        scheme = "wss",
        host = host,
        path = path,
        recordedAt = Instant.parse("2026-12-16T16:00:00Z"),
        notes = notes,
        payloadBytes = payload,
        edited = edited,
        upgradeHeaders = upgradeHeaders,
    )

    @Test fun `list_websocket renders compact table in latest-first order by default`() {
        val src = FakeWebSocketSource.of(
            entry(id = 10, wsId = 1, dir = WsDirection.CLIENT_TO_SERVER, payload = """{"op":"hello"}""".toByteArray()),
            entry(id = 11, wsId = 1, dir = WsDirection.SERVER_TO_CLIENT, payload = """{"op":"ack","ok":true}""".toByteArray()),
        )
        val out = ListWebSocketTool.run(src, ListWebSocketArgs())
        assertTrue(out.contains("ws_id"))
        assertTrue(out.contains("preview"))
        assertTrue(out.contains("C->S"))
        assertTrue(out.contains("S->C"))
        assertTrue(out.indexOf("11") < out.indexOf("10"))
        assertTrue(out.contains("-- 2 of 2 (offset 0) --"))
    }

    @Test fun `list_websocket filters by ws_id direction host path and match`() {
        val src = FakeWebSocketSource.of(
            entry(id = 1, wsId = 1, dir = WsDirection.CLIENT_TO_SERVER, host = "a.example.com", path = "/chat", payload = "send message alpha".toByteArray()),
            entry(id = 2, wsId = 1, dir = WsDirection.SERVER_TO_CLIENT, host = "a.example.com", path = "/chat", payload = "recv message beta".toByteArray()),
            entry(id = 3, wsId = 2, dir = WsDirection.CLIENT_TO_SERVER, host = "b.example.com", path = "/notify", payload = "send alert gamma".toByteArray()),
        )
        val byDir = ListWebSocketTool.run(src, ListWebSocketArgs(direction = "s2c"))
        assertTrue(byDir.contains("recv message beta"))
        assertFalse(byDir.contains("alpha"))

        val bySocket = ListWebSocketTool.run(src, ListWebSocketArgs(wsId = 2))
        assertTrue(bySocket.contains("gamma"))
        assertFalse(bySocket.contains("alpha"))

        val byMatch = ListWebSocketTool.run(src, ListWebSocketArgs(host = "a.example.com", path = "^/chat$", match = "ALPHA"))
        assertTrue(byMatch.contains("alpha"))
        assertFalse(byMatch.contains("beta"))
    }

    @Test fun `list_websocket filters out small heartbeats with min_len`() {
        val src = FakeWebSocketSource.of(
            entry(id = 1, payload = "hi".toByteArray()),
            entry(id = 2, payload = "ping".toByteArray()),
            entry(id = 3, payload = "0123456789".toByteArray()),
            entry(id = 4, payload = """{"type":"chat","text":"hello world"}""".toByteArray()),
        )
        val out = ListWebSocketTool.run(src, ListWebSocketArgs(minLen = 10))
        assertFalse(out.contains(" hi"))
        assertFalse(out.contains(" ping"))
        assertTrue(out.contains("0123456789"))
        assertTrue(out.contains("hello world"))
        assertTrue(out.contains("-- 2 of 2 (offset 0) --"))
    }

    @Test fun `list_websocket emits NDJSON and shows binary preview`() {
        val bin = byteArrayOf(0x08, 0x00, 0x12, 0xFF.toByte(), 0xFE.toByte())
        val src = FakeWebSocketSource.of(
            entry(id = 5, wsId = 3, dir = WsDirection.SERVER_TO_CLIENT, payload = bin),
        )
        val table = ListWebSocketTool.run(src, ListWebSocketArgs())
        assertTrue(table.contains("<binary 5b>"))

        val ndjson = ListWebSocketTool.run(src, ListWebSocketArgs(format = "json"))
        val obj = Json.parseToJsonElement(ndjson).jsonObject
        assertEquals("5", obj["id"]!!.jsonPrimitive.content)
        assertEquals("3", obj["ws_id"]!!.jsonPrimitive.content)
        assertEquals("server_to_client", obj["dir"]!!.jsonPrimitive.content)
        assertEquals("<binary 5b>", obj["preview"]!!.jsonPrimitive.content)
    }

    @Test fun `view_websocket displays text payload and hides upgrade headers by default`() {
        val src = FakeWebSocketSource.of(
            entry(id = 42, wsId = 7, payload = "line1\nsecret_field=999\nline3".toByteArray()),
        )
        val out = ViewWebSocketTool.run(src, ViewWebSocketArgs(id = 42))
        assertTrue(out.contains("[42] WS#7 C->S wss://ws.example.com/im/v1"))
        assertTrue(out.contains("secret_field=999"))
        assertFalse(out.contains("Origin:"))
        assertFalse(out.contains("supersecret"))

        val sliced = ViewWebSocketTool.run(src, ViewWebSocketArgs(id = 42, payload = "/secret_field/", context = 0))
        assertTrue(sliced.contains("[L2] secret_field=999"))
        assertFalse(sliced.contains("line1"))
    }

    @Test fun `view_websocket auto truncates large text payload`() {
        val big = (1..200).joinToString("\n") { "row-$it-" + "x".repeat(30) }
        val src = FakeWebSocketSource.of(entry(id = 1, payload = big.toByteArray()))
        val out = ViewWebSocketTool.run(src, ViewWebSocketArgs(id = 1))
        assertTrue(out.contains("auto-truncated"))
        assertTrue(out.contains("pass payload=\"full\""))
    }

    @Test fun `view_websocket handles binary payloads in auto hex and base64 modes`() {
        val bin = byteArrayOf(0x00, 0x01, 0x02, 0x41, 0x42, 0xFF.toByte())
        val src = FakeWebSocketSource.of(entry(id = 9, payload = bin))

        val autoOut = ViewWebSocketTool.run(src, ViewWebSocketArgs(id = 9))
        assertTrue(autoOut.contains("binary/hex"))
        assertTrue(autoOut.contains("0000: 00 01 02 41 42 ff"))
        assertTrue(autoOut.contains("|...AB.|"))
        assertTrue(autoOut.contains("encoding=\"base64\""))

        val b64Out = ViewWebSocketTool.run(src, ViewWebSocketArgs(id = 9, encoding = "base64"))
        assertTrue(b64Out.contains(Base64.getEncoder().encodeToString(bin)))
    }

    @Test fun `view_websocket keeps chinese utf8 as text and redacts upgrade headers and cookies`() {
        val src = FakeWebSocketSource.of(
            entry(id = 12, payload = """{"msg":"你好，抖音开放平台"}""".toByteArray(Charsets.UTF_8)),
        )
        val out = ViewWebSocketTool.run(
            src,
            ViewWebSocketArgs(id = 12, includeUpgradeHeaders = true, includeCookies = true),
        )
        assertTrue(out.contains("你好，抖音开放平台"))
        assertTrue(out.contains("Origin: https://example.com"))
        assertTrue(out.contains("Cookie: sid=<redacted 11c>; csrf=<redacted 6c>"))
        assertTrue(out.contains("Authorization: <redacted 16c>"))
        assertFalse(out.contains("supersecret"))
        assertFalse(out.contains("jwt-token"))

        val rawOut = ViewWebSocketTool.run(
            src,
            ViewWebSocketArgs(id = 12, includeCookies = true, redact = false),
        )
        assertTrue(rawOut.contains("Cookie: sid=supersecret; csrf=tok123"))
        assertFalse(rawOut.contains("Origin:"))
    }

    @Test fun `view_websocket reports friendly error on missing id`() {
        val src = FakeWebSocketSource.of(entry(id = 1))
        val out = ViewWebSocketTool.run(src, ViewWebSocketArgs(id = 999))
        assertTrue(out.startsWith("error: id 999 not found"))
        assertTrue(out.contains("list_websocket"))
    }
}
