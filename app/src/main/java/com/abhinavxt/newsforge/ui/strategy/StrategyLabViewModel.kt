package com.abhinavxt.newsforge.ui.strategy

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.core.strategy.Backtester
import com.abhinavxt.newsforge.core.strategy.BtResult
import com.abhinavxt.newsforge.core.strategy.BtStats
import com.abhinavxt.newsforge.core.strategy.Exits
import com.abhinavxt.newsforge.core.strategy.Heatmap
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.strategy.MarketFilter
import com.abhinavxt.newsforge.core.strategy.MarketType
import com.abhinavxt.newsforge.core.strategy.MarketTypes
import com.abhinavxt.newsforge.core.strategy.MonteCarlo
import com.abhinavxt.newsforge.core.strategy.WalkForward
import com.abhinavxt.newsforge.core.strategy.Watched
import com.abhinavxt.newsforge.data.BacktestRepository
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.StrategyRepository
import com.abhinavxt.newsforge.data.closeBars
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** What is being tested: one of the listed strategies, or a typed formula, which has no settings to vary. */
class LabRule(val title: String, val watched: Watched?, val positions: (List<Candle>) -> BooleanArray) {
    constructor(w: Watched) : this(w.title, w, { w.strategy.positions(it, w.params) })

    fun run(bars: List<Candle>, exits: Exits): BtResult? = if (bars.size < MIN_BARS) null else Backtester.simulate(bars, positions(bars), exits)

    private companion object { const val MIN_BARS = 30 }
}

/** One stock's test, with the checks that say whether to believe it. Those arrive after the result. */
data class LabResult(
    val symbol: String,
    val rule: LabRule,
    val exits: Exits,
    val test: BtResult,
    val markets: List<MarketTypes.Slice> = emptyList(),
    val marketNow: MarketType? = null,
    val shuffled: MonteCarlo? = null,
    val heat: Heatmap? = null,
    val walk: WalkForward? = null,
    val checking: Boolean = true,
)

data class BatchRow(val symbol: String, val stats: BtStats, val holdPercent: Double, val owns: Boolean)

data class BatchResult(val title: String, val universe: ScanUniverse, val rows: List<BatchRow>, val skipped: Int) {
    val beatHolding: Int get() = rows.count { it.stats.totalPercent > it.holdPercent }
    val profitable: Int get() = rows.count { it.stats.totalPercent > 0 }
}

data class LabState(
    val busy: String? = null,
    val error: String? = null,
    val result: LabResult? = null,
    val batch: BatchResult? = null,
)

/** Runs the strategy tests off the screen, so turning the phone does not start them again. */
class StrategyLabViewModel(
    private val strategies: StrategyRepository,
    private val backtests: BacktestRepository,
    private val facts: FactsRepository,
) : ViewModel() {
    private val state = MutableStateFlow(LabState())
    val uiState: StateFlow<LabState> = state.asStateFlow()
    private var job: Job? = null

    fun stop() {
        job?.cancel()
        state.update { it.copy(busy = null, result = it.result?.copy(checking = false)) }
    }

    /** @param marketFilter hold only while the Nifty is above its 200-day average. */
    fun run(symbol: String, rule: LabRule, exits: Exits, marketFilter: Boolean) = start("Reading five years of ${symbol.uppercase()}…") {
        val bars = strategies.longBars(symbol)
        val index = closeBars(facts.nifty())
        val limits = if (marketFilter) exits.filtered(index) else exits
        val test = withContext(Dispatchers.Default) { rule.run(bars, limits) }
            ?: throw IllegalStateException("NSE did not send enough history for ${symbol.uppercase()}. Check the symbol, or try again in a minute.")
        var result = LabResult(symbol.uppercase(), rule, limits, test)
        fun show(next: LabResult) { result = next; state.update { it.copy(busy = null, result = next) } }
        show(result)
        withContext(Dispatchers.Default) {
            show(result.copy(markets = MarketTypes.split(test, index), marketNow = MarketTypes.of(index).lastOrNull(), shuffled = MonteCarlo.run(test.closed.map { it.accountPercent })))
            yield()
            rule.watched?.let { w ->
                show(result.copy(heat = Heatmap.run(bars, w.strategy, w.params, limits)))
                yield()
                show(result.copy(walk = WalkForward.run(bars, w.strategy, w.params, limits)))
            }
            show(result.copy(checking = false))
        }
    }

    /** The nearby-settings grid again, on the reader's own values. */
    fun heat(xs: List<Double>, ys: List<Double>) {
        val r = state.value.result ?: return
        val w = r.rule.watched ?: return
        start("Testing ${xs.size * ys.size} settings…") {
            val heat = withContext(Dispatchers.Default) { Heatmap.run(r.test.bars, w.strategy, w.params, r.exits, xs, ys) }
            state.update { it.copy(busy = null, result = r.copy(heat = heat, checking = false)) }
        }
    }

    fun batch(universe: ScanUniverse, rule: LabRule, exits: Exits, marketFilter: Boolean) = start("Finding the stocks…") {
        val limits = if (marketFilter) exits.filtered(closeBars(facts.nifty())) else exits
        val series = backtests.series(universe) { done, total -> state.update { it.copy(busy = "Reading prices: $done of $total") } }
        val rows = withContext(Dispatchers.Default) {
            series.mapNotNull { (s, all) ->
                yield()
                rule.run(strategies.finished(all), limits)?.let { BatchRow(s, it.stats, it.holdPercent, it.trades.lastOrNull()?.open == true) }
            }.sortedByDescending { it.stats.totalPercent - it.holdPercent }
        }
        if (rows.isEmpty()) throw IllegalStateException("None of these stocks had enough history.")
        state.update { it.copy(busy = null, batch = BatchResult(rule.title, universe, rows, series.size - rows.size)) }
    }

    private fun Exits.filtered(index: List<Candle>): Exits {
        // With no index the filter would answer "stay out" for ever and call it a result.
        if (index.isEmpty()) throw IllegalStateException("The Nifty's history did not arrive, so its filter cannot be used. Try again in a minute.")
        return copy(allowed = MarketFilter.of(index))
    }

    private fun start(first: String, block: suspend () -> Unit) {
        job?.cancel()
        job = viewModelScope.launch {
            state.update { it.copy(busy = first, error = null) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(busy = null, error = e.message ?: "The test failed.") }
            }
        }
    }

    companion object {
        fun factory(strategies: StrategyRepository, backtests: BacktestRepository, facts: FactsRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { StrategyLabViewModel(strategies, backtests, facts) }
        }
    }
}
