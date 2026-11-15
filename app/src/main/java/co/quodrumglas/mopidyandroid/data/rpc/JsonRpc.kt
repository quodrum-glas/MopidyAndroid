package co.quodrumglas.mopidyandroid.data.rpc

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * JSON-RPC 2.0 envelope types used to talk to Mopidy over the WebSocket.
 *
 * Backend analogy: this is the wire protocol. Every call we make to the server
 * is a [JsonRpcRequest]; the server answers with a [JsonRpcResponse] carrying
 * the SAME `id` so we can match answer-to-call (request/response correlation).
 * The server also pushes unsolicited [JsonRpcEvent] messages (no id) when
 * something changes on its side, e.g. a track started playing.
 *
 * Mopidy API reference: the method names are strings like
 * "core.get_version", "core.playback.play", "core.tracklist.add", etc.
 */

/**
 * A request we send to Mopidy.
 *
 * @param id     Unique per in-flight request. The response echoes it back so we
 *               know which call it belongs to (see MopidyClient's id correlation).
 * @param method Dotted Mopidy method name, e.g. "core.playback.get_state".
 * @param params Named arguments for the method. Mopidy accepts params as an
 *               object (by-name). Null/omitted when the method takes no args.
 */
@Serializable
data class JsonRpcRequest(
    val id: Long,
    val method: String,
    val params: JsonElement? = null,
    @SerialName("jsonrpc") val jsonRpc: String = "2.0",
)

/**
 * A response from Mopidy to one of our requests.
 *
 * Exactly one of [result] or [error] is present. [result] is left as a raw
 * [JsonElement] because its shape depends on the method called; the caller
 * decodes it into the concrete type it expects.
 */
@Serializable
data class JsonRpcResponse(
    val id: Long? = null,
    val result: JsonElement? = null,
    val error: JsonRpcError? = null,
    @SerialName("jsonrpc") val jsonRpc: String = "2.0",
)

/** Error payload inside a [JsonRpcResponse] when a call fails server-side. */
@Serializable
data class JsonRpcError(
    val code: Int,
    val message: String,
    val data: JsonElement? = null,
)

/**
 * An unsolicited event pushed by Mopidy. These have NO `id` (they are not
 * replies to anything). Mopidy tags them with a top-level "event" field, e.g.
 * "track_playback_started", "playback_state_changed", "volume_changed".
 * The remaining fields vary per event and are captured as raw JSON here.
 */
@Serializable
data class JsonRpcEvent(
    val event: String,
    @SerialName("jsonrpc") val jsonRpc: String? = null,
)
