package co.quodrumglas.mopidyandroid.data

import android.util.Log
import co.quodrumglas.mopidyandroid.data.rpc.JsonRpcRequest
import co.quodrumglas.mopidyandroid.data.rpc.JsonRpcResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Low-level client for a single Mopidy server's JSON-RPC-over-WebSocket API.
 *
 * Backend mental model:
 *   - [connect] opens a persistent socket (like dialing a long-lived TCP conn).
 *   - [call] is a request/response RPC: it writes a frame and suspends the
 *     calling coroutine until the server replies with a matching id. That
 *     correlation is done with a map of id -> CompletableDeferred (one "promise"
 *     per in-flight request), exactly like matching responses to requests on a
 *     multiplexed connection.
 *   - [events] is a hot stream of unsolicited server pushes (track changed,
 *     volume changed, ...). Collectors react to them; think server-sent events.
 *
 * This class is deliberately UI-agnostic: it knows nothing about Compose or
 * Android. It only speaks Mopidy. Higher layers (ViewModels) drive it.
 *
 * Threading: OkHttp delivers socket callbacks on its own dispatcher thread.
 * We never block it; responses complete Deferreds and events are offered to a
 * SharedFlow, both non-blocking.
 */
class MopidyClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {

    /**
     * Lenient JSON: tolerate unknown fields and Mopidy's "__model__" tags.
     * explicitNulls = false drops null fields (so "params":null is omitted,
     * which Mopidy's JSON-RPC validator requires) while still writing non-null
     * defaults like jsonrpc = "2.0".
     */
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    /** Monotonic request-id generator. Each [call] gets a fresh id. */
    private val nextId = AtomicLong(1)

    /**
     * How long a single RPC [call] waits for its reply before failing, in ms.
     * User-configurable (slow servers / heavy calls need more patience). NOT
     * the dead-connection detector - that's the keepalive ping; this only
     * bounds patience with a live-but-busy server. Updated from settings.
     */
    @Volatile
    var requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS

    /**
     * In-flight requests awaiting a reply, keyed by request id.
     * ConcurrentHashMap because the socket thread writes/removes while caller
     * coroutines read. Each value is a promise the socket thread completes.
     */
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonElement>>()

    private var webSocket: WebSocket? = null

    /** Coroutine scope for the reconnect loop (lives as long as the client). */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The URL to (re)connect to; remembered so we can retry on a drop. */
    private var wsUrl: String? = null

    /**
     * True when the last teardown was user-initiated ([disconnect]); suppresses
     * auto-reconnect. A drop we didn't ask for leaves this false, so the
     * socket thread's onFailure/onClosed schedules a retry.
     */
    @Volatile
    private var userClosed = false

    /**
     * True once the reconnect loop has exhausted [MAX_RECONNECT_ATTEMPTS] and
     * emitted a terminal [ConnectionState.Error]. Like [userClosed], this
     * suppresses auto-reconnect: without it, the last failed socket's
     * onFailure/onClosed callback would fire *after* the loop ended and start a
     * fresh loop, clobbering the terminal Error with Reconnecting. That left
     * the app on Now Playing with the media card already gone. Reset in
     * [connect].
     */
    @Volatile
    private var gaveUp = false

    /** The running reconnect loop, if any. */
    private var reconnectJob: Job? = null

