package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import android.content.Context
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.calendar.ResultHeadlines
import com.abhinavxt.newsforge.core.filings.InsiderRead
import com.abhinavxt.newsforge.core.filings.InsiderReads
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.EarningsHistory
import com.abhinavxt.newsforge.core.quote.ResultsStory
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import com.abhinavxt.newsforge.core.research.BuyStrength
import com.abhinavxt.newsforge.core.research.BuyStrengthScorer
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.PredictionReport
import com.abhinavxt.newsforge.core.research.PredictionReview
import com.abhinavxt.newsforge.core.research.LedgerReport
import com.abhinavxt.newsforge.core.research.NiftyRead
import com.abhinavxt.newsforge.core.research.PastCalls
import com.abhinavxt.newsforge.core.research.ScoreLedger
import com.abhinavxt.newsforge.core.research.ScoreMark
import com.abhinavxt.newsforge.core.research.StoryFact
import com.abhinavxt.newsforge.core.research.StrengthChange
import com.abhinavxt.newsforge.core.research.StrengthChanges
import com.abhinavxt.newsforge.core.research.StrengthSnapshot
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.core.research.StrengthInputs
import com.abhinavxt.newsforge.core.research.Technicals
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.research.ResearchHome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * Gathers what the buy-strength score reads beyond a stock's own bars and quote: its
 * stories and results, the day's exchange flags, futures positioning, bulk deals, the
 * market's and sector's breadth, and (for a single report) its insider filings.
 *
 * Also keeps the ledger of scores given, so the score can be checked against what the
 * stocks did next.
 */
