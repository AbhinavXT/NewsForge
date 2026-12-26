package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.strategy.Backtester
import com.abhinavxt.newsforge.core.strategy.Exits
import com.abhinavxt.newsforge.core.strategy.Flip
import com.abhinavxt.newsforge.core.strategy.Watched
import java.util.Locale

/** Trades a watched strategy's flips on paper: in at the open after a buy, out at the open after a sell. */
object StrategyTrades {

    /** How a test is filled and charged, to match the orders below: the next open, on a ₹25,000 delivery trade. */
    val TESTED = Exits(nextOpen = true, costBps = PaperCosts.sideBps(ScanTrades.POSITION))

    /** The tester's boxes as they start: stop %, target %, trail in ATRs, most days, cost % each way, risk % a trade. */
    val TESTER_FIELDS = listOf("", "", "", "", "%.2f".format(Locale.US, TESTED.costBps / 100), "")

    /** What the boxes ask for. The Desk tests with the untouched ones, so that it answers as the tester does. */
    fun tester(fields: List<String>): Exits {
        fun exit(i: Int) = fields[i].toDoubleOrNull()?.takeIf { it > 0 }
        return Exits(
            stopPercent = exit(0)?.coerceAtMost(99.0), targetPercent = exit(1), trailAtr = exit(2), maxBars = exit(3)?.toInt()?.coerceAtLeast(1),
            costBps = (fields[4].toDoubleOrNull() ?: 0.0).coerceIn(0.0, 5.0) * 100, riskPercent = exit(5)?.coerceAtMost(100.0), nextOpen = true,
        )
    }

    /** What the tester starts from, and what the Desk tests with. */
    val TESTER = tester(TESTER_FIELDS)

    /** [trades] after the evening's [flips]. An order that had not filled when its strategy sold is dropped. */
    fun apply(trades: List<PaperTrade>, startCash: Double, flips: List<Flip>, nowMillis: Long): List<PaperTrade> {
        val sold = flips.filterNot { it.buy }.map { it.symbol to it.watched.title }.toSet()
        val left = trades.filterNot { it.open && it.pending && (it.symbol to it.setup) in sold }
            .map { if (it.open && it.sellAfter == null && (it.symbol to it.setup) in sold) it.copy(sellAfter = nowMillis) else it }
        val busy = left.filter { it.open && it.sellAfter == null }.map { it.symbol to it.setup }.toSet()
        var free = PaperBook.stats(startCash, left, emptyMap()).cash
        var id = maxOf(nowMillis, (left.maxOfOrNull { it.id } ?: 0L) + 1)
        return left + flips.filter { it.buy && (it.symbol to it.watched.title) !in busy }.mapNotNull { flip ->
            val shares = (ScanTrades.POSITION / flip.close).toInt()
            if (shares < 1 || shares * flip.close > free) return@mapNotNull null
            free -= shares * flip.close
            PaperTrade(id = id++, symbol = flip.symbol, long = true, quantity = shares, entry = flip.close, stop = null, target = null, openedAtMillis = nowMillis, setup = flip.watched.title, pending = true)
        }
    }
}

/** How a set of closed trades went, each in per cent of what it cost, after charges. */
data class TradeRecord(val trades: Int, val winPercent: Double, val averagePercent: Double) {
    companion object {
        fun of(percents: List<Double>): TradeRecord? =
            if (percents.isEmpty()) null else TradeRecord(percents.size, percents.count { it > 0 } * 100.0 / percents.size, percents.average())
    }
}

/** One strategy three ways: on past prices, on paper since it was watched, and with the reader's own money. */
data class StrategyRecord(val title: String, val backtest: TradeRecord?, val paper: TradeRecord?, val live: TradeRecord?) {

    val verdict: String
        get() = when {
            paper == null || paper.trades < ENOUGH -> "Too early to compare: ${paper?.trades ?: 0} of about $ENOUGH paper trades closed."
            backtest == null -> "No longer watched, so there is no test to compare with."
            backtest.averagePercent > 0 && paper.averagePercent <= 0 -> "The test made money and the paper trades have not. Don't trust the test."
            paper.averagePercent < backtest.averagePercent / 2 -> "Paper is making less than half of what the test promised."
            else -> "Paper is holding up against the test."
        }

    companion object {
        const val ENOUGH = 30

        /** @param series the stocks the strategies are watched on, so all three columns are about the same names. */
        fun of(watched: List<Watched>, series: Collection<List<Candle>>, paper: List<PaperTrade>, journal: List<JournalEntry>): List<StrategyRecord> {
            val byTitle = watched.associateBy { it.title }
            return (byTitle.keys + paper.map { it.setup }).distinct().map { title ->
                val own = byTitle[title]
                StrategyRecord(
                    title = title,
                    backtest = own?.let { w -> TradeRecord.of(series.flatMap { bars -> Backtester.run(bars, w.strategy, w.params, StrategyTrades.TESTED)?.closed.orEmpty().map { it.netPercent } }) },
                    paper = TradeRecord.of(paper.filter { it.setup == title }.mapNotNull { t -> t.realised?.let { it / t.cost * 100 } }),
                    // The journal keeps no charges, so the live figure is before them.
                    live = TradeRecord.of(journal.filter { it.setup.equals(title, ignoreCase = true) }.mapNotNull { e -> e.exit?.let { e.pointsAt(it) / e.entry * 100 } }),
                )
            }
        }
    }
}
