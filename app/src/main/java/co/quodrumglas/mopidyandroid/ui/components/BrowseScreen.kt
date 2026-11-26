package co.quodrumglas.mopidyandroid.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import co.quodrumglas.mopidyandroid.data.model.Ref
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The generic browse screen shared by Library, Search and Playlists. It owns
 * everything the three had in common: the header with up-navigation and
 * append/replace, the loading / error / empty states, the one-shot status
 * toast, pull-to-refresh, per-level scroll memory, and the lazy cover-art /
 * detail resolution for the currently visible track rows. Each tab's view model
 * supplies a [BrowseConfig] that fills in the content and the available actions.
 *
 * [levelKey] identifies the current navigation level: when it grows the list
 * snaps to the top (the parent's position is remembered), and when it shrinks
 * the parent's position is restored. [contentKey] covers content that is replaced
 * without a level change (Search opening a drill from inside a drill): a new
 * key snaps the list to the top. [message] / [onConsumeMessage] drive the
 * status toast.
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
    contentKey: Any? = null,
) {
    val revealController = rememberRevealController()
    val listState = rememberLazyListState()
    val isEmpty = config.sections.all { it.refs.isEmpty() }

    // One-shot status toast.
    val context = LocalContext.current
    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            onConsumeMessage()
        }
    }

    // Per-level scroll memory. Descending saves the parent's position and starts
    // the child at the top; going up restores the parent, and the position of the
    // level we leave is forgotten. This runs as a SideEffect that calls
    // requestScrollToItem, which is applied at the next measure: the list is
    // already at the right place on the first frame, with no visible jump.
    val memory = remember { ScrollMemory(levelKey, contentKey) }
    SideEffect {
        if (levelKey > memory.level) {
            memory.saved.addLast(listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset)
            memory.pending = null
            listState.requestScrollToItem(0)
        } else if (levelKey < memory.level) {
            // Going up may skip levels (jump to root): restore the last one popped.
            var target = 0 to 0
            repeat(memory.level - levelKey) {
                target = memory.saved.removeLastOrNull() ?: (0 to 0)
            }
            memory.pending = target
        } else if (contentKey != memory.content) {
            // New content at the same level (one drill replaced by another).
            listState.requestScrollToItem(0)
        }
        memory.level = levelKey
        memory.content = contentKey
        // Apply the restore as soon as the level's content is actually present.
        memory.pending?.let { target ->
            if (!config.isLoading && !isEmpty) {
                listState.requestScrollToItem(target.first, target.second)
                memory.pending = null
            }
        }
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

    Column(modifier = modifier) {
        if (config.canGoUp || config.alwaysShowHeader) {
            BrowseHeader(config)
        }
        val refresh = config.onRefresh
        if (refresh != null) {
            PullToRefreshBox(
                // Only show the refresh wheel for an actual refresh (content
                // already present); the centered spinner covers the first load.
                isRefreshing = config.isLoading && !isEmpty,
                onRefresh = refresh,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                BrowseBody(config, isEmpty, listState, trackVertical, navVertical, revealController)
            }
        } else {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                BrowseBody(config, isEmpty, listState, trackVertical, navVertical, revealController)
            }
        }
    }
}

/**
 * Remembers where the user was at each navigation level so a go-up can restore
 * it. Plain (non-observable) state on purpose: it is only read and written from
 * a SideEffect and must not trigger recomposition.
 */
private class ScrollMemory(var level: Int, var content: Any?) {
    val saved = ArrayDeque<Pair<Int, Int>>()
    var pending: Pair<Int, Int>? = null
}

@Composable
private fun BoxScope.BrowseBody(
    config: BrowseConfig,
    isEmpty: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState,
    trackVertical: Int,
    navVertical: Int,
    revealController: RevealController,
) {
    when {
        config.isLoading && isEmpty -> {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        config.error != null -> {
            // Scrollable so pull-to-refresh still works with nothing to list.
            Box(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = config.error,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        isEmpty -> {
            Box(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = config.emptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        else -> {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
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
        config.onAppendAll?.let { append ->
            IconButton(onClick = append) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                    contentDescription = "Append all tracks to queue",
                )
            }
        }
        config.onReplaceAll?.let { replace ->
            IconButton(onClick = replace) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Replace queue and play all",
                )
            }
        }
        config.headerActions()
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
            controller = revealController,
            rowKey = ref.uri,
            onAddToQueue = config.onAddNavToQueue?.let { add -> { add(ref) } },
            onReplaceQueue = config.onReplaceQueueWithNav?.let { replace -> { replace(ref) } },
            onDelete = config.onDeleteNav?.let { delete -> { delete(ref) } },
        )
    }
}
