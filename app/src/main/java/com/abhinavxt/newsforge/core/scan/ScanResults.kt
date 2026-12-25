package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle

/** What the scans found across the universe, and how much of it could be scanned. */
data class ScanResults(
    val universe: Int = 0,
    /** Names with enough daily history on the phone to be judged at all. */
    val withHistory: Int = 0,
    /** Every rule's hits on the newest bar, keyed by rule id. */
    val hits: Map<String, List<ScanHit>> = emptyMap(),
    val loaded: Boolean = false,
    /** Names whose accounts have been read, for a screen that asks about them. */
    val withAccounts: Int = 0,
    /** The newest daily bar among those recent enough to be judged; null when none is. */
    val newestBarMillis: Long? = null,
    /** Names judged on the price of their company page, having no history. */
    val paged: Set<String> = emptySet(),
) {
    companion object {
        /** Bars needed before most scans can judge a name; below this it is "filling in". */
        const val MIN_HISTORY = 60

        /** Same cut-off the digests use, for the same reason. */
        const val FRESH_BAR_MS = 5L * 24 * 60 * 60 * 1000

        /**
         * [rules] run over [bars]; those in [priced] have no history and are only asked about their
         * accounts. [checkpoint] is called between stocks, so that a long run can be stopped.
         */
        fun of(
            symbols: Set<String>,
            bars: Map<String, List<Candle>>,
            priced: Map<String, List<Candle>>,
            rules: List<ScanRule>,
            known: Map<String, Map<Formula.Fact, Double>>,
            nowMillis: Long,
            checkpoint: () -> Unit = {},
        ): ScanResults {
            val onAccounts = rules.filter { it.accountsOnly }
            val hits = (bars + priced).flatMap { (symbol, own) ->
                checkpoint()
                ScanEngine.run(symbol, own, if (symbol in priced) onAccounts else rules, newerThanMillis = nowMillis - FRESH_BAR_MS, facts = known[symbol].orEmpty())
            }.groupBy { it.rule.id }
                .mapValues { (_, list) -> ScanEngine.ranked(list) }
            return ScanResults(
                universe = symbols.size,
                withHistory = bars.count { it.value.size >= MIN_HISTORY },
                hits = hits,
                loaded = true,
                withAccounts = known.count { Formula.Fact.MARKET_CAP in it.value },
                newestBarMillis = bars.values.mapNotNull { it.lastOrNull()?.openTimeMillis }.filter { it >= nowMillis - FRESH_BAR_MS }.maxOrNull(),
                paged = priced.keys,
            )
        }
    }
}
