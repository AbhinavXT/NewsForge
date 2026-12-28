package com.abhinavxt.newsforge.ui.home

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.home.HomeDividends
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomeList
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.data.HomeAccount
import com.abhinavxt.newsforge.data.HomeIndex
import com.abhinavxt.newsforge.data.HomeListState
import com.abhinavxt.newsforge.data.HomePinQuote
import com.abhinavxt.newsforge.data.HomePreferences
import com.abhinavxt.newsforge.data.HomeRead
import com.abhinavxt.newsforge.data.HomeRepository
import com.abhinavxt.newsforge.data.IpoBoardResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A few words about the last pull. */
class HomeMessage(val text: String, val error: Boolean)

/** The list tabs the layout shows, in order. */
internal fun HomeLayout.shownLists(): List<HomeList> =
    HomeLayout.visible(lists, HomePreferences.LIST_IDS).mapNotNull(HomeList::byId)

/**
 * The home page's state. Every flow asks for data only while the screen collects it, so a section
 * that is switched off, or a list tab that is not the selected one, costs nothing.
 *
 * A read that fails is reported and retried by [HomeRepository] in what it emits; nothing is
 * caught or retried again here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
    private val repository: HomeRepository,
    private val preferences: HomePreferences,
    named: Flow<List<NamedList>>,
    private val saved: SavedStateHandle,
    scope: CoroutineScope? = null,
) : ViewModel() {
    private val work: CoroutineScope = scope ?: viewModelScope

    /** Null until the stored layout has been read. */
    val layout: StateFlow<HomeLayout?> = preferences.current

    init {
        // Collecting is what reads the stored layout.
        work.launch { preferences.layout.catch { }.collect { } }
    }

    /** The list tab shown: the one last chosen while it is still switched on, else the first. */
    val selectedList: StateFlow<HomeList?> = combine(layout, saved.getStateFlow(LIST_KEY, "")) { layout, id ->
        val shown = layout?.shownLists().orEmpty()
        shown.firstOrNull { it.id == id } ?: shown.firstOrNull()
    }.distinctUntilChanged().held(null)

    val named: StateFlow<List<NamedList>> = named.catch { }.held(emptyList())
    val indices: StateFlow<List<HomeIndex>> = repository.indices().held(emptyList())
    val account: StateFlow<HomeAccount?> = repository.account().held<HomeAccount?>(null)

    val pinned: StateFlow<Map<String, HomePinQuote>> = repository.pinned().held(emptyMap())

    /** May still be of the tab just left; the screen compares [HomeListState.list]. */
    val list: StateFlow<HomeListState?> = selectedList.flatMapLatest { chosen ->
        if (chosen == null) flowOf(null) else repository.list(chosen)
    }.held(null)

    val ipos: StateFlow<HomeRead<IpoBoardResult>> = repository.ipos().held(HomeRead())
    val earnings: StateFlow<HomeRead<List<UpcomingEvent>>> = repository.earnings().held(HomeRead())
    val economy: StateFlow<List<UpcomingEvent>?> = repository.economy().held<List<UpcomingEvent>?>(null)

    val dividends: StateFlow<HomeRead<HomeDividends>> = repository.dividends().held(HomeRead())

    private val refreshingState = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = refreshingState.asStateFlow()

    private val messageState = MutableStateFlow<HomeMessage?>(null)

    /** How the last pull went, for a few seconds. */
    val message: StateFlow<HomeMessage?> = messageState.asStateFlow()

    fun selectList(list: HomeList) {
        saved[LIST_KEY] = list.id
    }

    fun refresh() {
        if (refreshingState.value) return
        refreshingState.value = true
        work.launch {
            val problem = try {
                repository.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "Could not refresh"
            } finally {
                refreshingState.value = false
            }
            val said = HomeMessage(problem ?: "Updated", error = problem != null)
            messageState.value = said
            delay(if (said.error) MESSAGE_MS else UPDATED_MS)
            // Only this pull's own message: a later one has its own time to run.
            messageState.update { if (it === said) null else it }
        }
    }

    fun update(change: (HomeLayout) -> HomeLayout) = preferences.update(change)

    fun reset() = preferences.reset()

    /** Kept while collected and briefly after, so that nothing is asked for while the page is not on screen. */
    private fun <T> Flow<T>.held(initial: T): StateFlow<T> = stateIn(work, SharingStarted.WhileSubscribed(KEEP_MS), initial)

    companion object {
        private const val LIST_KEY = "home.list"
        private const val KEEP_MS = 5_000L
        private const val MESSAGE_MS = 5_000L
        private const val UPDATED_MS = 2_500L

        fun factory(repository: HomeRepository, preferences: HomePreferences, named: Flow<List<NamedList>>): ViewModelProvider.Factory =
            viewModelFactory { initializer { HomeViewModel(repository, preferences, named, createSavedStateHandle()) } }
    }
}
