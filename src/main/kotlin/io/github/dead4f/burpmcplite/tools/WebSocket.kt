package io.github.dead4f.burpmcplite.tools

import io.github.dead4f.burpmcplite.format.Header
import io.github.dead4f.burpmcplite.format.Redact
import io.github.dead4f.burpmcplite.format.Render
import io.github.dead4f.burpmcplite.format.Slice
import io.github.dead4f.burpmcplite.snapshot.WebSocketEntry
import io.github.dead4f.burpmcplite.snapshot.WebSocketSource
import io.github.dead4f.burpmcplite.snapshot.WsDirection
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64

@Serializable
data class ListWebSocketArgs(
    val limit: Int? = null,
    val offset: Int? = null,
    val fields: List<String>? = null,
    val host: String? = null,
    val path: String? = null,
    @SerialName("ws_id") val wsId: Int? = null,
    val direction: String? = null,
    val match: String? = null,
    @SerialName("min_len") val minLen: Int? = null,
    val order: String? = null,
    val format: String? = null,
)

@Serializable
data class ViewWebSocketArgs(
    val id: Int,
    val payload: String? = null,
    val context: Int? = null,
    val encoding: String? = null,
    @SerialName("include_upgrade_headers") val includeUpgradeHeaders: Boolean? = null,
    @SerialName("include_cookies") val includeCookies: Boolean? = null,
    val redact: Boolean? = null,
)

/** Payload decoding / formatting helpers shared by WebSocket tools. */
object WsPayload {
    data class Decoded(val text: String?, val isBinary: Boolean)

    /**
     * Strict UTF-8 + control-char check so valid Unicode (e.g. Chinese JSON)
     * renders cleanly as text while protobuf / gzip / binary frames are
     * detected as binary.
     */
    fun decode(bytes: ByteArray): Decoded {
        if (bytes.isEmpty()) return Decoded("", isBinary = false)
        val decoded = try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            return Decoded(null, isBinary = true)
        }
        var ctrl = 0
        for (ch in decoded) {
            if (ch == '\u0000') return Decoded(null, isBinary = true)
            if (ch.code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t') ctrl++
        }
        val binary = decoded.isNotEmpty() && ctrl * 20 > decoded.length
        return if (binary) Decoded(null, isBinary = true) else Decoded(decoded, isBinary = false)
    }

    fun preview(bytes: ByteArray): String {
        if (bytes.isEmpty()) return "(empty)"
        val d = decode(bytes)
        if (d.isBinary || d.text == null) return "<binary ${bytes.size}b>"
        return d.text.replace(Regex("\\s+"), " ").trim().ifEmpty { "(whitespace)" }
    }

    fun hexDump(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder()
        var offset = 0
        while (offset < bytes.size) {
            if (offset > 0) sb.append('\n')
            val end = minOf(offset + 16, bytes.size)
            sb.append("%04x: ".format(offset))
            for (i in offset until offset + 16) {
                if (i < end) sb.append("%02x ".format(bytes[i].toInt() and 0xFF))
                else sb.append("   ")
            }
            sb.append(" |")
            for (i in offset until end) {
                val b = bytes[i].toInt() and 0xFF
                sb.append(if (b in 0x20..0x7E) b.toChar() else '.')
            }
            sb.append('|')
            offset += 16
        }
        return sb.toString()
    }
}

object ListWebSocketTool {
    fun run(source: WebSocketSource, args: ListWebSocketArgs): String {
        val limit = args.limit ?: 20
        val offset = args.offset ?: 0
        val order = (args.order ?: "latest").lowercase()
        val format = (args.format ?: "text").lowercase()

        val dirFilter: WsDirection? = if (args.direction != null) {
            WsDirection.parse(args.direction) ?: return Render.errorLine(
                "invalid direction \"${args.direction}\" — use client/c2s or server/s2c",
            )
        } else null

        val hostNeedle = args.host?.lowercase()
        val pathRx = args.path?.let {
            try { Regex(it, RegexOption.IGNORE_CASE) }
            catch (e: Exception) { return Render.errorLine("invalid path regex \"$it\": ${e.message}") }
        }
        val matchRx = args.match?.let {
            try { Regex(it, RegexOption.IGNORE_CASE) }
            catch (e: Exception) { return Render.errorLine("invalid match regex \"$it\": ${e.message}") }
        }

        val filtered = source.entries().filter { e ->
            if (args.wsId != null && e.webSocketId != args.wsId) return@filter false
            if (dirFilter != null && e.direction != dirFilter) return@filter false
            if (hostNeedle != null && !e.host.lowercase().contains(hostNeedle)) return@filter false
            if (pathRx != null && !pathRx.containsMatchIn(e.path)) return@filter false
            if (args.minLen != null && e.payloadBytes.size < args.minLen) return@filter false
            if (matchRx != null) {
                val text = String(e.payloadBytes, Charsets.UTF_8)
                if (!matchRx.containsMatchIn(text)) return@filter false
            }
            true
        }.toList()

        val ordered = if (order == "latest") filtered.asReversed() else filtered
        val total = ordered.size
        val page = ordered.drop(offset).take(maxOf(0, limit))

        val active = if (args.fields == null) {
            Render.DEFAULT_WS_FIELDS
        } else {
            val parsed = args.fields.mapNotNull { Render.parseWsField(it) }
            if (parsed.isEmpty()) Render.DEFAULT_WS_FIELDS else parsed
        }

        return if (format == "json")
            Render.renderWebSocketNdjson(page, active)
        else
            Render.renderWebSocketTable(page, active, total, offset)
    }
}

