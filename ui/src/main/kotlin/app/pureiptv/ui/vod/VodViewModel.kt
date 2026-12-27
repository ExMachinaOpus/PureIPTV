package app.pureiptv.ui.vod

import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import app.pureiptv.core.data.db.PosterRow
import app.pureiptv.core.data.library.BrowseRepository
import app.pureiptv.core.data.library.Progress
import app.pureiptv.core.data.library.UserRepository
import app.pureiptv.core.data.library.VodGroup
import app.pureiptv.core.data.library.VodKind
import app.pureiptv.core.data.library.VodSort
import app.pureiptv.core.model.ItemKeys
import app.pureiptv.ui.components.FocusMemory
import app.pureiptv.ui.components.MIN_ENTRIES_TO_SORT
import app.pureiptv.ui.components.sortLanguages
import app.pureiptv.ui.components.uiLocale
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import app.pureiptv.core.data.db.GroupCount
import app.pureiptv.core.data.library.NO_LANGUAGE


/** Film/series languages and the order they are in: one value, so the sort tile and the list agree. */
data class LanguageList(val items: List<GroupCount>, val byName: Boolean) {
    /** Enough languages for the sort tile. */
    val sortable: Boolean get() = items.size > MIN_ENTRIES_TO_SORT
}

/** Which posters: group, free-text filter and order. */
data class PageKey(val group: String, val filter: String, val sort: VodSort)

class PosterPages(val key: PageKey, val items: Flow<PagingData<PosterRow>>)

/** Movies or Series tab: groups on the left (continue, favorites, recent, categories), posters on the right. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel(assistedFactory = VodViewModel.Factory::class)
class VodViewModel @AssistedInject constructor(
    @Assisted val kind: VodKind,
    private val browse: BrowseRepository,
    private val user: UserRepository,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(kind: VodKind): VodViewModel
    }

    val groupFocus = FocusMemory()
    val itemFocus = FocusMemory()

    val languageFocus = FocusMemory()

    private val gridStates = HashMap<String, androidx.compose.foundation.lazy.grid.LazyGridState>()

    /** Scroll position per list (language, category, sort, filter): each keeps its own. */
    fun gridState(key: String) = gridStates.getOrPut(key) { androidx.compose.foundation.lazy.grid.LazyGridState() }

    /** A poster was opened: returning from its details goes back to the full-width posters. */
    var openedDetails = false

    private val chosen = MutableStateFlow<VodGroup?>(null)

    /** Chosen language; null = all languages (the default: nothing is hidden). */
    private val _language = MutableStateFlow<String?>(null)

    /**
     * Languages with titles, in the order picked with the sort tile (shared with Live TV's countries):
     * the device language first and then the most titles, or A–Z. Null until loaded.
     */
    val languages: StateFlow<LanguageList?> = combine(browse.vodLanguages(kind), user.groupsByName, snapshotFlow { uiLocale }) { list, byName, locale ->
        LanguageList(sortLanguages(list, byName, locale, NO_LANGUAGE), byName)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Effective language: falls back to all languages when the chosen one is gone (source turned off). */
    val language: StateFlow<String?> = combine(_language, languages) { chosen, all ->
        chosen?.takeIf { c -> all?.items.orEmpty().any { it.key == c } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun toggleLanguageOrder() {
        viewModelScope.launch { user.toggleGroupsByName() }
    }

    /** Switching language only filters what is already loaded, so the list follows the focus at once. */
    val groups: StateFlow<List<VodGroup>?> = combine(browse.vodGroups(kind), language, languages) { all, code, known ->
        // Null until the languages are in too: the two lists appear together.
        known?.let { all.of(code, it.items) }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun selectLanguage(code: String?) {
        if (language.value == code) return
        _language.value = code
        chosen.value = null
    }

    val group: StateFlow<VodGroup?> = combine(chosen, groups) { c, all ->
        when {
            all.isNullOrEmpty() -> c
            c != null && all.contains(c) -> c
            // Categories are data classes with counts: match by id when the count changed.
            c is VodGroup.Category -> all.firstOrNull { it is VodGroup.Category && it.id == c.id } ?: all.first()
            // Start on a real list: "Recently added" (or "All films" / "All <language>"),
            // not the personal shelves, which may hold a single title.
            else -> all.firstOrNull { it !is VodGroup.ContinueWatching && it !is VodGroup.Favorites } ?: all.first()
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Free-text filter for the current grid; cleared when another group is picked. */
    private val _filter = MutableStateFlow("")
    val filter: StateFlow<String> = _filter

    private val _sort = MutableStateFlow(VodSort.RecentlyAdded)
    val sort: StateFlow<VodSort> = _sort

    private val stableGroup = group.filterNotNull().distinctUntilChanged { a, b -> a.stableId() == b.stableId() }

    /** The list the screen should show. While [pages] is still for another one, its posters are loading. */
    val pageKey: StateFlow<PageKey?> = combine(group, _filter, _sort) { g, f, s -> g?.let { PageKey(it.stableId(), f, s) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** A new [PosterPages] per list, so the posters of the previous list never pass for the new one's. */
    val pages: StateFlow<PosterPages?> = combine(stableGroup.debounce(150), _filter.debounce(250), _sort) { g, f, s -> Triple(g, f, s) }
        .transformLatest { (g, f, s) ->
            // Cached for as long as this list is the current one (survives the trip to a details page).
            coroutineScope { emit(PosterPages(PageKey(g.stableId(), f, s), browse.vodItems(kind, g, f, s).cachedIn(this))) }
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    /**
     * The posters of the current selection aren't in [pages] yet. For key handling: a key pressed right
     * after another arrives before the screen has redrawn, when what it shows is still the old list.
     */
    val listPending: Boolean get() = pages.value?.key != pageKey.value

    fun setFilter(text: String) {
        _filter.value = text
    }

    fun nextSort() {
        _sort.value = VodSort.entries[(_sort.value.ordinal + 1) % VodSort.entries.size]
    }

    /** Resume progress for movie posters. */
    val progress: StateFlow<Map<String, Progress>> = user.progressWithPrefix(ItemKeys.MOVIE_PREFIX)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun select(group: VodGroup) {
        if (chosen.value?.stableId() != group.stableId()) _filter.value = ""
        chosen.value = group
    }
}

fun VodGroup.stableId(): String = when (this) {
    is VodGroup.Category -> "cat:$id"
    is VodGroup.Language -> "lang:$code"
    else -> toString()
}
