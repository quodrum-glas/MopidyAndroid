package co.quodrumglas.mopidyandroid.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * One saved Mopidy server. Users keep a list of these and switch between them
 * (e.g. "my server at home" vs "friend's server").
 *
 * @param id     stable unique id (a UUID string), so edits/deletes target the
 *               right entry even if the name/host changes.
 * @param name   user-facing label, e.g. "Living room".
 * @param host   hostname or IP of the Mopidy server.
 * @param port   WebSocket port, Mopidy's default is 6680.
 * @param path   WebSocket path, Mopidy's default is "/mopidy/ws/".
 * @param secure use wss:// (TLS) instead of ws://. Default false.
 */
@Serializable
data class Server(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val host: String = "",
    val port: Int = DEFAULT_PORT,
    val path: String = DEFAULT_PATH,
    val secure: Boolean = false,
) {
    /** True once the user has entered a host we can actually connect to. */
    val isConfigured: Boolean get() = host.isNotBlank()

    /** A sensible label even if the user left the name blank. */
    val displayName: String get() = name.ifBlank { host.ifBlank { "Unnamed server" } }

    /**
     * Build the full WebSocket URL, e.g. "ws://192.168.1.10:6680/mopidy/ws/".
     * Normalises the path so a missing or extra leading slash still works.
     */
    fun toWebSocketUrl(): String {
        val scheme = if (secure) "wss" else "ws"
        val normalizedPath = "/" + path.trim().trim('/')
        return "$scheme://${host.trim()}:$port$normalizedPath"
    }

    /**
     * Base HTTP(S) URL of the server, used to resolve relative image URIs
     * (cover art) returned by core.library.get_images.
     */
    fun toHttpBaseUrl(): String {
        val scheme = if (secure) "https" else "http"
        return "$scheme://${host.trim()}:$port"
    }

    companion object {
        const val DEFAULT_PORT = 6680
        const val DEFAULT_PATH = "/mopidy/ws/"
    }
}

/**
 * How tightly list rows are packed, user-selectable in Settings. Each level
 * sets the vertical padding (dp) for track-style rows and for nav/root rows;
 * [MEDIUM] is the default (track 6 / nav 10) and every step changes both by
 * 2.dp. Horizontal padding and inter-row spacing are unaffected.
 */
enum class ListDensity(val label: String, val trackVertical: Int, val navVertical: Int) {
    XS("XS", 2, 6),
    S("S", 4, 8),
    MEDIUM("M", 6, 10),
    L("L", 8, 12),
    XL("XL", 10, 14),
    XXL("XXL", 12, 16),
}

/** Single DataStore instance for the whole app, scoped to the Context. */
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "server_settings")

/**
 * Stores the user's list of saved servers and which one is active.
 *
 * Backend analogy: a tiny local config store. The whole server list is kept as
 * one JSON blob under a single key (simpler and safer than juggling many
 * indexed preference keys), plus an "active id" pointer. [servers] and
 * [activeServer] are reactive reads (Flows that re-emit on every change);
 * the mutators are transactional writes, all off the main thread.
 */
class ServerSettingsRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val SERVERS_JSON = stringPreferencesKey("servers_json")
        val ACTIVE_ID = stringPreferencesKey("active_id")
        val REQUEST_TIMEOUT_MS = longPreferencesKey("request_timeout_ms")
        val LIST_DENSITY = intPreferencesKey("list_density")
        val SEARCH_SCHEMES = stringSetPreferencesKey("search_schemes")
        val PLAYLIST_SCHEMES = stringSetPreferencesKey("playlist_schemes")
    }

    /** The saved servers, re-emitted on every change. */
    val servers: Flow<List<Server>> = context.dataStore.data.map { prefs ->
        decodeServers(prefs[Keys.SERVERS_JSON])
    }

    /** The id of the currently selected server, or null if none chosen. */
    val activeId: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[Keys.ACTIVE_ID]
    }

    /** The currently selected server object, or null. */
    val activeServer: Flow<Server?> = context.dataStore.data.map { prefs ->
        val list = decodeServers(prefs[Keys.SERVERS_JSON])
        val id = prefs[Keys.ACTIVE_ID]
        list.firstOrNull { it.id == id }
    }

    /**
     * Per-call request timeout in ms (how long to wait for one RPC reply),
     * user-configurable for slow servers / heavy calls. Default 15s. This is
     * NOT the drop-detector - a dead socket is caught by the keepalive ping;
     * this only bounds how patient we are with a live-but-busy server.
     */
    val requestTimeoutMs: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[Keys.REQUEST_TIMEOUT_MS] ?: DEFAULT_REQUEST_TIMEOUT_MS
    }

    /** Set the per-call request timeout (ms). */
    suspend fun setRequestTimeoutMs(value: Long) {
        context.dataStore.edit { prefs -> prefs[Keys.REQUEST_TIMEOUT_MS] = value }
    }

    /** How tightly list rows are packed. Defaults to [ListDensity.MEDIUM]. */
    val listDensity: Flow<ListDensity> = context.dataStore.data.map { prefs ->
        val ordinal = prefs[Keys.LIST_DENSITY] ?: ListDensity.MEDIUM.ordinal
        ListDensity.entries.getOrElse(ordinal) { ListDensity.MEDIUM }
    }

    /** Set the list density. */
    suspend fun setListDensity(density: ListDensity) {
        context.dataStore.edit { prefs -> prefs[Keys.LIST_DENSITY] = density.ordinal }
    }

    /**
     * The URI schemes (e.g. "local", "spotify") that searches are limited to,
     * or null when the user never chose, meaning every backend is searched.
     */
    val searchSchemes: Flow<Set<String>?> = context.dataStore.data.map { prefs ->
        prefs[Keys.SEARCH_SCHEMES]
    }

    /** Limit searches to [schemes]; null goes back to searching every backend. */
    suspend fun setSearchSchemes(schemes: Set<String>?) {
        context.dataStore.edit { prefs ->
            if (schemes == null) prefs.remove(Keys.SEARCH_SCHEMES)
            else prefs[Keys.SEARCH_SCHEMES] = schemes
        }
    }

    /**
     * The URI schemes whose playlists the Playlists tab shows, or null when the
     * user never chose, meaning every backend.
     */
    val playlistSchemes: Flow<Set<String>?> = context.dataStore.data.map { prefs ->
        prefs[Keys.PLAYLIST_SCHEMES]
    }

    /** Limit the Playlists tab to [schemes]; null goes back to showing every backend. */
    suspend fun setPlaylistSchemes(schemes: Set<String>?) {
        context.dataStore.edit { prefs ->
            if (schemes == null) prefs.remove(Keys.PLAYLIST_SCHEMES)
            else prefs[Keys.PLAYLIST_SCHEMES] = schemes
        }
    }

    /**
     * Insert a new server or update an existing one (matched by [Server.id]).
     * If this is the first server saved, it becomes active automatically.
     */
    suspend fun addOrUpdate(server: Server) {
        context.dataStore.edit { prefs ->
            val list = decodeServers(prefs[Keys.SERVERS_JSON]).toMutableList()
            val index = list.indexOfFirst { it.id == server.id }
            if (index >= 0) list[index] = server else list.add(server)
            prefs[Keys.SERVERS_JSON] = json.encodeToString(list)
            if (prefs[Keys.ACTIVE_ID] == null) {
                prefs[Keys.ACTIVE_ID] = server.id
            }
        }
    }

    /** Remove a server by id. If it was active, the active pointer is cleared. */
    suspend fun delete(id: String) {
        context.dataStore.edit { prefs ->
            val list = decodeServers(prefs[Keys.SERVERS_JSON]).filterNot { it.id == id }
            prefs[Keys.SERVERS_JSON] = json.encodeToString(list)
            if (prefs[Keys.ACTIVE_ID] == id) {
                // Fall back to the first remaining server, or clear.
                val next = list.firstOrNull()?.id
                if (next != null) prefs[Keys.ACTIVE_ID] = next else prefs.remove(Keys.ACTIVE_ID)
            }
        }
    }

    /** Mark the given server id as the active one. */
    suspend fun setActive(id: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ACTIVE_ID] = id
        }
    }

    private fun decodeServers(raw: String?): List<Server> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<Server>>(raw) }.getOrDefault(emptyList())
    }

    companion object {
        /** Default per-call request timeout, matching mopidy-mobile (15s). */
        const val DEFAULT_REQUEST_TIMEOUT_MS = 15_000L
    }
}
