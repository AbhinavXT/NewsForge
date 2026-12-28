package com.abhinavxt.newsforge.ui.home

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomeList
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.data.HomeAccount
import com.abhinavxt.newsforge.data.HomeIndex
import com.abhinavxt.newsforge.data.HomeListState
import com.abhinavxt.newsforge.data.HomePreferences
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
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A part of the page that reads on its own, and so can fail on its own. */
enum class HomePart { INDICES, ACCOUNT, LIST, IPOS, EARNINGS, ECONOMY }

/** The list tabs the layout shows, in order. */
internal fun HomeLayout.shownLists(): List<HomeList> =
    HomeLayout.visible(lists, HomePreferences.LIST_IDS).mapNotNull(HomeList::byId)

/**
 * The home page's state. Every flow asks for data only while the screen collects it, so a section
 * that is switched off, or a list tab that is not the selected one, costs nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
    private val repository: HomeRepository,
    private val preferences: HomePreferences,
    named: Flow<List<NamedList>>,
    private val saved: SavedStateHandle,
    scope: CoroutineScope? = null,
    private val retryMillis: Long = RETRY_MS,
) : ViewModel() {
    private val work: CoroutineScope = scope ?: viewModelScope

    private val failedState = MutableStateFlow<Set<HomePart>>(emptySet())

    /** The parts whose last read failed: they keep what they showed and are tried again. */
    val failed: StateFlow<Set<HomePart>> = failedState.asStateFlow()

    private val current = MutableStateFlow<HomeLayout?>(null)

    /** Null until the stored layout has been read. */
    val layout: StateFlow<HomeLayout?> = current.asStateFlow()

    init {
        work.launch { preferences.layout.catch { }.collect { current.value = it } }
    }

    /** The list tab shown: the one last chosen while it is still switched on, else the first. */
    val selectedList: StateFlow<HomeList?> = combine(current, saved.getStateFlow(LIST_KEY, "")) { layout, id ->
        val shown = layout?.shownLists().orEmpty()
        shown.firstOrNull { it.id == id } ?: shown.firstOrNull()
    }.distinctUntilChanged().held(null)

    val named: StateFlow<List<NamedList>> = named.catch { }.held(emptyList())
    val indices: StateFlow<List<HomeIndex>> = repository.indices().guarded(HomePart.INDICES).held(emptyList())
    val account: StateFlow<HomeAccount?> = repository.account().guarded(HomePart.ACCOUNT).held<HomeAccount?>(null)

    /** May still be of the tab just left; the screen compares [HomeListState.list]. */
    val list: StateFlow<HomeListState?> = selectedList.flatMapLatest { chosen ->
        // A failure on the tab just left says nothing about this one.
        failedState.update { it - HomePart.LIST }
        if (chosen == null) flowOf(null) else repository.list(chosen).guarded(HomePart.LIST)
    }.held(null)

    val ipos: StateFlow<IpoBoardResult?> = repository.ipos().guarded(HomePart.IPOS).held(null)
    val earnings: StateFlow<List<UpcomingEvent>?> = repository.earnings().guarded(HomePart.EARNINGS).held<List<UpcomingEvent>?>(null)
    val economy: StateFlow<List<UpcomingEvent>?> = repository.economy().guarded(HomePart.ECONOMY).held<List<UpcomingEvent>?>(null)

    private val refreshingState = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = refreshingState.asStateFlow()

    private val messageState = MutableStateFlow<String?>(null)

    /** Why a refresh failed, for a few seconds. */
    val message: StateFlow<String?> = messageState.asStateFlow()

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
            messageState.value = problem
            if (problem != null) {
                delay(MESSAGE_MS)
                messageState.compareAndSet(problem, null)
            }
        }
    }

    fun update(change: (HomeLayout) -> HomeLayout) {
        val next = change(current.value ?: return)
        current.value = next
        preferences.save(next)
    }

    fun reset() = preferences.reset()

    /** A failure is noted against [part] and the flow started again; nothing of it is logged. */
    private fun <T> Flow<T>.guarded(part: HomePart): Flow<T> =
        onEach { failedState.update { it - part } }.retryWhen { cause, _ ->
            if (cause !is Exception) return@retryWhen false
            failedState.update { it + part }
            delay(retryMillis)
            true
        }

    /** Kept while collected and briefly after, so that nothing is asked for while the page is not on screen. */
    private fun <T> Flow<T>.held(initial: T): StateFlow<T> = stateIn(work, SharingStarted.WhileSubscribed(KEEP_MS), initial)

    companion object {
        private const val LIST_KEY = "home.list"
        private const val KEEP_MS = 5_000L
        private const val MESSAGE_MS = 5_000L
        private const val RETRY_MS = 30_000L

        fun factory(repository: HomeRepository, preferences: HomePreferences, named: Flow<List<NamedList>>): ViewModelProvider.Factory =
            viewModelFactory { initializer { HomeViewModel(repository, preferences, named, createSavedStateHandle()) } }
    }
}
