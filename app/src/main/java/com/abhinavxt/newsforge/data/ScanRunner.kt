package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Intraday
import com.abhinavxt.newsforge.core.scan.ScanAlerts
import com.abhinavxt.newsforge.core.scan.TodayRows
import com.abhinavxt.newsforge.core.sync.TickBudget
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
import java.time.Instant
import java.time.LocalDate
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

/**
 * One alert's [ScanAlerts.answers] for [session], from the history [stored] holds (final bars only),
 * NSE's daily files by the usual rule, and [today]'s bar where [session] is today. A check of a
 * [finished] session takes only final bars. A stock with a session missing before today's bar is unknown.
 * @throws NotEnoughMemory when it could not be finished.
 */
suspend fun alertAnswers(
    rule: ScanRule,
    symbols: Set<String>,
    session: LocalDate,
    finished: Boolean,
    stored: Map<String, List<Candle>>,
    files: ScanFiles?,
    events: PriceEvents?,
    facts: FactsRepository?,
    now: Long,
    today: TodayRows? = null,
): Map<String, Boolean?> = withContext(Dispatchers.Default) {
    fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
    val rows = today?.takeIf { session == day(now) && (!finished || it.finished) }?.quotes.orEmpty().filterKeys { it in symbols }
    val withToday = if (rows.isEmpty()) stored else stored + rows.mapValues { (symbol, quote) -> Intraday.withLiveBar(stored[symbol].orEmpty(), quote, now) }
    val merged = files?.read(symbols)?.over(symbols, withToday, events, now) ?: withToday
    val before = generateSequence(session.minusDays(1)) { it.minusDays(1) }.first(MarketClock::isTradingDay)
    // A hole would read as one day's move.
    val bars = if (rows.isEmpty()) merged else ScanBars.made(merged.keys) { symbol ->
        val own = merged.getValue(symbol)
        if (symbol in rows && own.size > 1 && day(own[own.size - 2].openTimeMillis) < before) own.dropLast(1) else own
    }
    val sources = facts?.sources(listOf(rule), filesMillis = TickBudget.DELIVERY_MS)
    scanAlone {
        val context = coroutineContext
        val gaps = EventGaps.all(bars, events?.let { it::between })
        val known = sources?.let { facts.of(listOf(rule), bars, gaps, it, live = !finished) }.orEmpty()
        ScanAlerts.answers(rule, symbols, bars, session, known, gaps) { context.ensureActive() }
    }
}
