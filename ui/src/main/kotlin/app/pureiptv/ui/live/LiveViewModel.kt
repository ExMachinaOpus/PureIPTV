package app.pureiptv.ui.live

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import app.pureiptv.core.data.db.ChannelRow
import app.pureiptv.core.data.db.GroupCount
import app.pureiptv.core.data.library.BrowseRepository
import app.pureiptv.core.data.library.LiveFilter
import app.pureiptv.core.data.library.LiveGroup
import app.pureiptv.core.data.library.LiveRegions
import app.pureiptv.core.data.library.UserRepository
import app.pureiptv.ui.components.FocusMemory
import app.pureiptv.ui.components.MIN_ENTRIES_TO_SORT
import app.pureiptv.ui.components.sortRegions
import app.pureiptv.ui.components.uiLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

/** The channels of [key]. */
class ChannelPages(val key: LiveFilter, val items: Flow<PagingData<ChannelRow>>)

data class GroupItem(val group: LiveGroup, val count: Int)

/**
 * A group list and the order it is in: one value, so the sort tile's label and the list always agree.
 * [sortable]: enough countries/languages for the sort tile ([MIN_ENTRIES_TO_SORT]).
 */
data class GroupList(val items: List<GroupItem>, val byName: Boolean, val sortable: Boolean)

/**
 * The group lists of Live TV and the guide: Favourites, Recent, ([all] channels,) then countries and
 * languages in the order the user picked (see [sortRegions]). Re-sorted when the interface language
 * changes, since A–Z follows the names shown.
 */
internal fun groupItems(browse: BrowseRepository, user: UserRepository, liveRegions: Flow<LiveRegions>, all: Boolean): Flow<GroupList> = combine(
    liveRegions.map { it.regions },
    browse.favoriteChannels().map { it.size },
    browse.recentChannels().map { it.size },
    user.groupsByName,
    snapshotFlow { uiLocale },
) { regions, favorites, recent, byName, locale ->
    val items = buildList {
        if (favorites > 0) add(GroupItem(LiveGroup.Favorites, favorites))
        if (recent > 0) add(GroupItem(LiveGroup.Recent, recent))
        if (all) add(GroupItem(LiveGroup.All, regions.sumOf { it.count }))
        sortRegions(regions, byName, locale).forEach { add(GroupItem(LiveGroup.Region(it.key), it.count)) }
    }
    GroupList(items, byName, sortable = regions.size > MIN_ENTRIES_TO_SORT)
}

/**
 * Live TV browsing: group (favorites, recent, country/language) -> genre -> channels.
 * Selection follows focus on TV, so lists update while the user moves; genres come from memory and
 * follow at once, the channel query is debounced so fast scrolling through countries doesn't run a query per step.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class LiveViewModel @Inject constructor(
    private val browse: BrowseRepository,
    private val user: UserRepository,
) : ViewModel() {

    val channelFocus = FocusMemory()
    val groupFocus = FocusMemory()

    private val chosenGroup = MutableStateFlow<LiveGroup?>(null)
    private val chosenGenre = MutableStateFlow<String?>(null)

    private val regions: StateFlow<LiveRegions?> = browse.liveRegions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Null until loaded. */
    val groups: StateFlow<GroupList?> = groupItems(browse, user, regions.filterNotNull(), all = false)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The selected group; defaults to Favorites, else the device's country, else the biggest group
     * (never Recent: "Recently watched" is a shortcut, not a place to start browsing). Not simply the
     * first entry, which in A–Z order would be whatever country starts with A.
     */
    val group: StateFlow<LiveGroup?> = combine(chosenGroup, groups) { chosen, list ->
        val all = list?.items
        val home = LiveGroup.Region(Locale.getDefault().country)
        when {
            all.isNullOrEmpty() -> chosen
            chosen != null && all.any { it.group == chosen } -> chosen
            else -> all.firstOrNull { it.group == LiveGroup.Favorites }?.group
                ?: all.firstOrNull { it.group == home }?.group
                ?: all.filter { it.group is LiveGroup.Region && it.group.code.isNotEmpty() }.maxByOrNull { it.count }?.group
                ?: (all.firstOrNull { it.group != LiveGroup.Recent } ?: all.first()).group
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Genres of the selected region; empty when there is nothing to choose. */
    val genres: StateFlow<List<GroupCount>> = combine(group, regions) { g, all ->
        (g as? LiveGroup.Region)?.let { all?.genres(it.code) }?.takeIf { it.size > 1 }.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val genre: StateFlow<String?> = combine(chosenGenre, genres) { chosen, all ->
        chosen?.takeIf { c -> all.any { it.key == c } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The list the screen should show. While [pages] is still for another one, its channels are loading. */
    val filter: StateFlow<LiveFilter?> = combine(group, genre) { g, genre -> g?.let { LiveFilter(it, genre) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** A new [ChannelPages] per list, so the channels of the previous list never pass for the new one's. */
    val pages: StateFlow<ChannelPages?> = filter.filterNotNull().debounce(120).distinctUntilChanged()
        .transformLatest { f ->
            // Cached for as long as this list is the current one (survives the trip to the player).
            coroutineScope { emit(ChannelPages(f, browse.channels(f).cachedIn(this))) }
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    /**
     * The channels of the current selection aren't in [pages] yet. For key handling: a key pressed right
     * after another arrives before the screen has redrawn, when what it shows is still the old list.
     */
    val listPending: Boolean get() = pages.value?.key != filter.value

    val favoriteKeys: StateFlow<Set<String>> = user.favoriteKeys.map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    fun selectGroup(group: LiveGroup) {
        if (chosenGroup.value == group) return
        chosenGroup.value = group
        chosenGenre.value = null
    }

    fun toggleGroupOrder() {
        viewModelScope.launch { user.toggleGroupsByName() }
    }

    fun selectGenre(genre: String?) {
        chosenGenre.value = genre
    }
}
