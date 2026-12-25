package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Runs scans over daily bars, for the Scans screen and the Desk tab. */
class ScanRunner(
    private val news: NewsRepository,
    private val candles: CandleRepository,
    private val market: MarketDataRepository,
    private val preferences: ScanPreferences,
    private val facts: FactsRepository?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Every name the scans cover: the watchlist, plus the chosen index's constituents. */
    suspend fun universe(): Set<String> {
        val followed = news.watchlistSymbols().keys
        val index = preferences.current().universe.index ?: return followed
        return followed + market.members(index)
    }

    /** Accounts come from pages already on the phone; none is fetched here. */
    suspend fun evaluate(symbols: Set<String>, bars: Map<String, List<Candle>>, rules: List<ScanRule>): ScanResults {
        val now = clock()
        val priced = if (rules.none { it.accountsOnly }) emptyMap() else facts?.pagePrices(symbols - bars.keys).orEmpty()
        val known = facts?.of(rules, bars + priced).orEmpty()
        val context = coroutineContext
        return ScanResults.of(symbols, bars, priced, rules, known, now) { context.ensureActive() }
    }

    suspend fun run(rules: List<ScanRule>): ScanResults = withContext(Dispatchers.Default) {
        val symbols = universe()
        evaluate(symbols, candles.dailySeries(symbols).first(), rules)
    }
}
