package app.pureiptv.ui.live

import app.pureiptv.ui.components.PureDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.paging.LoadState
import androidx.paging.PagingData
import kotlinx.coroutines.flow.emptyFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import app.pureiptv.core.data.db.ChannelRow
import app.pureiptv.core.data.library.LiveFilter
import app.pureiptv.core.data.library.LiveGroup
import app.pureiptv.core.model.ItemKeys
import app.pureiptv.core.model.Quality
import app.pureiptv.ui.R
import app.pureiptv.ui.components.ChannelLogo
import app.pureiptv.ui.components.ListTile
import app.pureiptv.ui.components.LoadingHint
import app.pureiptv.ui.components.Tile
import app.pureiptv.ui.components.badge
import app.pureiptv.ui.components.formatted
import app.pureiptv.ui.components.genreLabel
import app.pureiptv.ui.components.isTv
import app.pureiptv.ui.components.label
import app.pureiptv.ui.components.regionName
import app.pureiptv.ui.components.rememberFocus
import app.pureiptv.ui.components.restoringFocus
import app.pureiptv.ui.components.GroupOrderTile
import app.pureiptv.ui.components.rememberListEntry

private val NO_PAGES = emptyFlow<PagingData<ChannelRow>>()

/** A channel list and what it lists. */
private class ShownChannels(val filter: LiveFilter, val items: LazyPagingItems<ChannelRow>)

/** The list that was loaded last; plain, since it only changes along with what the screen reads anyway. */
private class LoadedChannels {
    var last: ShownChannels? = null
}

