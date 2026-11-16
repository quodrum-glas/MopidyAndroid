package co.quodrumglas.mopidyandroid.ui.servers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import co.quodrumglas.mopidyandroid.data.settings.Server

/**
 * The landing screen: a list of saved Mopidy servers. Tap one to connect,
 * use the pencil to edit, the trash to delete, and the + button to add a new
 * one. When a connection succeeds, [onConnected] fires so the host can
 * navigate to Now Playing.
 */
@Composable
fun ServerListScreen(
    modifier: Modifier = Modifier,
    onConnected: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    onExit: () -> Unit = {},
    viewModel: ServerListViewModel = viewModel(),
) {
    val serversState by viewModel.serversState.collectAsStateWithLifecycle()
    val connectState by viewModel.connectState.collectAsStateWithLifecycle()

    // The server currently being edited/added in the dialog, or null if closed.
    var editing by remember { mutableStateOf<Server?>(null) }

    // When a connection succeeds, tell the host to navigate, then reset signal.
    LaunchedEffect(connectState.connectedServerId) {
        if (connectState.connectedServerId != null) {
            onConnected()
            viewModel.onNavigatedToNowPlaying()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        floatingActionButton = {
            FloatingActionButton(onClick = { editing = Server() }) {
                Icon(Icons.Filled.Add, contentDescription = "Add server")
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
        ) {
            // Header styled like the Browse screens (Playlists / Settings):
            // a plain Row with a back arrow + title, not a TopAppBar. The arrow
            // is always present so the header/list never shift between the
            // connected (overlay) and disconnected (landing) entry points.
            // On the landing screen there is nothing to return to, so Back
            // exits the app via the host-provided fallback.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { onBack?.invoke() ?: onExit() }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                    )
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Mopidy servers",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            if (serversState.servers.isEmpty()) {
                EmptyState()
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(serversState.servers, key = { it.id }) { server ->
                        val isConnected =
                            connectState.connectionState is co.quodrumglas.mopidyandroid.data.ConnectionState.Connected &&
                                server.id == serversState.activeId
                        ServerRow(
                            server = server,
                            isConnected = isConnected,
                            isConnecting = connectState.isConnecting &&
                                connectState.connectingServerId == server.id,
                            onConnect = { viewModel.connect(server) },
                            onEdit = { editing = server },
                            onDelete = { viewModel.deleteServer(server.id) },
                            onDisconnect = { viewModel.disconnect() },
                        )
                    }
                }
            }

            connectState.errorText?.let {
                Spacer(Modifier.height(16.dp))
                Text(it, color = MaterialTheme.colorScheme.error)
            }
        }
    }

    editing?.let { server ->
        ServerEditDialog(
            initial = server,
            onDismiss = { editing = null },
            onSave = {
                viewModel.saveServer(it)
                editing = null
            },
        )
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("No servers yet", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Tap + to add your first Mopidy server.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ServerRow(
    server: Server,
    isConnected: Boolean,
    isConnecting: Boolean,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = !isConnecting && !isConnected, onClick = onConnect),
        colors = if (isConnected) {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        } else {
            CardDefaults.cardColors()
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(server.displayName, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    "${if (server.secure) "wss" else "ws"}://${server.host}:${server.port}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isConnected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            when {
                isConnecting -> {
                    // Match the 48dp IconButton footprint so the row height
                    // (and the list/header layout) doesn't jump while connecting.
                    Box(
                        modifier = Modifier.size(48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    }
                }
                // Connected: no edit/delete - just a Disconnect action.
                isConnected -> {
                    IconButton(onClick = onDisconnect) {
                        Icon(Icons.Filled.LinkOff, contentDescription = "Disconnect")
                    }
                }
                else -> {
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Filled.Edit, contentDescription = "Edit")
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete")
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerEditDialog(
    initial: Server,
    onDismiss: () -> Unit,
    onSave: (Server) -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var host by remember { mutableStateOf(initial.host) }
    var port by remember { mutableStateOf(initial.port.toString()) }
    var path by remember { mutableStateOf(initial.path) }
    var secure by remember { mutableStateOf(initial.secure) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.host.isBlank()) "Add server" else "Edit server") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Host or IP") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit) },
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text("WebSocket path") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = secure, onCheckedChange = { secure = it })
                    Spacer(Modifier.height(0.dp).padding(end = 8.dp))
                    Text("Use TLS (wss://)")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initial.copy(
                            name = name.trim(),
                            host = host.trim(),
                            port = port.toIntOrNull() ?: Server.DEFAULT_PORT,
                            path = path.ifBlank { Server.DEFAULT_PATH },
                            secure = secure,
                        )
                    )
                },
                enabled = host.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
