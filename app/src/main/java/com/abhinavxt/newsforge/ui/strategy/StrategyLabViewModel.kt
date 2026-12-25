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

/** One stock's test, with the checks that say whether to believe it. Those arrive after the result. */
data class LabResult(
    val symbol: String,
    val watched: Watched,
    val test: BtResult,
    val markets: List<MarketTypes.Slice> = emptyList(),
    val marketNow: MarketType? = null,
    val shuffled: MonteCarlo? = null,
    val heat: Heatmap? = null,
    val walk: WalkForward? = null,
    val checking: Boolean = true,
)

data class BatchRow(val symbol: String, val stats: BtStats, val holdPercent: Double, val owns: Boolean)

data class BatchResult(val watched: Watched, val universe: ScanUniverse, val rows: List<BatchRow>, val skipped: Int) {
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

    fun run(symbol: String, watched: Watched, exits: Exits) = start("Reading five years of ${symbol.uppercase()}…") {
        val bars = strategies.longBars(symbol)
        val test = withContext(Dispatchers.Default) { Backtester.run(bars, watched.strategy, watched.params, exits) }
            ?: throw IllegalStateException("NSE did not send enough history for ${symbol.uppercase()}. Check the symbol, or try again in a minute.")
        var result = LabResult(symbol.uppercase(), watched, test)
        fun show(next: LabResult) { result = next; state.update { it.copy(busy = null, result = next) } }
        show(result)
        val index = closeBars(facts.nifty())
        withContext(Dispatchers.Default) {
            show(result.copy(markets = MarketTypes.split(test, index), marketNow = MarketTypes.of(index).lastOrNull(), shuffled = MonteCarlo.run(test.closed.map { it.netPercent })))
            yield()
            show(result.copy(heat = Heatmap.run(bars, watched.strategy, watched.params, exits)))
            yield()
            show(result.copy(walk = WalkForward.run(bars, watched.strategy, watched.params, exits), checking = false))
        }
    }

    fun batch(universe: ScanUniverse, watched: Watched, exits: Exits) = start("Finding the stocks…") {
        val series = backtests.series(universe) { done, total -> state.update { it.copy(busy = "Reading prices: $done of $total") } }
        val rows = withContext(Dispatchers.Default) {
            series.mapNotNull { (s, all) ->
                yield()
                val bars = strategies.finished(all)
                Backtester.run(bars, watched.strategy, watched.params, exits)?.let { BatchRow(s, it.stats, it.holdPercent, it.trades.lastOrNull()?.open == true) }
            }.sortedByDescending { it.stats.totalPercent - it.holdPercent }
        }
        if (rows.isEmpty()) throw IllegalStateException("None of these stocks had enough history.")
        state.update { it.copy(busy = null, batch = BatchResult(watched, universe, rows, series.size - rows.size)) }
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
