package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Intraday
import com.abhinavxt.newsforge.core.scan.ScanAlerts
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
 * NSE's daily files by the usual rule, and [today]'s bars where [session] is today. A check of a
 * [finished] session takes only final bars. A stock with a session missing before [session] is unknown.
 * [inside] is for [ScanAlerts.answers]. With [heldOnly] no server is asked.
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
    today: Map<String, DeskPayload> = emptyMap(),
    inside: Set<String> = emptySet(),
    heldOnly: Boolean = false,
): Map<String, Boolean?> = withContext(Dispatchers.Default) {
    fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
    val rows = if (finished || session != day(now)) emptyMap() else today.filterKeys { it in symbols }
    val withToday = if (rows.isEmpty()) stored else stored + rows.mapValues { (symbol, quote) -> Intraday.withLiveBar(stored[symbol].orEmpty(), quote, now) }
    val merged = files?.read(symbols)?.over(symbols, withToday, events, now) ?: withToday
    val before = generateSequence(session.minusDays(1)) { it.minusDays(1) }.first(MarketClock::isTradingDay)
    // A hole would read as one day's move.
    val bars = ScanBars.made(merged.keys) { symbol ->
        val own = merged.getValue(symbol)
        if (own.size > 1 && day(own.last().openTimeMillis) == session && day(own[own.size - 2].openTimeMillis) < before) own.dropLast(1) else own
    }
    // Before the dates are read: true means that they are in.
    val undatedOut = ScanAlerts.usesDates(rule) && facts?.calendarLoaded() == true
    val sources = facts?.sources(listOf(rule), filesMillis = TickBudget.DELIVERY_MS, heldOnly = heldOnly)
    scanAlone {
        val context = coroutineContext
        val gaps = EventGaps.all(bars, events?.let { it::between })
        val known = sources?.let { facts.of(listOf(rule), bars, gaps, it, live = !finished, pageMaxAge = ResearchRepository.ALERT_PAGE_MAX_AGE_MS) }.orEmpty()
        ScanAlerts.answers(rule, symbols, bars, session, known, gaps, inside, undatedOut) { context.ensureActive() }
    }
}

/** How many stocks of an alert's list can be judged on what the phone holds, of the session [session]. */
data class AlertCoverage(val judged: Int, val total: Int, val session: LocalDate)

/**
 * [AlertCoverage] of [rule] over [symbols], by the check itself: on the newest session that the files or half
 * of [stored] have. Null when nothing is held. No server is asked.
 * @throws NotEnoughMemory when it could not be finished.
 */
suspend fun alertCoverage(
    rule: ScanRule, symbols: Set<String>, stored: Map<String, List<Candle>>, files: ScanFiles?, events: PriceEvents?, facts: FactsRepository?, now: Long,
): AlertCoverage? {
    fun day(bar: Candle) = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
    val ends = symbols.mapNotNull { s -> stored[s]?.lastOrNull()?.let(::day) }.sortedDescending()
    // The newest that at least half the list reaches.
    val own = ends.getOrNull((symbols.size - 1) / 2)
    val session = listOfNotNull(files?.run()?.lastOrNull(), own).maxOrNull() ?: return null
    val upTo = stored.mapValues { (_, bars) -> bars.dropLastWhile { day(it) > session } }
    val answers = alertAnswers(rule, symbols, session, finished = true, upTo, files, events, facts, now, heldOnly = true)
    return AlertCoverage(answers.values.count { it != null }, symbols.size, session)
}
