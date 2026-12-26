package com.abhinavxt.newsforge.ui.research

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.quote.NseSymbolQuotes
import com.abhinavxt.newsforge.core.quote.SnapshotFreshness
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.research.BuyStrength
import com.abhinavxt.newsforge.core.research.BuyStrengthScorer
import com.abhinavxt.newsforge.core.research.Factor
import com.abhinavxt.newsforge.core.research.Horizon
import com.abhinavxt.newsforge.core.research.RedFlag
import com.abhinavxt.newsforge.core.research.ScoreInputs
import com.abhinavxt.newsforge.core.research.StockScore
import com.abhinavxt.newsforge.core.research.StockScorer
import com.abhinavxt.newsforge.core.research.Technicals
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.StrengthRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class RankRow(
    val symbol: String,
    val name: String?,
    val last: Double?,
    val changePercent: Double?,
    val score: StockScore,
    val strength: BuyStrength? = null,
    /** Rank on [strength] rather than the horizon's rule score. */
    val byStrength: Boolean = true,
) {
    private val useStrength: Boolean get() = byStrength && strength != null
    val value: Int get() = if (useStrength) strength!!.score else score.score
    val verdict: Verdict get() = if (useStrength) strength!!.verdict else score.verdict
    val reasonsFor: List<Factor> get() = if (useStrength) strength!!.reasonsFor else score.reasonsFor
    val reasonsAgainst: List<Factor> get() = if (useStrength) strength!!.reasonsAgainst else score.reasonsAgainst
    val redFlags: List<RedFlag> get() = if (useStrength) strength!!.redFlags else emptyList()
}

data class RankingUiState(
    val universe: ScanUniverse = ScanUniverse.NIFTY_50,
    val horizon: Horizon = Horizon.SWING,
    /** Rank on the buy-strength score; false for the horizon's rule score alone. */
    val byStrength: Boolean = true,
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    /** Best first; rows without enough data sink to the end. */
    val rows: List<RankRow> = emptyList(),
    /** Names that could not be scored at all: no bars, no quote. */
    val failed: Int = 0,
    val finishedAtMillis: Long? = null,
    val note: String? = null,
) {
    /** The strongest few that clear a favourable verdict: the list's recommendations. */
    val picks: List<RankRow>
        get() = rows.filter { it.verdict == Verdict.STRONG || it.verdict == Verdict.FAVOURABLE }.take(MAX_PICKS)

    companion object {
        const val MAX_PICKS = 5
    }
}

/**
 * Ranks a universe of stocks on one [Horizon]'s rule-based score.
 *
 * Bars come from the phone where it has them and from NSE where it does not, a few at a
 * time. Intraday needs each name's live quote, so it asks NSE per name while the market
 * is open. Long term needs Screener's page per name, which [ResearchRepository] spaces
 * out, so the first long-term run of an index takes a minute or two; later runs read the
 * day's cache and are quick.
 */
