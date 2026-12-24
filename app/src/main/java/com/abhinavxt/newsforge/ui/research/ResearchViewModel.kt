@file:OptIn(kotlinx.coroutines.FlowPreview::class)

package com.abhinavxt.newsforge.ui.research

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.NseSymbolQuotes
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.research.BuyStrength
import com.abhinavxt.newsforge.core.research.BuyStrengthScorer
import com.abhinavxt.newsforge.core.research.CompanyMatch
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Horizon
import com.abhinavxt.newsforge.core.research.ScoreInputs
import com.abhinavxt.newsforge.core.research.ScoreLedger
import com.abhinavxt.newsforge.core.research.StockScore
import com.abhinavxt.newsforge.core.research.StockScorer
import com.abhinavxt.newsforge.core.research.StrengthSnapshot
import com.abhinavxt.newsforge.core.research.Technicals
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.StrengthRepository
import com.abhinavxt.newsforge.data.WebStory
import com.abhinavxt.newsforge.data.model.ScoredArticle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One company's report, filled in section by section as each source answers. */
data class StockReport(
    val symbol: String,
    val name: String? = null,
    val loading: Boolean = true,
    val snapshot: SymbolSnapshot? = null,
    val quote: DeskPayload? = null,
    val technicals: Technicals? = null,
    val fundamentals: Fundamentals? = null,
    /** True once Screener was asked and gave nothing. */
    val fundamentalsMissing: Boolean = false,
    val scores: Map<Horizon, StockScore> = emptyMap(),
    /** The buy-strength score at each horizon's blend of its trade and invest layers. */
    val strength: Map<Horizon, BuyStrength> = emptyMap(),
    /** True once insider filings and pledges were read into [strength]. */
    val strengthComplete: Boolean = false,
    val hits: List<ScanHit> = emptyList(),
    /** Half a year of closes, for the small chart at the top. */
    val recent: List<Candle> = emptyList(),
    val webNews: List<WebStory> = emptyList(),
    val appStories: List<ScoredArticle> = emptyList(),
    /** Swing scores kept for this stock, oldest first. */
    val scoreHistory: List<com.abhinavxt.newsforge.core.research.ScoreMark> = emptyList(),
    val updatedAtMillis: Long? = null,
)

data class ResearchUiState(
    val query: String = "",
    val matches: List<CompanyMatch> = emptyList(),
    val searching: Boolean = false,
    val report: StockReport? = null,
    val followed: Set<String> = emptySet(),
    val finds: Finds = Finds(),
)

/** Stocks the app scored by itself: the ones worth recommending, and how far the scoring has got. */
data class Finds(
    val picks: List<StrengthSnapshot> = emptyList(),
    val scored: Int = 0,
    /** Stocks still to score in a run the reader started; null when none is going. */
    val left: Int? = null,
)

/**
 * Search a company, then gather everything public about it into one report: the
 * exchange's live quote, technicals from a year of daily bars, Screener's fundamentals,
 * the web's news and the app's own stories, and a rule-based score for each horizon.
 */
