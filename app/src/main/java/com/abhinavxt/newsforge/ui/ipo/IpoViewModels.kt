package com.abhinavxt.newsforge.ui.ipo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.ipo.BidBookRow
import com.abhinavxt.newsforge.core.ipo.IpoBoard
import com.abhinavxt.newsforge.core.ipo.IpoCheck
import com.abhinavxt.newsforge.core.ipo.IpoChecks
import com.abhinavxt.newsforge.core.ipo.IpoDetail
import com.abhinavxt.newsforge.core.ipo.IpoStatus
import com.abhinavxt.newsforge.data.IpoBoardResult
import com.abhinavxt.newsforge.data.IpoRepository
import com.abhinavxt.newsforge.data.WebStory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Which issues the board shows. */
enum class IpoFilter(val label: String) {
    ALL("All"),
    MAINBOARD("Mainboard"),
    SME("SME"),
}

enum class IpoBoardTab(val label: String) { ISSUES("Issues"), NEWS("IPO news") }

data class IpoBoardUiState(
    val loading: Boolean = true,
    val board: IpoBoardResult? = null,
    val failed: Boolean = false,
    val filter: IpoFilter = IpoFilter.ALL,
    val tab: IpoBoardTab = IpoBoardTab.ISSUES,
    val news: List<WebStory> = emptyList(),
    val newsLoading: Boolean = false,
) {
    /** The board under the filter, grouped by stage in the order a reader acts on them. */
    val sections: List<Pair<String, List<com.abhinavxt.newsforge.core.ipo.IpoListing>>>
        get() {
            val rows = board?.listings.orEmpty().filter {
                when (filter) {
                    IpoFilter.ALL -> true
                    IpoFilter.MAINBOARD -> it.board == IpoBoard.MAINBOARD
                    IpoFilter.SME -> it.board == IpoBoard.SME
                }
            }
            return listOf(
                "Open now" to rows.filter { it.status == IpoStatus.OPEN || it.status == IpoStatus.CLOSING_TODAY }
                    .sortedWith(compareBy({ it.status != IpoStatus.CLOSING_TODAY }, { it.close })),
                "Upcoming" to rows.filter { it.status == IpoStatus.UPCOMING }.sortedBy { it.open },
                "Closed, awaiting listing" to rows.filter { it.status == IpoStatus.CLOSED }.sortedBy { it.listing },
                "Recently listed" to rows.filter { it.status == IpoStatus.LISTED }.sortedByDescending { it.listing },
            ).filter { it.second.isNotEmpty() }
        }
}

class IpoBoardViewModel(private val repo: IpoRepository) : ViewModel() {

    private val state = MutableStateFlow(IpoBoardUiState(board = repo.cachedBoard()))
    val uiState: StateFlow<IpoBoardUiState> = state.asStateFlow()

    init {
        refresh(force = false)
    }

    fun refresh(force: Boolean = true) {
        viewModelScope.launch {
            state.update { it.copy(loading = true, failed = false) }
            val board = guard { repo.board(force) }
            state.update { it.copy(loading = false, board = board ?: it.board, failed = board == null) }
        }
        if (force || state.value.tab == IpoBoardTab.NEWS) loadNews()
    }

    fun setFilter(filter: IpoFilter) = state.update { it.copy(filter = filter) }

    fun setTab(tab: IpoBoardTab) {
        state.update { it.copy(tab = tab) }
        if (tab == IpoBoardTab.NEWS && state.value.news.isEmpty()) loadNews()
    }

    private fun loadNews() {
        viewModelScope.launch {
            state.update { it.copy(newsLoading = true) }
            val news = guard { repo.news() }.orEmpty()
            state.update { it.copy(newsLoading = false, news = news.ifEmpty { it.news }) }
        }
    }

    companion object {
        fun factory(repo: IpoRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { IpoBoardViewModel(repo) }
        }
    }
}

data class IpoDetailUiState(
    val id: Int,
    val name: String,
    val loading: Boolean = true,
    val detail: IpoDetail? = null,
    val failed: Boolean = false,
    val checks: List<IpoCheck> = emptyList(),
    val bidBook: List<BidBookRow> = emptyList(),
    val news: List<WebStory> = emptyList(),
)

class IpoDetailViewModel(
    private val id: Int,
    name: String,
    private val repo: IpoRepository,
) : ViewModel() {

    private val state = MutableStateFlow(IpoDetailUiState(id, name))
    val uiState: StateFlow<IpoDetailUiState> = state.asStateFlow()
    private var job: Job? = null

    init {
        load(force = false)
    }

    fun refresh() = load(force = true)

    private fun load(force: Boolean) {
        job?.cancel()
        job = viewModelScope.launch {
            state.update { it.copy(loading = true, failed = false) }
            val newsJob = async { guard { repo.newsFor(state.value.name) }.orEmpty() }
            val detail = guard { repo.detail(id, force) }
            state.update {
                it.copy(
                    detail = detail ?: it.detail,
                    name = detail?.name ?: it.name,
                    checks = detail?.let(IpoChecks::of) ?: it.checks,
                    failed = detail == null && it.detail == null,
                )
            }
            // The exchange's own book only once bidding has started.
            val symbol = detail?.symbol
            val bidding = detail?.dates?.open?.let { open ->
                !java.time.LocalDate.now(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).isBefore(open)
            } ?: false
            if (symbol != null && bidding && detail.listingPrice == null) {
                val book = guard { repo.bidBook(symbol) }.orEmpty()
                state.update { it.copy(bidBook = book) }
            }
            val news = newsJob.await()
            state.update { it.copy(news = news, loading = false) }
        }
    }

    companion object {
        fun factory(id: Int, name: String, repo: IpoRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { IpoDetailViewModel(id, name, repo) }
        }
    }
}

private suspend fun <T> guard(block: suspend () -> T?): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}