/** Live TV tab. TV: three columns (group | genre | channels). Touch: pickers on top of the list. */
@Composable
fun LiveScreen(
    onPlay: (channelId: Long, filter: LiveFilter) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LiveViewModel = hiltViewModel(),
) {
    val groupList by viewModel.groups.collectAsStateWithLifecycle()
    val groups = groupList?.items
    val group by viewModel.group.collectAsStateWithLifecycle()
    val genres by viewModel.genres.collectAsStateWithLifecycle()
    val genre by viewModel.genre.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val favorites by viewModel.favoriteKeys.collectAsStateWithLifecycle()
    val pages by viewModel.pages.collectAsStateWithLifecycle()
    val items = (pages?.items ?: NO_PAGES).collectAsLazyPagingItems()
    // The channels of the chosen list aren't here yet. Not true while an import or the guide's clock
    // refreshes a list that is already showing: that one stays on screen.
    val loadingChannels = pages == null || pages?.key != filter || (items.itemCount == 0 && items.loadState.refresh is LoadState.Loading)
    var channelsFocused by remember { mutableStateOf(false) }
    val loaded = remember { LoadedChannels() }
    if (!loadingChannels) loaded.last = pages?.let { ShownChannels(it.key, items) }
    // Never the previous list's channels while the new ones load: they would pass for the new list.
    // Except with focus among them (an import changed the default group): removing them would drop it.
    val channels = loaded.last.takeIf { !loadingChannels || channelsFocused }

    val play: (Long) -> Unit = { id ->
        channels?.let {
            viewModel.channelFocus.markForRestore()
            onPlay(id, it.filter)
        }
    }

    if (groups?.isEmpty() == true) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.live_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    if (isTv) {
        // Moving into a column lands on its selected entry, never on whatever is geometrically next
        // (which would silently change the selection, since selection follows focus).
        val selectedGroupFocus = remember { FocusRequester() }
        val selectedGenreFocus = remember { FocusRequester() }
        val channelsFocus = remember { FocusRequester() }
        // Right pressed while the channels load: there is nothing to focus yet, so go there once there is.
        var enterWhenLoaded by remember { mutableStateOf(false) }
        LaunchedEffect(loadingChannels, pages, enterWhenLoaded) {
            if (!loadingChannels && enterWhenLoaded) {
                withFrameNanos { } // the list is placed now
                if (viewModel.listPending) return@LaunchedEffect // still the old one
                enterWhenLoaded = false
                runCatching { channelsFocus.requestFocus() }
            }
        }
        val towardsChannels = if (LocalLayoutDirection.current == LayoutDirection.Rtl) Key.DirectionLeft else Key.DirectionRight
        val waitForChannels: (KeyEvent) -> Boolean = { event ->
            if (event.type == KeyEventType.KeyDown) {
                enterWhenLoaded = (loadingChannels || viewModel.listPending) && event.key == towardsChannels
                enterWhenLoaded
            } else {
                false
            }
        }
        Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LazyColumn(
                Modifier.width(250.dp).fillMaxHeight().enterOn(selectedGroupFocus)
                    // Only without genres in between. Asks the ViewModel: see listPending.
                    .onPreviewKeyEvent { viewModel.genres.value.isEmpty() && waitForChannels(it) },
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                if (groups == null) item(key = "loading") { LoadingHint(Modifier.fillMaxWidth().padding(top = 48.dp)) }
                // Above the groups, so it's one Up away from the top and never between them. Focusing it
                // doesn't change the selection; the group keys keep the selected one in place when re-sorted.
                groupList?.takeIf { it.sortable }?.let { list -> item(key = "order") { GroupOrderTile(list.byName, viewModel::toggleGroupOrder) } }
                items(groups.orEmpty(), key = { it.group.toString() }) { item ->
                    ListTile(
                        text = item.group.label(),
                        trailing = item.count.formatted(),
                        selected = item.group == group,
                        onClick = { viewModel.selectGroup(item.group) },
                        onFocused = { viewModel.selectGroup(item.group) },
                        modifier = Modifier.rememberFocus(viewModel.groupFocus, item.group.toString())
                            .then(if (item.group == group) Modifier.focusRequester(selectedGroupFocus) else Modifier),
                    )
                }
            }
            if (genres.isNotEmpty()) {
                LazyColumn(
                    Modifier.width(190.dp).fillMaxHeight().enterOn(selectedGenreFocus).onPreviewKeyEvent(waitForChannels),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    item(key = "all") {
                        ListTile(
                            genreLabel(null),
                            onClick = { viewModel.selectGenre(null) },
                            selected = genre == null,
                            onFocused = { viewModel.selectGenre(null) },
                            modifier = if (genre == null) Modifier.focusRequester(selectedGenreFocus) else Modifier,
                        )
                    }
                    // Position keys: see ChannelList.
                    itemsIndexed(genres, key = { i, _ -> "g$i" }) { _, g ->
                        ListTile(
                            genreLabel(g.key),
                            trailing = g.count.formatted(),
                            selected = genre == g.key,
                            onClick = { viewModel.selectGenre(g.key) },
                            onFocused = { viewModel.selectGenre(g.key) },
                            modifier = if (genre == g.key) Modifier.focusRequester(selectedGenreFocus) else Modifier,
                        )
                    }
                }
            }
            if (channels != null) {
                ChannelList(
                    channels, favorites, viewModel, play,
                    modifier = Modifier.weight(1f).onFocusChanged { channelsFocused = it.hasFocus }.focusRequester(channelsFocus),
                )
            } else if (groups != null) {
                LoadingHint(Modifier.weight(1f).fillMaxHeight())
            }
        }
    } else {
        TouchLive(groups.orEmpty(), groupList?.takeIf { it.sortable }?.byName, group, genres.map { it.key }, genre, viewModel, channels, favorites, play, modifier)
    }
}

@Composable
private fun ChannelList(
    shown: ShownChannels,
    favorites: Set<String>,
    viewModel: LiveViewModel,
    play: (Long) -> Unit,
    modifier: Modifier,
) {
    val channels = shown.items
    val filterKey = shown.filter
    val showRegion = filterKey.group !is LiveGroup.Region
    // Each country/genre list keeps its own scroll position (a newly picked one starts at the top).
    val listState = key(filterKey) { rememberLazyListState() }
    StickToTopUntilScrolled(listState, channels, key = filterKey)
    val entry = rememberListEntry(listState, filterKey)
    LazyColumn(
        modifier.fillMaxHeight().enterOn(entry.requester),
        state = listState,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        // Keyed by position: this list is replaced when the country/genre changes, possibly right after
        // focus entered it. A position key keeps the focused slot alive across the swap (an id key
        // would remove it and drop focus out of the screen, to the tab row).
        items(channels.itemCount) { i ->
            val c = channels[i] ?: return@items
            ChannelTile(
                channel = c,
                favorite = ItemKeys.channel(c.identityKey) in favorites,
                onClick = { play(c.id) },
                supporting = listOfNotNull(if (showRegion) regionName(c.region) else null, c.nowTitle).joinToString("  ·  ").ifEmpty { null },
                modifier = with(entry) { Modifier.rememberFocus(viewModel.channelFocus, c.id).entryItem(i) },
            )
        }
    }
}

