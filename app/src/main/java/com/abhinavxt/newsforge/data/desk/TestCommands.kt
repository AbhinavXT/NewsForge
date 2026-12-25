package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.core.desk.TestAnswers
import com.abhinavxt.newsforge.core.plan.StrategyTrades
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.strategy.Backtester
import com.abhinavxt.newsforge.core.strategy.Batch
import com.abhinavxt.newsforge.core.strategy.Heatmap
import com.abhinavxt.newsforge.core.strategy.MonteCarlo
import com.abhinavxt.newsforge.core.strategy.WalkForward
import com.abhinavxt.newsforge.data.BacktestRepository
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** `batch`, `wf`, `heatmap` and `mc`: the strategy lab's tests, filled and charged as it starts out. */
class TestCommands(private val app: AppContainer) {
    private val lookup by lazy { DeskLookup(app) }
    private val exits = StrategyTrades.TESTED

    val handlers: Map<DeskCommand, DeskHandler> = mapOf(
        DeskCommand.BATCH to ::batch,
        DeskCommand.WF to ::walkForward,
        DeskCommand.HEATMAP to ::heatmap,
        DeskCommand.MC to ::monteCarlo,
    )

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
        val tested = symbols.take(BacktestRepository.MAX_SYMBOLS)
        val reading = steps("Reading prices")
        val series = app.backtestRepository.dailyHistory(tested, reading)
        val result = Batch.run(series, exits, { ask.rule.strategy.positions(it, ask.rule.params) }, steps("Testing"))
        return DeskReply.Say(TestAnswers.batch(ask.rule.title, label, result, symbols.size - tested.size))
    }

    private suspend fun bars(line: DeskLine.Run): Triple<String, List<Candle>, TestAnswers.Ask> {
        val symbol = lookup.symbol(line.args.firstOrNull(), line.command.usage).symbol
        val ask = TestAnswers.ask(line.args.drop(1), line.command)
        coroutineContext[DeskProgress]?.report("Reading prices")
        val bars = app.backtestRepository.dailyHistory(listOf(symbol)).getValue(symbol)
        coroutineContext[DeskProgress]?.report("Testing")
        return Triple(symbol, bars, ask)
    }

    private suspend fun walkForward(line: DeskLine.Run): DeskReply {
        val (symbol, bars, ask) = bars(line)
        val result = WalkForward.run(bars, ask.strategy, ask.params, exits, steps("Window"))
        return DeskReply.Say(TestAnswers.walk(symbol, ask, bars.size, result))
    }

    private suspend fun heatmap(line: DeskLine.Run): DeskReply {
        val (symbol, bars, ask) = bars(line)
        TestAnswers.shortHistory(symbol, bars.size)?.let { return DeskReply.Say(it) }
        // Two settings are certain: the parser turns away a rule with one.
        val x = ask.strategy.params[0]
        val y = ask.strategy.params[1]
        val result = Heatmap.run(
            bars, ask.strategy, ask.params, exits,
            ask.axes[0] ?: Heatmap.around(x, ask.params[0]),
            ask.axes[1] ?: Heatmap.around(y, ask.params[1]),
            steps("Row"),
        )!!
        return DeskReply.Say(TestAnswers.heatmap(symbol, ask, bars, result))
    }

    private suspend fun monteCarlo(line: DeskLine.Run): DeskReply {
        val (symbol, bars, ask) = bars(line)
        TestAnswers.shortHistory(symbol, bars.size)?.let { return DeskReply.Say(it) }
        val test = Backtester.simulate(bars, ask.strategy.positions(bars, ask.params), exits)
        val nets = test.closed.map { it.accountPercent }
        return DeskReply.Say(TestAnswers.shuffled(symbol, ask, bars, nets.size, MonteCarlo.run(nets)))
    }
}