class RankingViewModel(
    private val research: ResearchRepository,
    private val market: MarketDataRepository,
    private val candles: CandleRepository,
    private val quotes: QuoteRepository,
    private val news: NewsRepository,
    private val strengths: StrengthRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val state = MutableStateFlow(RankingUiState())
    val uiState: StateFlow<RankingUiState> = state.asStateFlow()
    private var job: Job? = null
    /** Swing-blend strength per name, for the ledger whatever horizon is ranked. */
    private val swingOf = java.util.concurrent.ConcurrentHashMap<String, BuyStrength>()
    private val RankRow.swing: BuyStrength? get() = swingOf[symbol]

    init {
        viewModelScope.launch {
            // Your own list when there is one: it is the question most worth answering.
            val followed = runCatching { news.watchlist().first() }.getOrDefault(emptyList())
            if (followed.size >= MIN_FOLLOWED) state.update { it.copy(universe = ScanUniverse.FOLLOWED) }
            run()
        }
    }

    fun setUniverse(universe: ScanUniverse) {
        if (universe == state.value.universe) return
        state.update { it.copy(universe = universe) }
        run()
    }

    fun setHorizon(horizon: Horizon) {
        if (horizon == state.value.horizon) return
        state.update { it.copy(horizon = horizon) }
        run()
    }

    fun setByStrength(on: Boolean) {
        if (on == state.value.byStrength) return
        state.update { s -> s.copy(byStrength = on, rows = s.rows.map { it.copy(byStrength = on) }.sortedWith(ORDER)) }
    }

    fun run() {
        job?.cancel()
        val universe = state.value.universe
        val horizon = state.value.horizon
        state.update { it.copy(running = true, done = 0, total = 0, rows = emptyList(), failed = 0, note = null) }
        job = viewModelScope.launch {
            val symbols = when (val index = universe.index) {
                null -> news.watchlist().first()
                else -> guard { market.members(index) }.orEmpty()
            }.distinct()
            if (symbols.isEmpty()) {
                state.update {
                    it.copy(
                        running = false,
                        note = if (universe.index == null) "You follow no companies yet." else "NSE did not send the index's members.",
                    )
                }
                return@launch
            }
            state.update { it.copy(total = symbols.size) }
            strengths.warm()
            val open = MarketClock.phase(clock()) == MarketPhase.OPEN
            val gate = Semaphore(PARALLEL)
            val workers = symbols.map { symbol ->
                launch {
                    val row = gate.withPermit { score(symbol, horizon, open) }
                    state.update { current ->
                        val rows = if (row != null) (current.rows + row).sortedWith(ORDER) else current.rows
                        current.copy(done = current.done + 1, rows = rows, failed = current.failed + if (row == null) 1 else 0)
                    }
                }
            }
            workers.forEach { it.join() }
            // Every name scored today goes in the ledger, so the score can be checked later.
            guard {
                strengths.record(state.value.rows.mapNotNull { r -> r.swing?.let { it to r.last } })
            }
            state.update {
                it.copy(
                    running = false,
                    finishedAtMillis = clock(),
                    note = if (horizon == Horizon.INTRADAY && !open) {
                        "The market is closed: intraday scores read the last session's quotes."
                    } else {
                        null
                    },
                )
            }
        }
    }

    private suspend fun score(symbol: String, horizon: Horizon, open: Boolean): RankRow? {
        val bars = guard { candles.dailyBars(symbol) }.orEmpty()
        val held = quotes.quotes().value[symbol]
        // Live per-name quotes cost a request each, so only the horizon that reads them asks.
        val snapshot = if (horizon == Horizon.INTRADAY || (open && horizon == Horizon.SWING && held == null)) {
            guard { market.symbolQuote(symbol) }
        } else {
            market.snapshots().value[symbol]?.takeIf { SnapshotFreshness.usable(it.fetchedAtMillis, clock()) }
        }
        val quote = snapshot?.let { NseSymbolQuotes.toPayload(it, guard { candles.averageDailyVolume(symbol) }, clock()) } ?: held
        val fundamentals = if (horizon == Horizon.LONG_TERM) {
            guard { research.fundamentals(symbol) }
        } else {
            research.cachedFundamentals(symbol)
        }
        val live = snapshot?.ltp ?: quote?.ltp
        val technicals = Technicals.from(bars, live)
        if (technicals == null && quote == null && fundamentals == null) return null
        val hits = if (bars.isEmpty()) emptyList() else ScanEngine.run(symbol, bars, ScanRule.BUILT_IN, newerThanMillis = clock() - FRESH_BAR_MS)
        val score = StockScorer.score(ScoreInputs(symbol, technicals, snapshot, quote, fundamentals, hits), horizon)
        val inputs = guard { strengths.inputs(symbol, bars, technicals, snapshot, quote, fundamentals, hits, deep = false) }
        return RankRow(
            symbol = symbol,
            name = fundamentals?.name,
            last = live ?: technicals?.last,
            changePercent = quote?.changePercent,
            score = score,
            strength = inputs?.let { BuyStrengthScorer.score(it, horizon) },
            byStrength = state.value.byStrength,
        ).also { inputs?.let { swingOf[symbol] = BuyStrengthScorer.score(it, Horizon.SWING) } }
    }

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val PARALLEL = 3
        private const val MIN_FOLLOWED = 3
        private const val FRESH_BAR_MS = 5L * 24 * 60 * 60 * 1000

        /** Judged rows by score; unjudged ones after, alphabetically. */
        val ORDER: Comparator<RankRow> = compareBy<RankRow>({ it.verdict == Verdict.UNKNOWN }, { -it.value }, { it.symbol })

        fun factory(
            research: ResearchRepository,
            market: MarketDataRepository,
            candles: CandleRepository,
            quotes: QuoteRepository,
            news: NewsRepository,
            strengths: StrengthRepository,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { RankingViewModel(research, market, candles, quotes, news, strengths) }
        }
    }
}