class StrengthRepository(
    context: Context,
    private val market: MarketDataRepository,
    private val quotes: QuoteRepository,
    private val candles: CandleRepository,
    private val news: NewsRepository,
    private val extras: MarketExtrasRepository,
    private val research: ResearchRepository? = null,
    private val holdings: HoldingsRepository? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    /** The Nifty as Zerodha last gave it, if it has been read. */
    private val brokerNifty: () -> HomeIndex? = { null },
) {
    private val prefs = context.applicationContext.getSharedPreferences("score_ledger", Context.MODE_PRIVATE)
    private val ledgerLock = Mutex()

    /** Today's fully answered insider reads. In the cache folder, which is never backed up. */
    private val keptFile = java.io.File(context.applicationContext.cacheDir, "insider_reads.json")
    private var keptDay = ""
    private var kept = emptyMap<String, InsiderRead>()
    private val readTried = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** The file is read and written only in here: off the main thread, one caller at a time. */
    private suspend fun <T> onReads(block: () -> T): T = withContext(Dispatchers.IO) { synchronized(keptFile) { block() } }

    private fun todaysReads(): Map<String, InsiderRead> {
        val today = ScoreLedger.dayOf(clock())
        if (keptDay != today) {
            kept = InsiderReads.decode(runCatching { keptFile.readText() }.getOrNull(), today)
            keptDay = today
            if (kept.isEmpty()) keptFile.delete()
        }
        return kept
    }

    private suspend fun keep(key: String, read: InsiderRead) = onReads {
        kept = todaysReads() + (key to read)
        runCatching {
            val tmp = java.io.File(keptFile.path + ".tmp")
            tmp.writeText(InsiderReads.encode(keptDay, kept))
            tmp.renameTo(keptFile)
        }
    }

    private suspend fun keptInsiders(key: String): InsiderRead? = onReads { todaysReads()[key] }

    suspend fun hasInsiders(symbol: String): Boolean = keptInsiders(symbol.uppercase()) != null

    /** False for a while after [markRead], so a source that will not answer is not asked on every refresh. */
    fun readDue(symbol: String): Boolean = clock() - (readTried[symbol.uppercase()] ?: 0L) >= RETRY_MS

    fun markRead(symbol: String) {
        readTried[symbol.uppercase()] = clock()
    }

    private suspend fun readInsiders(key: String): InsiderRead? {
        val read = guard { extras.insiderBook(listOf(key)) }?.let { book ->
            // Only this stock's deals: the list NSE gives is the whole market's.
            InsiderRead(book.trades, book.sast.filter { it.symbol == key }, book.pledges[key], book.complete)
        }
        if (read?.complete == true) keep(key, read)
        return read?.takeIf { it.complete } ?: keptInsiders(key) ?: read
    }

    /** The day's exchange files, fetched at most as often as the repository allows. */
    suspend fun warm() {
        guard { market.refreshFlags() }
        guard { market.refreshDerivatives() }
        guard { refreshNiftyEarlier() }
    }

    /**
     * @param deep also read insider trades, takeover-code deals and pledges: four or more
     *   requests, so for one stock at a time, not a ranking. A fully answered read is kept for
     *   the day and used either way, so every screen scores the stock on the same filings.
     */
    suspend fun inputs(
        symbol: String,
        bars: List<Candle>,
        technicals: Technicals?,
        snapshot: SymbolSnapshot?,
        quote: DeskPayload?,
        fundamentals: Fundamentals?,
        hits: List<ScanHit>,
        deep: Boolean,
    ): StrengthInputs = coroutineScope {
        val key = symbol.uppercase()
        val storiesJob = async { guard { news.storiesForSymbol(key).first() }.orEmpty() }
        val eventsJob = async { guard { news.eventsForSymbol(key).first() }.orEmpty() }
        val insidersJob = if (deep) async { readInsiders(key) } else null
        val stories = storiesJob.await()
        val flags = market.tradeFlags().value
        val derivatives = market.derivatives().value
        val sector = SeedSymbols.SECTORS.sectorOf(key)
        val nifty = market.pulse().value?.indices?.firstOrNull { it.name.equals("NIFTY 50", true) }?.changePercent
        val results = stories.filter { it.article.category == Category.RESULTS && ResultHeadlines.isReport(it.article.title, it.article.summary) }
            .map { ResultsStory(it.article.publishedAt, it.article.title, it.article.sourceName) }
        val insiders = insidersJob?.await() ?: keptInsiders(key)
        StrengthInputs(
            symbol = key,
            nowMillis = clock(),
            bars = bars,
            technicals = technicals,
            snapshot = snapshot,
            noQuote = snapshot == null && market.hasNoQuote(key),
            quote = quote,
            fundamentals = fundamentals,
            noAccounts = fundamentals == null && research?.hasNoAccounts(key) == true,
            scanHits = hits,
            stories = stories.take(MAX_STORIES).map {
                StoryFact(it.article.publishedAt, it.article.title, ResultHeadlines.category(it.article.category, it.article.title, it.article.summary), it.article.outletCount, it.moveProbability)
            },
            results = if (results.isEmpty() || bars.isEmpty()) emptyList() else EarningsHistory.of(results, bars),
            futures = derivatives.futures[key],
            deliveryPercent = flags.delivery[key],
            market = quotes.breadth().value,
            indexChangePercent = nifty,
            indexEarlierReturn = niftyEarlier?.second,
            sector = sector?.let { quotes.sectorBreadth().value[it] },
            insiderTrades = insiders?.trades.orEmpty(),
            sast = insiders?.sast.orEmpty(),
            pledge = insiders?.pledge,
            insidersRead = insiders?.complete == true,
            bulkDeals = derivatives.bulkDeals.filter { it.symbol == key },
            events = eventsJob.await(),
            meetings = guard { news.resultsMeetings().first()[key] }.orEmpty(),
            fnoBan = key in flags.fnoBan,
            limitUse = flags.limitUse[key],
            surveillance = flags.surveillance[key],
            priceBand = flags.priceBands[key],
        )
    }

    /** What one after-close sweep did. */
    data class Sweep(val scored: Int, val changes: List<StrengthChange>)

    /**
     * Scores every followed stock and holding once a day after the close, from what the
     * phone already holds (no per-stock requests), so the ledger fills without the reader
     * opening each report, and band changes since the last sweep can be told. Scores 0
     * when already done today or still trading.
     */
    suspend fun sweep(keep: suspend (List<StrengthChange>, LocalDate) -> Unit = { _, _ -> }): Sweep {
        val now = clock()
        // After a weekday's close only: weekends and holidays would repeat Friday's price.
        if (!MarketClock.isClosedAndSettled(now)) return Sweep(0, emptyList())
        val today = ScoreLedger.dayOf(now)
        if (prefs.getString(SWEPT, null) == today) return Sweep(0, emptyList())
        val deskHeld = guard { news.watchlistView().first() }?.desk.orEmpty()
            .filterValues { it == com.abhinavxt.newsforge.core.notify.WatchTier.HOLDING || it == com.abhinavxt.newsforge.core.notify.WatchTier.LEVERAGED }.keys
        val held = holdings?.symbols().orEmpty() + deskHeld
        val symbols = (held + guard { news.watchlist().first() }.orEmpty()).map { it.uppercase() }.distinct().take(MAX_SWEEP)
        if (symbols.isEmpty()) return Sweep(0, emptyList())
        warm()
        val gathered = symbols.mapNotNull { symbol ->
            val bars = guard { candles.series(symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.DAY).first() }.orEmpty()
            heldInputs(symbol, bars, quotes.quotes().value[symbol])
        }
        val scored = gathered.map { BuyStrengthScorer.score(it.first) to it.second }
        record(scored, afterClose = true)
        val changes = keepSnapshots(gathered.map { StrengthSnapshot.of(BuyStrengthScorer.alertScore(it.first), today) }, held) { keep(it, LocalDate.parse(today)) }
        prefs.edit().putString(SWEPT, today).apply()
        return Sweep(scored.size, changes)
    }

    /** One stock's swing score from [bars] and what the phone already holds, with the price it was given at. */
    private suspend fun scoreHeld(symbol: String, bars: List<Candle>, quote: DeskPayload?): Pair<BuyStrength, Double?>? =
        heldInputs(symbol, bars, quote)?.let { BuyStrengthScorer.score(it.first) to it.second }

    private suspend fun heldInputs(symbol: String, bars: List<Candle>, quote: DeskPayload?): Pair<StrengthInputs, Double?>? {
        if (bars.size < MIN_SWEEP_BARS) return null
        // A quote read at ten in the morning must not be scored as the day's close.
        val snapshot = market.snapshots().value[symbol]?.takeIf { com.abhinavxt.newsforge.core.quote.SnapshotFreshness.usable(it.fetchedAtMillis, clock()) }
        val technicals = Technicals.from(bars, snapshot?.ltp ?: quote?.ltp)
        val hits = com.abhinavxt.newsforge.core.scan.ScanEngine.run(
            symbol, bars, com.abhinavxt.newsforge.core.scan.ScanRule.BUILT_IN, newerThanMillis = clock() - 5 * DAY_MS,
        )
        val inputs = inputs(symbol, bars, technicals, snapshot, quote, research?.cachedFundamentals(symbol), hits, deep = false)
        return inputs to (snapshot?.ltp ?: quote?.ltp ?: technicals?.last)
    }

    private val marketState = MutableStateFlow(StrengthChanges.decode(prefs.getString(MARKET, null)).values.toList())

    /** The latest score of every Nifty 200 stock the market sweep has reached. */
    val marketScores: StateFlow<List<StrengthSnapshot>> = marketState.asStateFlow()

    /**
     * Scores up to [limit] more of the Nifty 200 for the last session, so good scores can be
     * recommended and the score has far more calls to learn from than one watchlist gives.
     *
     * @return how many are left, 0 when this session's scoring is finished.
     */
    suspend fun sweepMarket(limit: Int = MARKET_SLICE): Int {
        val now = clock()
        // The last session with a final bar: asked for from the page just after the close, today is not one yet.
        val session = MarketClock.lastFinal(now).first.toString()
        val members = guard { market.members(MARKET_INDEX) }.orEmpty()
        val tried = prefs.getString(MARKET_TRIED, null)?.split(',')?.takeIf { it.first() == session }?.drop(1).orEmpty().let(SymbolRenames::current).toSet()
        val slice = members.filter { it !in tried }.take(limit)
        if (slice.isEmpty()) return 0
        warm()
        // One request prices them all: without the day's move half the trade layer is blank.
        val priced = guard { market.indexRows(MARKET_INDEX) }.orEmpty()
            .let { com.abhinavxt.newsforge.core.quote.ExchangeQuotes.fromRows(it, slice.toSet(), now) }.associateBy { it.symbol }
        val scored = coroutineScope {
            val gate = Semaphore(PARALLEL)
            slice.map { s ->
                async {
                    gate.withPermit {
                        guard {
                            val bars = candles.dailyBars(s, upToLastClose = true)
                            val quote = quotes.quotes().value[s] ?: priced[s]
                            val first = scoreHeld(s, bars, quote)
                            // Only a stock about to be recommended is worth a page load for its accounts.
                            val good = first?.first?.verdict.let { it == Verdict.STRONG || it == Verdict.FAVOURABLE }
                            if (good && research?.cachedFundamentals(s) == null && research?.fundamentals(s) != null) scoreHeld(s, bars, quote) else first
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        ledgerLock.withLock {
            val merged = StrengthChanges.decode(prefs.getString(MARKET, null)) +
                scored.map { StrengthSnapshot.of(it.first, session) }.associateBy { it.symbol }
            val kept = merged.values.filter { it.symbol in members }
            prefs.edit().putString(MARKET, StrengthChanges.encode(kept))
                .putString(MARKET_TRIED, (listOf(session) + tried + slice).joinToString(",")).apply()
            marketState.value = kept
        }
        // Weekly is enough to learn from: a call is judged over five sessions, so daily marks would overlap.
        if (MarketClock.isClosedAndSettled(now)) {
            val last = prefs.getString(MARKET_MARKED, null)
            if (last == null || last == session || LocalDate.parse(last).plusDays(7) <= LocalDate.parse(session)) {
                record(scored, afterClose = true)
                prefs.edit().putString(MARKET_MARKED, session).apply()
            }
        }
        return members.count { it !in tried } - slice.size
    }

    /** The Nifty's half of the "Lead over the Nifty" rule and the day it was read. */
    @Volatile private var niftyEarlier: Pair<String, Double>? = null

    private suspend fun refreshNiftyEarlier() {
        val today = ScoreLedger.dayOf(clock())
        if (niftyEarlier?.first == today) return
        val closes = market.indexYear("NIFTY 50").map { it.second }
        com.abhinavxt.newsforge.core.research.BuyStrengthScorer.earlierReturn(closes)?.let { niftyEarlier = today to it }
    }

    /** Keeps [fresh] as the latest per stock and returns the band changes since the last ones. */
    suspend fun keepSnapshots(
        fresh: List<StrengthSnapshot>, held: Set<String> = emptySet(),
        /** Told of the changes before the new scores are stored, so that a kill between finds them again. */
        keep: suspend (List<StrengthChange>) -> Unit = {},
    ): List<StrengthChange> =
        ledgerLock.withLock {
            val previous = latestSnapshots()
            // Scores kept under older rules, an older version's restored backup too: each waits like a
            // restated stock until it is scored again, however many sweeps that takes.
            val outdated = if (prefs.getInt(RULES, 1) < StrengthChanges.RULES) previous.keys else emptySet()
            val restated = restatedSymbols() + outdated.map { it.uppercase() }
            val changes = StrengthChanges.diff(previous.filterKeys { it.uppercase() !in restated }, fresh, held)
            val merged = previous + fresh.associateBy { it.symbol }
            if (changes.isNotEmpty()) guard { keep(changes) }
            prefs.edit().putString(SNAPSHOTS, StrengthChanges.encode(merged.values))
                .putString(RESTATED, (restated - fresh.map { it.symbol.uppercase() }.toSet()).joinToString(","))
                // In the same write as the symbols waiting, so a kill cannot keep one without the other.
                .putInt(RULES, StrengthChanges.RULES).apply()
            changes
        }

    /** [symbol]'s history changed scale: the kept score stays, with its date, but the next one is not compared with it. */
    suspend fun restated(symbol: String) = ledgerLock.withLock {
        prefs.edit().putString(RESTATED, (restatedSymbols() + symbol.uppercase()).joinToString(",")).apply()
    }

    private fun restatedSymbols(): Set<String> = prefs.getString(RESTATED, null)?.split(',')?.filter { it.isNotEmpty() }.orEmpty().let(SymbolRenames::current).toSet()

    /** The last swing score kept per stock, best first. */
    fun latest(): List<StrengthSnapshot> = latestSnapshots().values.sortedByDescending { it.score }

    private fun latestSnapshots(): Map<String, StrengthSnapshot> = StrengthChanges.decode(prefs.getString(SNAPSHOTS, null))

    /** The band of each of [symbols] as last scored on this phone; a stock never scored is left out. Nothing is asked for. */
    suspend fun bands(symbols: List<String>): Map<String, Verdict> = withContext(Dispatchers.IO) {
        ResearchHome.bands(
            ScoreLedger.lastOfDay(marks()).map { Triple(it.symbol, it.day, it.verdict) } +
                (latestSnapshots().values + marketState.value).map { Triple(it.symbol, it.day, it.verdict) },
            symbols,
            ResearchHome.oldestFresh(LocalDate.parse(ScoreLedger.dayOf(clock()))),
        )
    }

    /** One stock's kept scores, one a day, oldest first. */
    fun history(symbol: String): List<ScoreMark> = ScoreLedger.lastOfDay(marksOf(symbol))

    private fun marksOf(symbol: String) = marks().filter { it.symbol.equals(symbol, ignoreCase = true) }

    // ---- Ledger -------------------------------------------------------------------------

    suspend fun record(scores: List<Pair<BuyStrength, Double?>>, afterClose: Boolean = false) = withContext(Dispatchers.IO) {
        val day = ScoreLedger.dayOf(clock())
        // The last index read, if any: nothing is asked for here.
        val indices = market.headline.value
        val level = indices.indices.firstOrNull { it.name.equals("NIFTY 50", true) }?.last
        val broker = brokerNifty()
        // Signed in to Zerodha the exchange's index may not be read at all, and Zerodha's is held instead.
        val reads = listOfNotNull(level to indices.atMillis, broker?.let { it.last to it.atMillis })
        val fresh = scores.mapNotNull { (s, price) ->
            price?.takeIf { it > 0 }?.let {
                ScoreMark(
                    s.symbol, day, s.score, s.verdict, it, StrengthSnapshot.of(s, day).pillars, s.complete,
                    pricedAtMillis = s.pricedAtMillis,
                    nifty = ScoreLedger.niftyBeside(s.pricedAtMillis, reads),
                    // Every caller but the after-close runs is a screen showing the score.
                    givenAtMillis = if (afterClose) 0 else clock(),
                )
            }
        }
        if (fresh.isEmpty()) return@withContext
        ledgerLock.withLock {
            val merged = ScoreLedger.record(marks(), fresh, afterClose)
            // The reasons behind the marks just written: the alert snapshots are scored without filings, so may not match.
            val written = ScoreLedger.lastOfDay(merged.filter { it.day == day }).associate { it.symbol to it.score }
            val reasons = StrengthChanges.decode(prefs.getString(RECORDED, null)) +
                scores.filter { written[it.first.symbol] == it.first.score }.associate { it.first.symbol to StrengthSnapshot.of(it.first, day) }
            prefs.edit().putString(KEY, ScoreLedger.encode(merged)).putString(RECORDED, StrengthChanges.encode(reasons.values)).apply()
        }
    }

    fun marks(): List<ScoreMark> = ScoreLedger.decode(prefs.getString(KEY, null))

    /** Each stock's last score written to the ledger, with its reasons. */
    fun recorded(): List<StrengthSnapshot> = StrengthChanges.decode(prefs.getString(RECORDED, null)).values.toList()

    suspend fun clearLedger() = ledgerLock.withLock { prefs.edit().remove(KEY).remove(RECORDED).apply() }

    /**
     * The ledger checked against daily bars. Bars come from the phone first and NSE after,
     * a few at a time, for at most [MAX_CHECK_SYMBOLS] names.
     */
    suspend fun report(): LedgerReport {
        val marks = marks()
        // Only marks old enough to judge need prices.
        val cutoff = ScoreLedger.dayOf(clock() - 6 * DAY_MS)
        return ScoreLedger.report(marks, barsFor(marks.filter { it.day <= cutoff }))
    }

    /**
     * Each kept score judged against the Nifty and the news since, with what that teaches
     * about the pillars; null when the Nifty's closes could not be read.
     */
    suspend fun review(): PredictionReport? {
        val marks = marks()
        val nifty = guard { market.indexYear("NIFTY 50") }.orEmpty()
        if (nifty.isEmpty()) return null
        // Every scored stock, however recent: old news about it can teach before its scores can.
        val bars = barsFor(marks)
        val stories = bars.keys.associateWith { storyFacts(it) }
        return withContext(Dispatchers.Default) { PredictionReview.report(marks, bars, nifty, stories, clock()) }
    }

    private suspend fun storyFacts(symbol: String): List<StoryFact> = guard { news.storiesForSymbol(symbol).first() }.orEmpty()
        .map { StoryFact(it.article.publishedAt, it.article.title, ResultHeadlines.category(it.article.category, it.article.title, it.article.summary), it.article.outletCount) }

    /** The Nifty's year of closes for [pastCalls]. */
    @Volatile private var niftyRead: NiftyRead? = null

    /** Read once per finished session, however many stocks are opened; [NiftyRead] says when again. */
    private suspend fun niftyCloses(): List<Pair<Long, Double>> {
        val now = clock()
        val session = MarketClock.lastFinal(now).first
        val held = niftyRead
        if (held != null && !held.due(session, now)) return held.closes
        niftyRead = NiftyRead.after(held, guard { market.indexYear("NIFTY 50") }.orEmpty(), session, now)
        return niftyRead?.closes.orEmpty()
    }

    /**
     * One stock's kept scores beside what it did next, from the same bars, closes and stories
     * [review] reads. Nothing is asked for when no score is kept.
     */
    suspend fun pastCalls(symbol: String): PastCalls = withContext(Dispatchers.IO) {
        val own = marksOf(symbol)
        if (own.isEmpty()) return@withContext PastCalls(emptyList())
        val bars = guard { candles.dailyBars(symbol) }.orEmpty()
        val nifty = niftyCloses()
        val stories = storyFacts(symbol.uppercase())
        withContext(Dispatchers.Default) { PastCalls.of(own, bars, nifty, stories, clock()) }
    }

    /** [review], at most once a day. */
    suspend fun reviewDaily(): PredictionReport? {
        val today = ScoreLedger.dayOf(clock())
        if (prefs.getString(REVIEWED, null) == today) return null
        return review()?.also { prefs.edit().putString(REVIEWED, today).apply() }
    }

    private suspend fun barsFor(marks: List<ScoreMark>): Map<String, List<Candle>> = coroutineScope {
        val symbols = marks.groupingBy { it.symbol }.eachCount()
            .entries.sortedByDescending { it.value }.take(MAX_CHECK_SYMBOLS).map { it.key }
        val gate = Semaphore(PARALLEL)
        symbols.map { s -> async { s to gate.withPermit { guard { candles.dailyBars(s) }.orEmpty() } } }
            .awaitAll().toMap()
    }

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val KEY = "marks"
        private const val SWEPT = "swept_day"
        private const val SNAPSHOTS = "snapshots"
        private const val RESTATED = "restated"
        private const val RULES = "rules_version"
        private const val RECORDED = "recorded"
        private const val MAX_SWEEP = 60
        private const val MIN_SWEEP_BARS = 60
        private const val MAX_STORIES = 80
        /** The Nifty 200 and a watchlist. */
        private const val MAX_CHECK_SYMBOLS = 260
        private const val MARKET_INDEX = "NIFTY 200"
        /** Per background sync, so the whole index takes about an hour and a quarter after the close. */
        const val MARKET_SLICE = 40
        private const val MARKET = "market"
        private const val REVIEWED = "reviewed_day"
        private const val MARKET_TRIED = "market_tried"
        private const val MARKET_MARKED = "market_marked"
        private const val PARALLEL = 4
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val RETRY_MS = 30L * 60 * 1000
    }
}