object ViewWebSocketTool {
    private const val AUTO_FULL_THRESHOLD = 4 * 1024

    private fun resolveSpec(spec: String, size: Int): String =
        if (spec.lowercase() == "auto") {
            if (size <= AUTO_FULL_THRESHOLD) "full" else "head:20"
        } else spec

    private fun filterUpgradeHeaders(headers: List<Header>, includeCookies: Boolean): List<Header> =
        if (includeCookies) headers else headers.filter { it.first.lowercase() != "cookie" }

    fun run(source: WebSocketSource, args: ViewWebSocketArgs): String {
        val e: WebSocketEntry = source.byId(args.id) ?: return Render.errorLine(
            "id ${args.id} not found in current Burp WebSockets history (${source.size()} entries). " +
                "Run list_websocket to see current ids.",
        )

        val includeUpgradeHeaders = args.includeUpgradeHeaders ?: false
        val includeCookies = args.includeCookies ?: false
        val redact = args.redact ?: true
        val payloadSpec = args.payload ?: "auto"
        val context = args.context ?: 1
        val encoding = (args.encoding ?: "auto").lowercase()

        val chosenHeaders: List<Header>
        val showHeaders: Boolean
        if (!includeUpgradeHeaders && includeCookies) {
            chosenHeaders = e.upgradeHeaders.filter { it.first.lowercase() == "cookie" }
            showHeaders = chosenHeaders.isNotEmpty()
        } else {
            chosenHeaders = filterUpgradeHeaders(e.upgradeHeaders, includeCookies)
            showHeaders = includeUpgradeHeaders
        }
        val redactedHeaders = Redact.apply(chosenHeaders, redact)

        val decoded = WsPayload.decode(e.payloadBytes)
        val (renderedPayload, encodingLabel, binaryAutoNote) = when (encoding) {
            "text" -> Triple(String(e.payloadBytes, Charsets.UTF_8), "text", null)
            "hex" -> Triple(WsPayload.hexDump(e.payloadBytes), "hex", null)
            "base64" -> Triple(Base64.getEncoder().encodeToString(e.payloadBytes), "base64", null)
            "auto" -> {
                if (decoded.isBinary || decoded.text == null) {
                    Triple(
                        WsPayload.hexDump(e.payloadBytes),
                        "binary/hex",
                        "... (binary payload: ${e.payloadBytes.size} bytes — pass encoding=\"base64\" or encoding=\"hex\" to inspect)",
                    )
                } else {
                    Triple(decoded.text, "text", null)
                }
            }
            else -> return Render.errorLine(
                "invalid encoding \"${args.encoding}\" — use auto, text, hex, or base64",
            )
        }

        val spec = resolveSpec(payloadSpec, renderedPayload.length)
        val sliced = Slice.sliceBody(renderedPayload, spec, context)
        val notes = mutableListOf<String>()
        when {
            payloadSpec.lowercase() == "auto" && spec != "full" ->
                notes += "... (auto-truncated; payload is ${e.payloadBytes.size} bytes — pass payload=\"full\" to override)"
            sliced.truncated && (spec.startsWith("head:") || spec.startsWith("tail:")) ->
                notes += "... (${sliced.totalLines} lines total; truncated)"
        }
        if (binaryAutoNote != null) notes += binaryAutoNote

        return Render.renderWebSocketView(
            entry = e,
            encodingLabel = encodingLabel,
            headers = redactedHeaders,
            body = sliced.text,
            showHeaders = showHeaders,
            note = notes.takeIf { it.isNotEmpty() }?.joinToString("\n"),
        )
    }
}