@Composable
fun ChannelTile(channel: ChannelRow, favorite: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, supporting: String? = null) {
    val quality = Quality.entries.getOrElse(channel.bestQuality) { Quality.Unknown }.badge()
    ListTile(
        text = channel.name,
        onClick = onClick,
        modifier = modifier,
        supporting = supporting,
        trailing = listOfNotNull(if (favorite) "★" else null, quality).joinToString("  ").ifEmpty { null },
        leading = { ChannelLogo(channel.logo, channel.name) },
    )
}

@Composable
private fun TouchLive(
    groups: List<GroupItem>,
    /** Null: too few groups for the sort tile. */
    groupsByName: Boolean?,
    group: LiveGroup?,
    genres: List<String>,
    genre: String?,
    viewModel: LiveViewModel,
    /** Null while loading. */
    shown: ShownChannels?,
    favorites: Set<String>,
    play: (Long) -> Unit,
    modifier: Modifier,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Tile(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { _ ->
            Text(
                (group?.label() ?: "") + "  ▾",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        if (genres.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Chip(genreLabel(null), genre == null) { viewModel.selectGenre(null) } }
                items(genres) { g -> Chip(genreLabel(g), genre == g) { viewModel.selectGenre(g) } }
            }
        }
        if (shown == null) {
            LoadingHint(Modifier.weight(1f).fillMaxWidth())
            return@Column
        }
        val channels = shown.items
        val listState = key(shown.filter) { rememberLazyListState() }
        StickToTopUntilScrolled(listState, channels, key = shown.filter)
        LazyColumn(Modifier.weight(1f), state = listState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Position keys: see ChannelList.
            items(channels.itemCount) { i ->
                val c = channels[i] ?: return@items
                ChannelTile(c, ItemKeys.channel(c.identityKey) in favorites, onClick = { play(c.id) }, supporting = c.nowTitle)
            }
        }
    }
    if (picking) {
        PureDialog(onDismissRequest = { picking = false }) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(0.8f)) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (groupsByName != null) item(key = "order") { GroupOrderTile(groupsByName, viewModel::toggleGroupOrder) }
                    items(groups, key = { it.group.toString() }) { item ->
                        ListTile(
                            item.group.label(),
                            trailing = item.count.formatted(),
                            selected = item.group == group,
                            onClick = {
                                viewModel.selectGroup(item.group)
                                picking = false
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Tile(onClick, selected = selected, shape = androidx.compose.foundation.shape.RoundedCornerShape(50)) { _ ->
        Text(text, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
    }
}

/** Focus entering this container goes to [target] (the selected entry), unless an item is getting its focus back. */
fun Modifier.enterOn(target: FocusRequester): Modifier = focusProperties {
    onEnter = { if (!restoringFocus) target.requestFocus() }
}

/**
 * Lists reorder while a source imports (rankings are computed at the end). LazyColumn keeps its
 * first visible item in place, which would leave the list scrolled; stay at the top until the user
 * (or remote focus) actually scrolls.
 */
@Composable
fun StickToTopUntilScrolled(state: LazyListState, items: LazyPagingItems<*>, key: Any?) {
    var userScrolled by rememberSaveable(key) { mutableStateOf(false) }
    LaunchedEffect(state.isScrollInProgress) { if (state.isScrollInProgress) userScrolled = true }
    val refresh = items.loadState.refresh
    LaunchedEffect(refresh, items.itemCount, key) {
        if (!userScrolled && refresh is LoadState.NotLoading && items.itemCount > 0) state.scrollToItem(0)
    }
}
