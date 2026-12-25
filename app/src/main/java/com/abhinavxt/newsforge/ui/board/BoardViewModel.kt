package com.abhinavxt.newsforge.ui.board

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.desk.BoardSnapshot
import com.abhinavxt.newsforge.data.BoardRepository
import com.abhinavxt.newsforge.data.KiteRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.ScanProgress
import com.abhinavxt.newsforge.data.model.ScoredArticle
import com.abhinavxt.newsforge.data.ticks
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The newest story on one name, beside its row on the board. */
data class BoardHeadline(val title: String, val publishedAt: Long, val clusterId: String)

data class BoardUiState(
    val loggedIn: Boolean = true,
    val loaded: Boolean = false,
    val board: BoardSnapshot? = null,
    val headlines: Map<String, BoardHeadline> = emptyMap(),
    val followed: Set<String> = emptySet(),
    /** Non-null while a scan runs. */
    val progress: ScanProgress? = null,
    val error: String? = null,
    val nowMillis: Long = System.currentTimeMillis(),
)

/**
 * The order-block board, beside the news on each name.
 *
 * Joins the two repositories at the point of display and nowhere else, as the feed does:
 * the board never enters the article store.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BoardViewModel(
    private val scanner: BoardRepository,
    private val kite: KiteRepository,
    private val news: NewsRepository,
) : ViewModel() {

    private val headlines = scanner.board
        .map { it?.symbols.orEmpty().distinct().sorted() }
        .distinctUntilChanged()
        .flatMapLatest { symbols ->
            if (symbols.isEmpty()) flowOf(emptyList()) else news.stories(symbols)
        }
        .map { stories -> newestPerSymbol(stories) }

    private val scan = combine(scanner.board, scanner.progress, scanner.error, kite.loggedIn, ::Scan)

    private data class Scan(val board: BoardSnapshot?, val progress: ScanProgress?, val error: String?, val loggedIn: Boolean)

    val uiState: StateFlow<BoardUiState> = combine(
        scan,
        headlines,
        news.watchlist().map { it.toSet() },
        ticks(CLOCK_TICK_MS, System::currentTimeMillis),
    ) { scan, headlines, followed, now ->
        BoardUiState(
            loggedIn = scan.loggedIn,
            loaded = true,
            board = scan.board,
            headlines = headlines,
            followed = followed,
            progress = scan.progress,
            error = scan.error,
            nowMillis = now,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BoardUiState(loggedIn = kite.loggedIn.value))

    fun onShown() = scanner.refreshIfStale()

    fun refresh() = scanner.refresh()

    companion object {
        private const val CLOCK_TICK_MS = 30_000L

        /** The newest story per symbol it mentions, among [stories]. */
        internal fun newestPerSymbol(stories: List<ScoredArticle>): Map<String, BoardHeadline> {
            val out = HashMap<String, BoardHeadline>()
            for (scored in stories.sortedByDescending { it.article.publishedAt }) {
                val article = scored.article
                for (symbol in article.symbols) {
                    out.putIfAbsent(
                        symbol,
                        BoardHeadline(article.title, article.publishedAt, article.clusterId),
                    )
                }
            }
            return out
        }

        fun factory(
            scanner: BoardRepository,
            kite: KiteRepository,
            news: NewsRepository,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { BoardViewModel(scanner, kite, news) }
        }
    }
}
