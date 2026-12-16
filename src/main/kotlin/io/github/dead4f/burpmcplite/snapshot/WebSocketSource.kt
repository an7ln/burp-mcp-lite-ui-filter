package io.github.dead4f.burpmcplite.snapshot

import burp.api.montoya.MontoyaApi
import burp.api.montoya.proxy.ProxyWebSocketMessage
import burp.api.montoya.websocket.Direction
import io.github.dead4f.burpmcplite.format.Header
import io.github.dead4f.burpmcplite.format.HttpParse
import java.time.Instant

/** Message flow direction in Burp's WebSockets history. */
enum class WsDirection(val shortLabel: String, val wireName: String) {
    CLIENT_TO_SERVER("C->S", "client_to_server"),
    SERVER_TO_CLIENT("S->C", "server_to_client");

    companion object {
        fun parse(raw: String): WsDirection? = when (raw.trim().lowercase()) {
            "client", "c2s", "c->s", "out", "outbound", "send", "client_to_server" -> CLIENT_TO_SERVER
            "server", "s2c", "s->c", "in", "inbound", "recv", "receive", "server_to_client" -> SERVER_TO_CLIENT
            else -> null
        }
    }
}

/** Pure data snapshot of one WebSocket frame from Burp's proxy WebSockets history. */
data class WebSocketEntry(
    val id: Int,
    val webSocketId: Int,
    val direction: WsDirection,
    val scheme: String,
    val host: String,
    val path: String,
    val recordedAt: Instant,
    val notes: String?,
    val payloadBytes: ByteArray,
    val edited: Boolean = false,
    val upgradeHeaders: List<Header> = emptyList(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WebSocketEntry) return false
        return id == other.id &&
            webSocketId == other.webSocketId &&
            direction == other.direction &&
            scheme == other.scheme &&
            host == other.host &&
            path == other.path &&
            recordedAt == other.recordedAt &&
            notes == other.notes &&
            payloadBytes.contentEquals(other.payloadBytes) &&
            edited == other.edited &&
            upgradeHeaders == other.upgradeHeaders
    }

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + webSocketId
        result = 31 * result + direction.hashCode()
        result = 31 * result + scheme.hashCode()
        result = 31 * result + host.hashCode()
        result = 31 * result + path.hashCode()
        result = 31 * result + recordedAt.hashCode()
        result = 31 * result + (notes?.hashCode() ?: 0)
        result = 31 * result + payloadBytes.contentHashCode()
        result = 31 * result + edited.hashCode()
        result = 31 * result + upgradeHeaders.hashCode()
        return result
    }
}

/**
 * Realtime adapter onto Burp's proxy WebSockets history (`api.proxy().webSocketHistory()`).
 * Independent of the HTTP history display filter (just like SiteMap and Collaborator).
 */
interface WebSocketSource {
    /** Lazy iteration in capture order. */
    fun entries(): Sequence<WebSocketEntry>

    /** Entry with this native Burp WebSocket history id, or null if absent. */
    fun byId(id: Int): WebSocketEntry?

    /** Current number of WebSocket frames in Burp's WebSockets history. */
    fun size(): Int
}

/** Production [WebSocketSource]. */
class BurpWebSocketSource(private val api: MontoyaApi) : WebSocketSource {

    override fun entries(): Sequence<WebSocketEntry> {
        val list = api.proxy().webSocketHistory()
        return list.asSequence().map(::toEntry)
    }

    override fun byId(id: Int): WebSocketEntry? {
        val list = api.proxy().webSocketHistory()
        val hit = list.firstOrNull { runCatching { it.id() }.getOrNull() == id } ?: return null
        return toEntry(hit)
    }

    override fun size(): Int = api.proxy().webSocketHistory().size

    private fun toEntry(m: ProxyWebSocketMessage): WebSocketEntry {
        val id = runCatching { m.id() }.getOrDefault(-1)
        val wsId = runCatching { m.webSocketId() }.getOrDefault(-1)
        val dir = when (runCatching { m.direction() }.getOrNull()) {
            Direction.CLIENT_TO_SERVER -> WsDirection.CLIENT_TO_SERVER
            Direction.SERVER_TO_CLIENT -> WsDirection.SERVER_TO_CLIENT
            null -> WsDirection.CLIENT_TO_SERVER
        }
        val origBytes = runCatching { m.payload()?.getBytes() }.getOrNull() ?: ByteArray(0)
        val editedBytes = runCatching { m.editedPayload()?.getBytes() }.getOrNull()
        val hasEdited = editedBytes != null && editedBytes.isNotEmpty()
        val payloadBytes = if (hasEdited) editedBytes!! else origBytes
        val edited = hasEdited && !editedBytes!!.contentEquals(origBytes)

        val upgrade = runCatching { m.upgradeRequest() }.getOrNull()
        val secure = runCatching { upgrade?.httpService()?.secure() }.getOrNull() ?: true
        val serviceHost = runCatching { upgrade?.httpService()?.host() }.getOrNull() ?: ""
        val parsedUpgrade = runCatching { upgrade?.toString()?.let { HttpParse.parseRequest(it) } }.getOrNull()
        val host = serviceHost.ifEmpty { parsedUpgrade?.host ?: "" }
        val path = runCatching { upgrade?.path() }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: parsedUpgrade?.path
            ?: ""
        val upgradeHeaders = parsedUpgrade?.headers ?: emptyList()

        val recordedAt = runCatching { m.time()?.toInstant() }.getOrNull() ?: Instant.EPOCH
        val notes = runCatching { m.annotations().notes() }.getOrNull()

        return WebSocketEntry(
            id = id,
            webSocketId = wsId,
            direction = dir,
            scheme = if (secure) "wss" else "ws",
            host = host,
            path = path,
            recordedAt = recordedAt,
            notes = notes,
            payloadBytes = payloadBytes,
            edited = edited,
            upgradeHeaders = upgradeHeaders,
        )
    }
}

/** Test-only [WebSocketSource]. */
class FakeWebSocketSource(
    private val items: MutableList<WebSocketEntry> = mutableListOf(),
) : WebSocketSource {

    companion object {
        fun of(vararg entries: WebSocketEntry): FakeWebSocketSource =
            FakeWebSocketSource(entries.toMutableList())
    }

    override fun entries(): Sequence<WebSocketEntry> = items.asSequence()

    override fun byId(id: Int): WebSocketEntry? = items.firstOrNull { it.id == id }

    override fun size(): Int = items.size

    fun add(entry: WebSocketEntry) { items.add(entry) }
    fun clear() { items.clear() }
}
