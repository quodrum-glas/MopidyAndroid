package co.quodrumglas.mopidyandroid.data.rpc

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Small helpers for building the `params` object of a JSON-RPC call.
 *
 * Backend analogy: these are just convenience builders for the by-name
 * argument map Mopidy expects, e.g. params = { "tlid": 42 }. Mopidy rejects
 * a null params field (see MopidyClient's explicitNulls = false), so callers
 * pass no params at all when a method takes no arguments.
 */

/** Build a params object from simple key/value pairs (Int, Long, Boolean, String). */
fun jsonParams(vararg pairs: Pair<String, Any?>): JsonObject = buildJsonObject {
    for ((key, value) in pairs) {
        when (value) {
            null -> { /* omit null args entirely */ }
            is Int -> put(key, JsonPrimitive(value))
            is Long -> put(key, JsonPrimitive(value))
            is Boolean -> put(key, JsonPrimitive(value))
            is String -> put(key, JsonPrimitive(value))
            else -> put(key, JsonPrimitive(value.toString()))
        }
    }
}
