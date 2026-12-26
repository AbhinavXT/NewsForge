package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.EventLookup
import com.abhinavxt.newsforge.core.scan.ScanBars
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Runs scans over daily bars, for the Scans screen and the Desk tab. */
class ScanRunner(
    private val news: NewsRepository,
    private val candles: CandleRepository,
    private val market: MarketDataRepository,
    private val preferences: ScanPreferences,
    private val facts: FactsRepository?,
    private val events: suspend () -> PriceEvents? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    private val files: ScanFiles? = null,
) {
    /** Every name the scans cover: the watchlist, plus the chosen list's stocks. */
    suspend fun universe(): Set<String> = scanSymbols(preferences.current().universe, news.watchlistSymbols().keys, market::members, files)

    /** The bars a scan of [symbols] reads: the history held, or NSE's daily files where they have more. */
    suspend fun bars(symbols: Set<String>, finalOnly: Boolean = false): Map<String, List<Candle>> {
        val stored = candles.dailySeries(symbols, finalOnly = finalOnly).first()
        return files?.read(symbols)?.over(symbols, stored, events(), clock()) ?: stored
    }

    /** Accounts come from pages already on the phone; none is fetched here. Delivery files are only with [awaitFiles]. */
    suspend fun evaluate(symbols: Set<String>, bars: Map<String, List<Candle>>, rules: List<ScanRule>, awaitFiles: Boolean = false, busy: Flow<Boolean> = flowOf(false)): ScanResults =
        evaluateScans(symbols, bars, rules, facts, events, clock(), awaitFiles, busy = busy)

    suspend fun run(rules: List<ScanRule>): ScanResults = withContext(Dispatchers.Default) {
        val symbols = universe()
        evaluate(symbols, bars(symbols), rules, awaitFiles = true)
    }
}

/**
 * [ScanRunner.evaluate] without its stores. With [heldOnly] no server is asked, and [events] must ask none either.
 * @throws NotEnoughMemory when it could not be finished.
 */
suspend fun evaluateScans(
    symbols: Set<String>,
    bars: Map<String, List<Candle>>,
    rules: List<ScanRule>,
    facts: FactsRepository?,
    events: suspend () -> PriceEvents?,
    now: Long,
    awaitFiles: Boolean = false,
    heldOnly: Boolean = false,
    /** Gives way to this, as [scanWhenIdle] does. */
    busy: Flow<Boolean> = flowOf(false),
): ScanResults {
    val priced = if (rules.none { it.accountsOnly }) emptyMap() else facts?.pagePrices(symbols - bars.keys).orEmpty()
    val between: EventLookup? = events()?.let { it::between }
    // Whatever may wait for a server comes before the turn.
    val sources = facts?.sources(rules, awaitFiles = awaitFiles, soon = awaitFiles, heldOnly = heldOnly)
    return scanWhenIdle(busy) {
        val context = coroutineContext
        val gaps = bars.mapValues { (symbol, own) ->
            context.ensureActive()
            EventGaps.of(symbol, own, between)
        }
        val known = sources?.let { facts.of(rules, ScanBars.joined(bars, priced), gaps, it) }.orEmpty()
        ScanResults.of(symbols, bars, priced, rules, known, now, gaps) { context.ensureActive() }
    }
}
