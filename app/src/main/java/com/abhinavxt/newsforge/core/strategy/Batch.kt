package com.abhinavxt.newsforge.core.strategy

import com.abhinavxt.newsforge.core.quote.Candle
import java.util.Locale

data class BatchRow(val symbol: String, val stats: BtStats, val holdPercent: Double, val owns: Boolean)

/** [caption] says what the figure beside each stock is when the list is in this order. */
enum class BatchSort(val label: String, val caption: String, private val value: (BatchRow) -> Double?) {
    EXPECTANCY("Per trade", "a trade", { it.stats.expectancyPercent }),
    TOTAL("Total", "in all", { it.stats.totalPercent }),
    AGAINST_HOLDING("Against holding", "over holding", { it.stats.totalPercent - it.holdPercent }),
    DRAWDOWN("Smallest fall", "worst fall", { it.stats.drawdownPercent }),
    TRADES("Trades", "trades", { it.stats.trades.toDouble() }),
    SYMBOL("Name", "in all", { null }),
    ;

    /** What is shown beside [row], and for every order but by name, what orders it. */
    fun figure(row: BatchRow): Double? = if (this == SYMBOL) row.stats.totalPercent else value(row)

    /** Highest first, the ones with no figure last. */
    fun sort(rows: List<BatchRow>): List<BatchRow> =
        if (this == SYMBOL) rows.sortedBy { it.symbol }
        else rows.sortedWith(compareBy<BatchRow> { value(it) == null }.thenByDescending { value(it) ?: 0.0 })
}

/**
 * One rule over many stocks. A ranking alone picks luck, so the headline is breadth: the middle
 * stock and the share that made money. Every figure is counted over the stocks that completed a
 * trade; one that never did has no result to add.
 */
data class Batch(
    val rows: List<BatchRow>,
    val skipped: Map<String, List<String>>,
    /** When the earliest and latest bars tested open; null with nothing tested. */
    val fromMillis: Long? = null,
    val toMillis: Long? = null,
    /** How many of [rows] had part of their history fail to arrive. */
    val cutShort: Int = 0,
) {

    private val scored: List<BatchRow> get() = rows.filter { it.stats.expectancyPercent != null }
    val scoredCount: Int get() = scored.size
    val skippedCount: Int get() = skipped.values.sumOf { it.size }
    /** Ended ahead after charges, counting a trade still open. */
    val profitable: Int get() = scored.count { it.stats.totalPercent > 0 }
    val profitablePercent: Double? get() = if (scored.isEmpty()) null else profitable * 100.0 / scored.size
    val beatHolding: Int get() = scored.count { it.stats.totalPercent > it.holdPercent }

    /** The middle stock's average trade after costs. */
    val medianExpectancy: Double? get() = median(scored.map { it.stats.expectancyPercent!! })
    val medianTotal: Double? get() = median(scored.map { it.stats.totalPercent })

    val verdict: String
        get() {
            val mid = medianExpectancy ?: return "No stock completed a trade with this setting, so there is no result."
            val share = profitablePercent!!
            return when {
                mid > 0 && share >= 60 -> "Broad: it works across most of these stocks."
                mid > 0 -> "Narrow: it works in places rather than generally."
                share >= 40 -> "Coin flip: no edge to be seen, winners pay for losers."
                else -> "Negative: it loses money across these stocks."
            }
        }

    /** Reasons to trust the figures less. */
    val notes: List<String>
        get() {
            val mid = medianExpectancy ?: return emptyList()
            val best = scored.maxBy { it.stats.expectancyPercent!! }
            val top = best.stats.expectancyPercent!!
            val trades = median(scored.map { it.stats.trades.toDouble() })!!
            return listOfNotNull(
                "Only ${scored.size} ${if (scored.size == 1) "stock" else "stocks"} with trades, too few to judge how widely it works.".takeIf { scored.size < MIN_FOR_BREADTH },
                "The middle stock made only %.0f %s.".format(Locale.US, trades, if (trades == 1.0) "trade" else "trades").takeIf { trades < 20 },
                when {
                    top > 0 && mid <= 0 -> "${best.symbol} does best per trade while the middle stock loses: an exception, not a find."
                    mid > 0 && top / mid >= OUTLIER -> "${best.symbol}'s average trade is far above the middle: an outlier, not a preview."
                    else -> null
                },
            )
        }

    companion object {
        const val MIN_BARS = 30
        private const val MIN_FOR_BREADTH = 5
        private const val OUTLIER = 3.0
        const val NO_HISTORY = "no price history"
        const val SHORT_HISTORY = "under $MIN_BARS days of history"

        internal fun median(values: List<Double>): Double? {
            if (values.isEmpty()) return null
            val s = values.sorted()
            return (s[(s.size - 1) / 2] + s[s.size / 2]) / 2
        }

        /** [series] holds every stock asked for, with no bars where none could be read. */
        fun run(
            series: Map<String, List<Candle>>,
            exits: Exits,
            positions: (List<Candle>) -> BooleanArray,
            /** Those whose history is known to be short of what there is. */
            short: Set<String> = emptySet(),
            /** Called before each stock, with stocks done and in all: the place to stop a long run. */
            step: (Int, Int) -> Unit = { _, _ -> },
        ): Batch {
            val rows = ArrayList<BatchRow>()
            val skipped = LinkedHashMap<String, MutableList<String>>()
            series.entries.forEachIndexed { i, (symbol, bars) ->
                step(i, series.size)
                if (bars.size < MIN_BARS) {
                    skipped.getOrPut(if (bars.isEmpty()) NO_HISTORY else SHORT_HISTORY) { ArrayList() } += symbol
                } else {
                    val test = Backtester.simulate(bars, positions(bars), exits)
                    rows += BatchRow(symbol, test.stats, test.holdPercent, test.trades.lastOrNull()?.open == true)
                }
            }
            val tested = rows.map { series.getValue(it.symbol) }
            return Batch(
                BatchSort.EXPECTANCY.sort(rows), skipped,
                tested.minOfOrNull { it.first().openTimeMillis }, tested.maxOfOrNull { it.last().openTimeMillis },
                rows.count { it.symbol in short },
            )
        }
    }
}
