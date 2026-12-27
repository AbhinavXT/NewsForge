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
import com.abhinavxt.newsforge.core.scan.ScanValue
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.core.scan.ScanInput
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
 * [columns] for [symbols] from what the phone holds; no server is asked. SLOW: it may read a company page
 * a stock, goes through all of [bars] for a column in [ScanTable.NEEDS_ALL_SCANNED], and waits for a running scan.
 * It moves itself off the main thread; call it from a coroutine, and again when the data changes.
 *
 * For a scan's hits give the bars it read and its [ScanResults.paged] as [paged], so that a column is what
 * the scan's own filter saw. The Nifty's prices (rs, beta, lead) and delivery files are used only when
 * something has already read them.
 *
 * @throws NotEnoughMemory when it could not be finished.
 */
suspend fun scanTable(
    symbols: List<String>,
    columns: List<ScanValue>,
    bars: Map<String, List<Candle>>,
    facts: FactsRepository,
    events: PriceEvents?,
    paged: Set<String> = emptySet(),
): ScanTable = scanAlone { tableOf(symbols, columns, bars, facts, events, paged) }

private suspend fun tableOf(
    symbols: List<String>,
    columns: List<ScanValue>,
    bars: Map<String, List<Candle>>,
    facts: FactsRepository,
    events: PriceEvents?,
    paged: Set<String> = emptySet(),
): ScanTable {
    val rules = listOf(ScanTable.rule(columns))
    val sources = facts.sources(rules, awaitFiles = false, heldOnly = true)
    return withContext(Dispatchers.Default) {
        val all = columns.any { it.word in ScanTable.NEEDS_ALL_SCANNED }
        val pool = if (all) bars.keys + paged + symbols else symbols.toSet()
        val priced = facts.pagePrices(pool - bars.keys)
        // Made one stock at a time, as the scan's are: a copy would hold the whole market.
        val every = ScanBars.made(pool.filterTo(LinkedHashSet()) { it in bars.keys || it in priced }) { priced[it] ?: bars.getValue(it) }
        val gaps = every.mapValues { (symbol, candles) ->
            ensureActive()
            EventGaps.of(symbol, candles, events?.let { it::between })
        }
        val known = facts.of(rules, every, gaps, sources)
        val pages = facts.pages(symbols)
        val older = facts.olderPages(symbols - pages.keys)
        ScanTable(columns, symbols.map { s ->
            ensureActive()
            val input = every[s]?.takeIf { it.isNotEmpty() }?.let { ScanInput(it, known[s].orEmpty(), gaps[s]?.known?.keys.orEmpty()) }
            ScanTable.row(s, columns, input, pages[s], s in priced, gaps[s]?.doubtful.orEmpty(), sources.closes.isNotEmpty()).copy(olderPage = s in older)
        })
    }
}

/**
 * The figures [words] of one stock, as a table of one row; [bars] are its daily bars, or none. It reads at
 * most one company page and does not wait for a running scan. A rank among one stock says nothing.
 */
suspend fun stockFigures(symbol: String, words: List<String>, bars: List<Candle>, facts: FactsRepository, events: PriceEvents?): ScanTable {
    val held = if (bars.isEmpty()) emptyMap() else mapOf(symbol to bars)
    val table = tableOf(listOf(symbol), ScanTable.columns(words), held, facts, events)
    return table.copy(rows = table.rows.map { row ->
        row.copy(cells = row.cells.mapIndexed { i, cell -> if (table.columns[i].word == "rs") ScanTable.Cell(why = "a rank needs a list") else cell })
    })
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
