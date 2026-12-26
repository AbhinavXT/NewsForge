package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.core.desk.TestAnswers
import com.abhinavxt.newsforge.core.plan.StrategyTrades
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.strategy.Batch
import com.abhinavxt.newsforge.data.BacktestRepository
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlin.coroutines.coroutineContext

/** `batch`, `wf`, `heatmap` and `mc`: the strategy lab's tests, filled and charged as it starts out. */
class TestCommands(private val app: AppContainer) {
    private val lookup by lazy { DeskLookup(app) }

    val handlers: Map<DeskCommand, DeskHandler> = mapOf(
        DeskCommand.BATCH to ::batch,
        DeskCommand.WF to ::walkForward,
        DeskCommand.HEATMAP to ::heatmap,
        DeskCommand.MC to ::monteCarlo,
    )

    private companion object {
        /** Longer than one request to NSE may hang, and the testing after it. */
        const val ANSWER_MS = 60_000L
    }

    /** Says how far a loop has got, and leaves it if the command was cancelled or timed out. */
    private suspend fun steps(what: String): (Int, Int) -> Unit {
        val context = coroutineContext
        return { done, total ->
            context.ensureActive()
            context[DeskProgress]?.report("$what: $done of $total")
        }
    }

    private suspend fun batch(line: DeskLine.Run): DeskReply {
        val ask = TestAnswers.batchAsk(line.args)
        val (label, symbols) = when {
            ask.stocks.isEmpty() || ask.stocks == listOf("followed") ->
                "followed" to app.backtestRepository.symbols(ScanUniverse.FOLLOWED)
            ask.stocks == listOf("held") -> "held" to lookup.held().sorted()
            else -> "typed" to ask.stocks.map { lookup.symbol(it, line.command.usage).symbol }.distinct()
        }
        if (symbols.isEmpty()) {
            throw DeskProblem(if (label == "held") "You hold no stocks that the app knows of." else "You follow no companies yet. `follow BEL` adds one.")
        }
        // "followed" takes in what Zerodha says is held, which must not reach the backed-up log.
        val private = label == "followed" &&
            TestAnswers.namesHoldings(symbols, lookup.held(), app.repository.watchlistView().first().manual.keys)
        val tested = symbols.take(BacktestRepository.MAX_SYMBOLS)
        val reading = steps("Reading prices")
        // Stops reading while there is still time to test what was read, rather than losing it all.
        val series = app.backtestRepository.dailyHistory(tested, line.command.timeoutMillis - ANSWER_MS, reading)
        val result = Batch.run(
            series, StrategyTrades.TESTER, { ask.rule.strategy.positions(it, ask.rule.params) },
            app.backtestRepository.cutShort(series.keys), steps("Testing"),
        )
        val answer = TestAnswers.batch(ask.rule.title, label, result, symbols.size - tested.size, tested.size - series.size)
        return DeskReply.Say(answer.copy(private = private))
    }

    /** The tester's own five years, so that the same test gives the same answer in both places. */
    private suspend fun bars(line: DeskLine.Run): Triple<String, List<Candle>, TestAnswers.Ask> {
        val symbol = lookup.symbol(line.args.firstOrNull(), line.command.usage).symbol
        val ask = TestAnswers.ask(line.args.drop(1), line.command)
        coroutineContext[DeskProgress]?.report("Reading prices")
        val bars = app.strategyRepository.longBars(symbol)
        coroutineContext[DeskProgress]?.report("Testing")
        return Triple(symbol, bars, ask)
    }

    private suspend fun walkForward(line: DeskLine.Run): DeskReply {
        val (symbol, bars, ask) = bars(line)
        return DeskReply.Say(TestAnswers.walkOn(symbol, ask, bars, steps("Window")))
    }

    private suspend fun heatmap(line: DeskLine.Run): DeskReply {
        val (symbol, bars, ask) = bars(line)
        return DeskReply.Say(TestAnswers.heatmapOn(symbol, ask, bars, steps("Row")))
    }

    private suspend fun monteCarlo(line: DeskLine.Run): DeskReply {
        val (symbol, bars, ask) = bars(line)
        return DeskReply.Say(TestAnswers.shuffledOn(symbol, ask, bars))
    }
}