class ResearchViewModel(
    initialSymbol: String?,
    private val research: ResearchRepository,
    private val market: MarketDataRepository,
    private val candles: CandleRepository,
    private val quotes: QuoteRepository,
    private val news: NewsRepository,
    private val strength: StrengthRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val query = MutableStateFlow("")
    private val report = MutableStateFlow<StockReport?>(null)
    private val searching = MutableStateFlow(false)
    private val scoring = MutableStateFlow<Int?>(null)
    private var loadJob: Job? = null

    private val matches = query
        .map { it.trim() }
        .distinctUntilChanged()
        .debounce(SEARCH_DEBOUNCE_MS)
        .mapLatest { text ->
            if (text.length < 2) return@mapLatest emptyList()
            searching.value = true
            try {
                research.search(text)
            } finally {
                searching.value = false
            }
        }

    val uiState: StateFlow<ResearchUiState> = combine(
        query,
        matches,
        searching,
        report,
        combine(news.watchlist(), strength.marketScores, scoring, ::Triple),
    ) { q, m, s, r, (f, scores, left) ->
        ResearchUiState(q, if (q.isBlank()) emptyList() else m, s, r, f.toSet(), finds(scores, left))
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ResearchUiState())

    init {
        initialSymbol?.takeIf { it.isNotBlank() }?.let { open(it) }
    }

    fun setQuery(text: String) {
        query.value = text
    }

    fun open(symbol: String, name: String? = null, force: Boolean = false) {
        val key = symbol.trim().uppercase()
        if (key.isEmpty()) return
        query.value = ""
        loadJob?.cancel()
        report.value = StockReport(key, name = name)
        loadJob = viewModelScope.launch { load(key, force) }
    }

    fun refresh() {
        report.value?.let { open(it.symbol, it.name, force = true) }
    }

    fun close() {
        loadJob?.cancel()
        report.value = null
    }

    /** Scores the whole Nifty 200 now instead of waiting for the after-close run. */
    fun scoreMarket() {
        if (scoring.value != null) return
        scoring.value = 0
        viewModelScope.launch {
            try {
                do {
                    val left = strength.sweepMarket(limit = 12)
                    scoring.value = left
                } while (left > 0)
            } finally {
                scoring.value = null
            }
        }
    }

    private fun finds(scores: List<StrengthSnapshot>, left: Int?): Finds {
        // A stock the sweep has not reached for days would be recommended on old prices.
        val oldest = java.time.LocalDate.parse(ScoreLedger.dayOf(clock())).minusDays(4).toString()
        val fresh = scores.filter { it.day >= oldest }
        return Finds(
            fresh.filter { it.verdict == Verdict.STRONG || it.verdict == Verdict.FAVOURABLE }.sortedByDescending { it.score }.take(MAX_FINDS),
            fresh.size, left,
        )
    }

    fun toggleFollow() {
        val symbol = report.value?.symbol ?: return
        viewModelScope.launch { news.toggleWatchlist(symbol) }
    }

    private suspend fun load(symbol: String, force: Boolean) = coroutineScope {
        fun patch(change: (StockReport) -> StockReport) = report.update { current ->
            if (current?.symbol == symbol) change(current) else current
        }

        val warmJob = async { strength.warm() }
        val snapshotJob = async { guard { market.symbolQuote(symbol) } }
        val barsJob = async { guard { candles.dailyBars(symbol) }.orEmpty() }
        val fundamentalsJob = async { guard { research.fundamentals(symbol, force) } }
        val storiesJob = async { guard { news.storiesForSymbol(symbol).first().take(MAX_APP_STORIES) }.orEmpty() }

        val snapshot = snapshotJob.await()
        val bars = barsJob.await()
        val quote = snapshot?.let { snap ->
            NseSymbolQuotes.toPayload(snap, guard { candles.averageDailyVolume(symbol) }, clock())
        } ?: quotes.quotes().value[symbol]
        val technicals = Technicals.from(bars, live = snapshot?.ltp ?: quote?.ltp)
        val hits = if (bars.isEmpty()) {
            emptyList()
        } else {
            ScanEngine.run(symbol, bars, ScanRule.BUILT_IN, newerThanMillis = clock() - FRESH_BAR_MS)
        }
        patch { it.copy(snapshot = snapshot, quote = quote, technicals = technicals, hits = hits, recent = bars.takeLast(126)) }
        rescore(symbol)
        restrength(symbol, bars, deep = false)

        val fundamentals = fundamentalsJob.await()
        patch {
            it.copy(
                fundamentals = fundamentals,
                fundamentalsMissing = fundamentals == null,
                name = fundamentals?.name ?: it.name,
            )
        }
        rescore(symbol)
        restrength(symbol, bars, deep = false)
        val appStories = storiesJob.await()
        patch { it.copy(appStories = appStories) }

        // Insider filings cost several requests: read them while the web news loads.
        val deepJob = async {
            warmJob.await()
            restrength(symbol, bars, deep = true)
        }
        val stories = guard { research.webNews(symbol, report.value?.name) }.orEmpty()
        patch { it.copy(webNews = stories) }
        deepJob.await()
        patch { it.copy(loading = false, updatedAtMillis = clock()) }
        report.value?.takeIf { it.symbol == symbol }?.let { r ->
            r.strength[Horizon.SWING]?.let { s ->
                guard { strength.record(listOf(s to (r.snapshot?.ltp ?: r.quote?.ltp ?: r.technicals?.last))) }
            }
        }
        val history = strength.history(symbol)
        patch { it.copy(scoreHistory = history) }
    }

    private suspend fun restrength(symbol: String, bars: List<Candle>, deep: Boolean) {
        val r = report.value?.takeIf { it.symbol == symbol } ?: return
        val inputs = guard {
            strength.inputs(symbol, bars, r.technicals, r.snapshot, r.quote, r.fundamentals, r.hits, deep)
        } ?: return
        val scored = Horizon.entries.associateWith { BuyStrengthScorer.score(inputs, it) }
        report.update { current ->
            if (current?.symbol == symbol) current.copy(strength = scored, strengthComplete = current.strengthComplete || deep) else current
        }
    }

    private fun rescore(symbol: String) = report.update { current ->
        if (current?.symbol != symbol) return@update current
        val inputs = ScoreInputs(
            symbol = symbol,
            technicals = current.technicals,
            snapshot = current.snapshot,
            quote = current.quote,
            fundamentals = current.fundamentals,
            scanHits = current.hits,
        )
        current.copy(scores = StockScorer.all(inputs))
    }

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 300L
        private const val MAX_APP_STORIES = 6
        private const val MAX_FINDS = 10
        private const val FRESH_BAR_MS = 5L * 24 * 60 * 60 * 1000

        fun factory(
            symbol: String?,
            research: ResearchRepository,
            market: MarketDataRepository,
            candles: CandleRepository,
            quotes: QuoteRepository,
            news: NewsRepository,
            strength: StrengthRepository,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { ResearchViewModel(symbol, research, market, candles, quotes, news, strength) }
        }
    }
}