    // --- Observable state -------------------------------------------------

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)

    /** Current socket status. UI observes this to show connected/error/etc. */
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _serverEpoch = MutableStateFlow(0)

    /**
     * Goes up each time a connection opens to a different server than the last
     * one we were connected to. It does not change on an automatic reconnect
     * after a drop, or when reconnecting to the same server. Screens and caches
     * reset when it changes so one server's content never shows under another.
     */
    val serverEpoch: StateFlow<Int> = _serverEpoch.asStateFlow()

    /** The server URL behind the current [serverEpoch]. */
    @Volatile
    private var lastServerUrl: String? = null

    /**
     * Stream of server-pushed events. Buffered + replay=0: only live events are
     * delivered, late collectors don't get history. extraBufferCapacity keeps
     * the socket thread from ever suspending on emit.
     */
    private val _events = MutableSharedFlow<JsonObject>(extraBufferCapacity = 64)
    val events: SharedFlow<JsonObject> = _events.asSharedFlow()

    // --- Lifecycle --------------------------------------------------------

    /**
     * Open the WebSocket to [wsUrl] (e.g. "ws://host:6680/mopidy/ws/").
     * Returns immediately; watch [connectionState] for the outcome. Safe to
     * call again after a disconnect; any existing socket is torn down first.
     *
     * The URL is remembered: if the socket later drops unexpectedly, the
     * client auto-reconnects (see [scheduleReconnect]) until it succeeds or
     * [disconnect] is called.
     */
    fun connect(wsUrl: String) {
        userClosed = false
        gaveUp = false
        reconnectJob?.cancel()
        reconnectJob = null
        this.wsUrl = wsUrl
        teardownSocket()
        _connectionState.value = ConnectionState.Connecting
        openSocket(wsUrl)
    }

    private fun openSocket(url: String) {
        val request = Request.Builder().url(url).build()
        webSocket = httpClient.newWebSocket(request, Listener())
    }

    /** User-initiated close: tear down and DON'T auto-reconnect. */
    fun disconnect() {
        userClosed = true
        reconnectJob?.cancel()
        reconnectJob = null
        wsUrl = null
        teardownSocket()
        if (_connectionState.value != ConnectionState.Disconnected) {
            _connectionState.value = ConnectionState.Disconnected
        }
    }

    private fun teardownSocket() {
        webSocket?.close(NORMAL_CLOSURE, null)
        webSocket = null
        failAllPending(IllegalStateException("Disconnected"))
    }

    /**
     * Schedule automatic reconnection after an unexpected drop. Runs a single
     * loop that retries with exponential backoff (capped) until it reconnects,
     * is cancelled by [disconnect]/[connect], or exhausts
     * [MAX_RECONNECT_ATTEMPTS] and gives up. While retrying, the state is
     * [ConnectionState.Reconnecting]; on give-up it becomes a terminal
     * [ConnectionState.Error] so connected-only surfaces (e.g. the OS media
     * card) can tear down.
     */
    private fun scheduleReconnect() {
        val url = wsUrl ?: return
        if (userClosed || gaveUp) return
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            var delayMs = RECONNECT_MIN_MS
            var attempts = 0
            while (isActive && !userClosed) {
                _connectionState.value = ConnectionState.Reconnecting
                delay(delayMs)
                if (!isActive || userClosed) return@launch
                // A fresh socket; its Listener will flip us to Connected on
                // success or call scheduleReconnect again on the next failure
                // (but this loop keeps owning the backoff until Connected).
                teardownSocket()
                openSocket(url)
                // Wait a beat for onOpen/onFailure to land, then check.
                delay(RECONNECT_MIN_MS)
                if (_connectionState.value is ConnectionState.Connected) return@launch
                attempts++
                if (attempts >= MAX_RECONNECT_ATTEMPTS) {
                    // Gave up: emit a terminal Error (the server is treated as
                    // unreachable) so the UI falls back to the server list and
                    // the media card is torn down. Set gaveUp FIRST so the
                    // just-failed socket's onFailure/onClosed callback (which
                    // fires on OkHttp's thread right after this) can't call
                    // scheduleReconnect again and clobber this Error with a
                    // fresh Reconnecting.
                    gaveUp = true
                    teardownSocket()
                    _connectionState.value =
                        ConnectionState.Error("Could not reconnect to the server")
                    return@launch
                }
                delayMs = (delayMs * 2).coerceAtMost(RECONNECT_MAX_MS)
            }
        }
    }

    // --- RPC --------------------------------------------------------------

    /**
     * Call a Mopidy method and suspend until its reply arrives.
     *
     * @param method dotted method name, e.g. "core.get_version".
     * @param params optional by-name arguments as a JSON object.
     * @return the raw `result` JSON; caller decodes it with [decode].
     * @throws MopidyException if the server returns a JSON-RPC error.
     * @throws IllegalStateException if the socket isn't connected.
     */
    suspend fun call(method: String, params: JsonObject? = null): JsonElement {
        val socket = webSocket
            ?: throw IllegalStateException("Not connected")

        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred

        val request = JsonRpcRequest(id = id, method = method, params = params)
        val text = json.encodeToString(JsonRpcRequest.serializer(), request)

        Log.d(TAG, "--> $text")
        if (!socket.send(text)) {
            pending.remove(id)
            throw IllegalStateException("Failed to enqueue request (socket closing)")
        }

        // Suspend until the socket thread completes the deferred, but never
        // hang forever: if no reply arrives within the (configurable) request
        // timeout, fail cleanly so the UI can recover instead of spinning.
        return try {
            withTimeout(requestTimeoutMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            pending.remove(id)
            throw IllegalStateException("Timed out waiting for reply to '$method' (id=$id)")
        }
    }

    /** Decode a raw result element into a concrete type [T]. */
    inline fun <reified T> decode(element: JsonElement): T =
        jsonFormat.decodeFromJsonElement(element)

    // Exposed so the inline `decode` above can use the same lenient format.
    @PublishedApi
    internal val jsonFormat: Json get() = json

    // --- Socket callbacks (run on OkHttp's thread) ------------------------

    private inner class Listener : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            // Bump the epoch first so screens reset before anything reacts to
            // Connected and draws the previous server's content.
            val url = wsUrl
            if (url != lastServerUrl) {
                lastServerUrl = url
                _serverEpoch.value += 1
            }
            _connectionState.value = ConnectionState.Connected
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            dispatch(text)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            failAllPending(t)
            if (userClosed) {
                // User-initiated teardown that failed: terminal Error.
                _connectionState.value = ConnectionState.Error(t.message ?: "Connection failed")
            } else {
                // Unexpected drop: go straight to Reconnecting (no transient
                // Error) so observers can keep connected-only surfaces (e.g.
                // the OS media card) alive across a blip. A terminal Error is
                // only emitted if the reconnect loop later gives up.
                scheduleReconnect()
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(NORMAL_CLOSURE, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            failAllPending(IllegalStateException("Socket closed: $reason"))
            if (userClosed) {
                if (_connectionState.value !is ConnectionState.Error) {
                    _connectionState.value = ConnectionState.Disconnected
                }
            } else {
                // Server went away (restart, kill): auto-reconnect.
                scheduleReconnect()
            }
        }
    }

    /**
     * Route an incoming frame. Mopidy sends two message shapes on one socket:
     *   - RPC responses: have an "id" (and "result" or "error").
     *   - events: have an "event" field and no "id".
     * We inspect the JSON and dispatch accordingly.
     */
    private fun dispatch(text: String) {
        Log.d(TAG, "<-- $text")
        val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }
            .getOrNull()
        if (obj == null) {
            Log.w(TAG, "Could not parse incoming frame as JSON object")
            return
        }

        when {
            obj.containsKey("id") -> handleResponse(text)
            obj.containsKey("event") -> _events.tryEmit(obj)
            else -> Log.w(TAG, "Unknown frame (no 'id' or 'event' key): $text")
        }
    }

    private fun handleResponse(text: String) {
        val response = try {
            json.decodeFromString(JsonRpcResponse.serializer(), text)
        } catch (e: Exception) {
            // Don't swallow silently: a decode failure here is why a call would
            // otherwise hang forever. Surface it so the stuck caller fails.
            Log.e(TAG, "Failed to decode response: $text", e)
            return
        }

        val id = response.id
        if (id == null) {
            Log.w(TAG, "Response had null id, cannot correlate: $text")
            return
        }
        val deferred = pending.remove(id)
        if (deferred == null) {
            Log.w(TAG, "No pending call for response id=$id")
            return
        }

        val error = response.error
        when {
            error != null ->
                deferred.completeExceptionally(MopidyException(error.code, error.message))
            response.result != null ->
                deferred.complete(response.result)
            else ->
                // Mopidy returns null result for void methods; represent as JSON null.
                deferred.complete(json.parseToJsonElement("null"))
        }
    }

    private fun failAllPending(cause: Throwable) {
        if (pending.isEmpty()) return
        val entries = pending.entries.toList()
        pending.clear()
        entries.forEach { it.value.completeExceptionally(cause) }
    }

    companion object {
        private const val TAG = "MopidyClient"
        private const val NORMAL_CLOSURE = 1000
        private const val DEFAULT_REQUEST_TIMEOUT_MS = 15_000L

        /** Reconnect backoff bounds. */
        private const val RECONNECT_MIN_MS = 1_000L
        private const val RECONNECT_MAX_MS = 30_000L

        /**
         * How many failed reconnect attempts before giving up and emitting a
         * terminal [ConnectionState.Error]. With the backoff above this is
         * roughly 1+2+4+8+16+30 ≈ 60s of trying — long enough to ride out a
         * Wi-Fi handoff or brief server blip, short enough to fall back
         * promptly when the server is genuinely gone.
         */
        private const val MAX_RECONNECT_ATTEMPTS = 6

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            // Keepalive pings detect a half-open socket (sleep/NAT timeout)
            // promptly instead of letting calls silently time out.
            .pingInterval(20, java.util.concurrent.TimeUnit.SECONDS)
            // Fail a bad host fast rather than sitting in Connecting.
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
}

/** Connection status surfaced to the UI. */
sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
    /** A drop was detected and an automatic reconnect is in progress. */
    data object Reconnecting : ConnectionState
    data class Error(val message: String) : ConnectionState
}

/** Thrown when Mopidy returns a JSON-RPC error for a [MopidyClient.call]. */
class MopidyException(val code: Int, message: String) :
    Exception("Mopidy error $code: $message")
