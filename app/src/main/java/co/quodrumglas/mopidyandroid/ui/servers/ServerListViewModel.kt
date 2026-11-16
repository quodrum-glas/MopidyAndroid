package co.quodrumglas.mopidyandroid.ui.servers

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import co.quodrumglas.mopidyandroid.MopidyApp
import co.quodrumglas.mopidyandroid.data.ConnectionState
import co.quodrumglas.mopidyandroid.data.MopidyClient
import co.quodrumglas.mopidyandroid.data.settings.Server
import co.quodrumglas.mopidyandroid.data.settings.ServerSettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Drives the server-list screen: manage the saved servers and connect to one.
 *
 * Backend analogy: this screen is a little "connection manager". It reads the
 * persisted server list from [ServerSettingsRepository] (the source of truth)
 * and drives the single shared [MopidyClient] when the user picks a server to
 * connect to. The client is app-scoped (one socket), so connecting here is
 * what later screens rely on.
 */
class ServerListViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MopidyApp
    private val client: MopidyClient = app.mopidyClient
    private val repository: ServerSettingsRepository = app.settingsRepository

    /** The saved servers + which is active, as a single immutable snapshot. */
    val serversState: StateFlow<ServersUiState> =
        combine(repository.servers, repository.activeId) { servers, activeId ->
            ServersUiState(servers = servers, activeId = activeId)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = ServersUiState(),
        )

    /** Transient connect status for the screen (progress/error/connected). */
    private val _connectState = MutableStateFlow(ConnectUiState())
    val connectState: StateFlow<ConnectUiState> = _connectState.asStateFlow()

    /**
     * Guard so we only auto-connect once per app launch. Without it, anything
     * that recreates this ViewModel (process still alive) could re-trigger the
     * auto-connect and fight a manual choice the user just made.
     */
    private var hasAutoConnected = false

    init {
        // Mirror the client's socket status into our connect state.
        viewModelScope.launch {
            client.connectionState.collect { state ->
                _connectState.value = _connectState.value.copy(connectionState = state)
            }
        }
        maybeAutoConnect()
    }

    /**
     * On launch, try to reconnect to the last server the user used. The active
     * id is our "last connected" pointer (every successful connect calls
     * setActive). We reuse the normal [connect] path, so:
     *   - reachable  -> connectedServerId is set and the UI navigates away;
     *   - unreachable -> connect() surfaces an error and we stay on the list.
     *
     * Runs at most once per app launch, and only if the socket isn't already
     * busy (so we never stomp on a connection the user kicked off first).
     */
    private fun maybeAutoConnect() {
        if (hasAutoConnected) return
        hasAutoConnected = true
        viewModelScope.launch {
            val alreadyBusy = client.connectionState.value.let {
                it is ConnectionState.Connected || it is ConnectionState.Connecting
            }
            if (alreadyBusy) return@launch

            val last = repository.activeServer.first()
            if (last != null && last.isConfigured) {
                connect(last, isAuto = true)
            }
        }
    }

    // --- Server list management ------------------------------------------

    /** Create or update a server entry. */
    fun saveServer(server: Server) {
        viewModelScope.launch { repository.addOrUpdate(server) }
    }

    /** Delete a server entry by id. */
    fun deleteServer(id: String) {
        viewModelScope.launch { repository.delete(id) }
    }

    /** Mark a server as the active selection (without connecting). */
    fun selectServer(id: String) {
        viewModelScope.launch { repository.setActive(id) }
    }

    // --- Connect ----------------------------------------------------------

    /**
     * Connect to the given server: mark it active, open the socket, and wait
     * for the result. On success [ConnectUiState.connectedServerId] is set so
     * the UI can navigate to Now Playing.
     */
    fun connect(server: Server, isAuto: Boolean = false) {
        if (!server.isConfigured) {
            _connectState.value = _connectState.value.copy(errorText = "This server has no host set")
            return
        }
        _connectState.value = ConnectUiState(
            isConnecting = true,
            isAutoConnecting = isAuto,
            connectingServerId = server.id,
        )

        viewModelScope.launch {
            repository.setActive(server.id)
            client.connect(server.toWebSocketUrl())

            val result = client.connectionState
                .first { it is ConnectionState.Connected || it is ConnectionState.Error }

            _connectState.value = when (result) {
                is ConnectionState.Connected -> _connectState.value.copy(
                    isConnecting = false,
                    isAutoConnecting = false,
                    connectedServerId = server.id,
                )
                is ConnectionState.Error -> _connectState.value.copy(
                    isConnecting = false,
                    isAutoConnecting = false,
                    // Auto-connect failing (last server offline) is routine, so
                    // word it gently; a manual attempt stays explicit.
                    errorText = if (isAuto) {
                        "Last server (${server.displayName}) isn't reachable"
                    } else {
                        "Could not connect: ${result.message}"
                    },
                )
                else -> _connectState.value.copy(isConnecting = false, isAutoConnecting = false)
            }
        }
    }

    /** Reset the one-shot navigation signal after the UI has consumed it. */
    fun onNavigatedToNowPlaying() {
        _connectState.value = _connectState.value.copy(connectedServerId = null)
    }

    /** User-initiated disconnect from the active server. */
    fun disconnect() {
        client.disconnect()
    }

    /** Clear any shown error. */
    fun clearError() {
        _connectState.value = _connectState.value.copy(errorText = null)
    }
}

/** Snapshot of the saved servers and the active selection. */
data class ServersUiState(
    val servers: List<Server> = emptyList(),
    val activeId: String? = null,
)

/** Transient state for the connect action. */
data class ConnectUiState(
    val isConnecting: Boolean = false,
    /** True while the launch-time auto-connect to the last server is running. */
    val isAutoConnecting: Boolean = false,
    val connectingServerId: String? = null,
    val connectedServerId: String? = null,
    val connectionState: ConnectionState = ConnectionState.Disconnected,
    val errorText: String? = null,
)
