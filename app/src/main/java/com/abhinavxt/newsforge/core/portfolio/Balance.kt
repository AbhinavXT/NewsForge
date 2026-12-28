package com.abhinavxt.newsforge.core.portfolio

import com.abhinavxt.newsforge.core.tag.Sector

/** The most one stock, one sector or the three largest stocks should be, as fractions. */
data class BalanceLimits(val stock: Double = 0.20, val sector: Double = 0.40, val top3: Double = 0.60) {
    /** Each limit held to between 5% and 100%; one that is not a number goes back to its default. */
    fun clamped(): BalanceLimits {
        val default = BalanceLimits()
        fun held(v: Double, or: Double) = if (v.isFinite()) v.coerceIn(MIN, MAX) else or
        return BalanceLimits(held(stock, default.stock), held(sector, default.sector), held(top3, default.top3))
    }

    private companion object {
        const val MIN = 0.05
        const val MAX = 1.0
    }
}

/** A sector's share of the holdings, and of the index; [nifty] is null without index weights. */
data class SectorWeight(val name: String, val mine: Double, val nifty: Double?)

enum class BreachKind { STOCK, SECTOR, TOP3 }

/** What each holding is weighed at; [atCost] names those with no price, weighed at what was paid. */
data class Weighed(val values: Map<String, Double?>, val atCost: List<String>)

data class Breach(val kind: BreachKind, val name: String, val share: Double, val limit: Double)

/**
 * How spread out the holdings are. Every share is of the holdings with a value only; [unpriced]
 * names the ones left out.
 */
data class Balance(
    val stocks: List<Weight>,
    val sectors: List<SectorWeight>,
    /** Null when nothing is priced. */
    val top3Share: Double?,
    /** The weight held in common with the index, stock by stock; null without both. */
    val overlap: Double?,
    val activeShare: Double?,
    val breaches: List<Breach>,
    val unpriced: List<String>,
) {
    companion object {
        const val NOT_CLASSIFIED = "Not classified"

        /** Above this much over a limit counts, so a share exactly on it is not a breach. */
        private const val SLACK = 1e-9

        /**
         * Each constituent's share of an index, by free-float market cap, from NSE's
         * `getIndicesData` rows. Empty when the rows give no `ffmc`. The index's own row
         * (`priority` 1) is left out.
         */
        fun indexWeights(rows: List<Map<String, String?>>): Map<String, Double> {
            val caps = rows.mapNotNull { row ->
                if (row["priority"]?.trim() == "1") return@mapNotNull null
                val symbol = row["symbol"]?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                val cap = row["ffmc"]?.replace(",", "")?.trim()?.toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() } ?: return@mapNotNull null
                symbol to cap
            }.toMap()
            val total = caps.values.sum()
            return caps.mapValues { it.value / total }
        }

        /**
         * Values for [of] from shares and cost a share. Without a price the cost stands in, as on
         * the X-ray's total; with neither the value is null and [of] leaves the holding out.
         */
        fun weighed(held: Map<String, Pair<Double, Double?>>, prices: Map<String, Double>): Weighed {
            fun usable(v: Double?) = v?.takeIf { it > 0 && it.isFinite() }
            val values = held.mapValues { (symbol, p) -> (usable(prices[symbol]) ?: usable(p.second))?.let { it * p.first } }
            val atCost = values.filter { it.value != null && usable(prices[it.key]) == null }.keys.sorted()
            return Weighed(values, atCost)
        }

        /**
         * @param values current value per symbol held; null where there is no price.
         * @param index weights per symbol from [indexWeights]; empty when not available.
         */
        fun of(
            values: Map<String, Double?>,
            sectorOf: (String) -> Sector?,
            index: Map<String, Double>,
            limits: BalanceLimits = BalanceLimits(),
        ): Balance {
            val held = limits.clamped()
            val priced = values.entries.mapNotNull { (symbol, v) -> v?.takeIf { it > 0 && it.isFinite() }?.let { symbol to it } }.toMap()
            val stocks = Portfolio.weights(priced)
            fun label(symbol: String) = sectorOf(symbol)?.label ?: NOT_CLASSIFIED
            fun bySector(shares: Map<String, Double>) =
                shares.entries.groupBy { label(it.key) }.mapValues { e -> e.value.sumOf { it.value } }

            val mine = bySector(stocks.associate { it.name to it.share })
            val theirs = bySector(index)
            val sectors = (mine.keys + theirs.keys)
                .map { SectorWeight(it, mine[it] ?: 0.0, if (index.isEmpty()) null else theirs[it] ?: 0.0) }
                .sortedWith(compareByDescending<SectorWeight> { it.mine }.thenByDescending { it.nifty }.thenBy { it.name })

            val top = stocks.take(3)
            val top3 = top.sumOf { it.share }.takeIf { top.isNotEmpty() }
            val overlap = if (stocks.isEmpty() || index.isEmpty()) null else stocks.sumOf { minOf(it.share, index[it.name] ?: 0.0) }

            val breaches = buildList {
                for (w in stocks) if (w.share > held.stock + SLACK) add(Breach(BreachKind.STOCK, w.name, w.share, held.stock))
                // Unclassified shares are not one sector, so they cannot break a sector limit.
                for (s in sectors) if (s.name != NOT_CLASSIFIED && s.mine > held.sector + SLACK) add(Breach(BreachKind.SECTOR, s.name, s.mine, held.sector))
                // With three or fewer the top three are everything, which says nothing.
                if (top3 != null && stocks.size > 3 && top3 > held.top3 + SLACK) add(Breach(BreachKind.TOP3, top.joinToString { it.name }, top3, held.top3))
            }
            return Balance(stocks, sectors, top3, overlap, overlap?.let { 1 - it }, breaches, (values.keys - priced.keys).sorted())
        }
    }
}
