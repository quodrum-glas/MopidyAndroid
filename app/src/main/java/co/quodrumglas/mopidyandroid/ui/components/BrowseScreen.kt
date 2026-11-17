package co.quodrumglas.mopidyandroid.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import co.quodrumglas.mopidyandroid.data.model.Ref

/**
 * The generic browse screen shared by Library, Search and Playlists. It owns
 * everything the three had in common: the loading / error / empty shell, the
 * one-shot status toast, a pinned header with up-navigation and append/replace,
 * per-level scroll memory, and the lazy cover-art / detail resolution for the
 * currently visible track rows. Each tab's view model supplies a [BrowseConfig]
 * that fills in the content and the available actions.
 *
 * [levelKey] identifies the current navigation level: when it changes, the list
 * snaps to the top for a descent and restores the parent's position on a go-up.
 * [message] / [onConsumeMessage] drive the status toast.
 */
@OptIn(FlowPreview::class)
@Composable
fun BrowseScreen(
    config: BrowseConfig,
    levelKey: Int,
    message: String?,
    onConsumeMessage: () -> Unit,
    trackVertical: Int,
    navVertical: Int,
    modifier: Modifier = Modifier,
) {
    val revealController = rememberRevealController()
    val listState = rememberLazyListState()

    // One-shot status toast.
    val context = LocalContext.current
    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            onConsumeMessage()
        }
    }

    // Per-level scroll memory: push the parent's position on descend (child
    // starts at top), pop and restore it on go-up (child position forgotten).
    val scrollStack = remember { mutableStateListOf<Pair<Int, Int>>() }
    var prevLevel by remember { mutableStateOf(levelKey) }
    var pendingRestore by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val lastScroll = remember { mutableStateOf(0 to 0) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { lastScroll.value = it }
    }
    LaunchedEffect(levelKey) {
        when {
            levelKey > prevLevel -> {
                scrollStack.add(lastScroll.value)
                listState.scrollToItem(0)
            }
            levelKey < prevLevel -> {
                pendingRestore = if (scrollStack.isNotEmpty()) scrollStack.removeAt(scrollStack.lastIndex) else 0 to 0
            }
        }
        prevLevel = levelKey
    }
    LaunchedEffect(pendingRestore, config.sections, config.isLoading) {
        val target = pendingRestore ?: return@LaunchedEffect
        if (config.isLoading || config.sections.all { it.refs.isEmpty() }) return@LaunchedEffect
        listState.scrollToItem(target.first, target.second)
        pendingRestore = null
    }

    // Lazy resolve details + art for the visible TRACK rows only.
    LaunchedEffect(listState, config.sections) {
        val trackUris = config.sections
            .flatMap { it.refs }
            .filter { it.type == "track" }
            .map { it.uri }
            .toSet()
        snapshotFlow {
            // Keys are "section:index:uri"; strip the two leading segments to
            // recover the raw uri (uris contain colons, so only split twice).
            listState.layoutInfo.visibleItemsInfo
                .mapNotNull { it.key as? String }
                .map { it.substringAfter(':').substringAfter(':') }
        }
            .debounce(120)
            .distinctUntilChanged()
            .collect { keys ->
                val visible = keys.filter { it in trackUris }
                if (visible.isNotEmpty()) config.requestVisible(visible)
            }
    }

    Box(modifier = modifier) {
        when {
            config.isLoading && config.sections.all { it.refs.isEmpty() } -> {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
            config.error != null -> {
                Text(
                    text = config.error,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            config.sections.all { it.refs.isEmpty() } && config.title == null && !config.alwaysShowHeader -> {
                Text(
                    text = config.emptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            else -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (config.canGoUp || config.alwaysShowHeader) {
                        BrowseHeader(config)
                    }
                    BrowseList(config, listState, trackVertical, navVertical, revealController)
                }
            }
        }
    }
}

@Composable
private fun BrowseHeader(config: BrowseConfig) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = config.onUp, enabled = config.canGoUp) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
            )
        }
        Text(
            text = config.title.orEmpty(),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (config.onAppendAll != null) {
            IconButton(onClick = config.onAppendAll) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                    contentDescription = "Append all tracks to queue",
                )
            }
        }
        if (config.onReplaceAll != null) {
            IconButton(onClick = config.onReplaceAll) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Replace queue and play all",
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.BrowseList(
    config: BrowseConfig,
    listState: LazyListState,
    trackVertical: Int,
    navVertical: Int,
    revealController: RevealController,
) {
    val list: @Composable (Modifier) -> Unit = { mod ->
        LazyColumn(state = listState, modifier = mod) {
            config.sections.forEachIndexed { s, section ->
                if (section.header != null && section.refs.isNotEmpty()) {
                    item(key = "header:$s") {
                        Text(
                            text = section.header,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                itemsIndexed(
                    section.refs,
                    key = { i, ref -> "$s:$i:${ref.uri}" },
                ) { _, ref ->
                    BrowseRow(config, section, ref, trackVertical, navVertical, revealController)
                }
            }
        }
    }
    val refresh = config.onRefresh
    if (refresh != null) {
        PullToRefreshBox(
            // Only show the refresh wheel for an actual refresh (content already
            // present), not the initial load - the centered spinner covers that.
            isRefreshing = config.isLoading && config.sections.any { it.refs.isNotEmpty() },
            onRefresh = refresh,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            list(Modifier.fillMaxSize())
        }
    } else {
        list(Modifier.weight(1f).fillMaxWidth())
    }
}

@Composable
private fun BrowseRow(
    config: BrowseConfig,
    section: BrowseSection,
    ref: Ref,
    trackVertical: Int,
    navVertical: Int,
    revealController: RevealController,
) {
    if (ref.type == "track") {
        TrackRow(
            uri = ref.uri,
            name = ref.name,
            details = config.trackDetails[ref.uri],
            coverArtUrl = config.coverArt[ref.uri],
            controller = revealController,
            onTap = { config.onTapTrack(ref) },
            onPlayNow = { config.onPlayNow(ref) },
            onPlayNext = { config.onPlayNext(ref) },
            onAddToPlaylist = { config.onAddToPlaylist(ref) },
            onRemove = config.onRemoveTrack?.let { remove -> { remove(ref) } },
            onInfo = { config.onShowInfo(ref) },
            vertical = trackVertical,
        )
    } else {
        NavRow(
            name = ref.name ?: ref.uri,
            icon = section.iconFor(ref),
            onClick = { config.onEnter(ref) },
            vertical = navVertical,
        )
    }
}
