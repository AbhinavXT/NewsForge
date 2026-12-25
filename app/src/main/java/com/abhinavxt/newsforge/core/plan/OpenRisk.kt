package com.abhinavxt.newsforge.core.plan

import java.util.Locale

/** What the open trades lose together if every stop is hit. */
data class OpenRisk(
    val total: Double,
    val trades: Int,
    /** Share of the reader's capital, per cent; null until they have said what it is. */
    val capitalPercent: Double?,
    /** Rupees at risk per stock, the largest first. */
    val stocks: List<Pair<String, Double>>,
    /** The same by sector, the largest first. */
    val sectors: List<Pair<String, Double>>,
    val warnings: List<String>,
) {
    companion object {
        /** Past this share of capital, one bad day for the market does real damage. */
        const val MAX_CAPITAL_PERCENT = 6.0
        const val MAX_SECTOR_SHARE = 0.5
        const val MOVES_TOGETHER = 0.7

        /**
         * @param capital the reader's whole trading capital, 0 when not set.
         * @param sectorOf a stock's sector, null when the app does not know it.
         * @param pairs stocks with the correlation of their daily returns.
         */
        fun of(
            entries: List<JournalEntry>,
            capital: Double,
            sectorOf: (String) -> String?,
            pairs: List<Triple<String, String, Double>> = emptyList(),
        ): OpenRisk? {
            val open = entries.filter { it.open }
            if (open.isEmpty()) return null
            // A stop moved past the entry locks in a profit; it does not pay for another trade's loss.
            fun risk(e: JournalEntry) = (-e.pointsAt(e.stop) * e.quantity).coerceAtLeast(0.0)
            fun ranked(key: (JournalEntry) -> String) =
                open.groupBy(key).map { (k, es) -> k to es.sumOf(::risk) }.filter { it.second > 0 }.sortedByDescending { it.second }

            val total = open.sumOf(::risk)
            val stocks = ranked { it.symbol }
            val sectors = ranked { sectorOf(it.symbol) ?: UNKNOWN }
            val percent = if (capital > 0) total / capital * 100 else null
            val bySymbol = stocks.toMap()
            val sides = open.groupBy { it.symbol }.mapValues { (_, es) -> es.map { it.long }.toSet() }
            val warnings = buildList {
                open.count { !it.hasStop }.takeIf { it > 0 }?.let { add("$it open ${if (it == 1) "trade has" else "trades have"} no stop, so the real risk is higher than this.") }
                if (percent != null && percent > MAX_CAPITAL_PERCENT) {
                    add("More than %.0f%% of your capital is at risk at once. Consider closing or trimming before adding a trade.".format(Locale.US, MAX_CAPITAL_PERCENT))
                }
                sectors.firstOrNull()?.takeIf { (name, rupees) ->
                    name != UNKNOWN && stocks.size > 1 && rupees > total * MAX_SECTOR_SHARE && stocks.count { sectorOf(it.first) == name } > 1
                }?.let { (name, rupees) -> add("%.0f%% of the risk is in %s: one piece of sector news can hit every stop.".format(Locale.US, rupees / total * 100, name)) }
                for ((a, b, c) in pairs) {
                    val both = (bySymbol[a] ?: continue) + (bySymbol[b] ?: continue)
                    // Opposite sides of two stocks that move together offset each other.
                    if (c > MOVES_TOGETHER && sides[a] == sides[b]) add("%s and %s move together (%.2f): treat them as one trade risking ₹%,.0f.".format(Locale.US, a, b, c, both))
                }
            }
            return OpenRisk(total, open.size, percent, stocks, sectors, warnings)
        }

        private const val UNKNOWN = "Other"
    }
}
