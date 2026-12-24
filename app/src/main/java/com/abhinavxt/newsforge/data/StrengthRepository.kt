package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.EarningsHistory
import com.abhinavxt.newsforge.core.quote.ResultsStory
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import com.abhinavxt.newsforge.core.research.BuyStrength
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.PredictionReport
import com.abhinavxt.newsforge.core.research.PredictionReview
import com.abhinavxt.newsforge.core.research.LedgerReport
import com.abhinavxt.newsforge.core.research.ScoreLedger
import com.abhinavxt.newsforge.core.research.ScoreMark
import com.abhinavxt.newsforge.core.research.StoryFact
import com.abhinavxt.newsforge.core.research.StrengthChange
import com.abhinavxt.newsforge.core.research.StrengthChanges
import com.abhinavxt.newsforge.core.research.StrengthSnapshot
import com.abhinavxt.newsforge.core.research.StrengthInputs
import com.abhinavxt.newsforge.core.research.Technicals
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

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
) {
    private val prefs = context.applicationContext.getSharedPreferences("score_ledger", Context.MODE_PRIVATE)
    private val ledgerLock = Mutex()

    /** The day's exchange files, fetched at most as often as the repository allows. */
    suspend fun warm() {
        guard { market.refreshFlags() }
        guard { market.refreshDerivatives() }
    }

    /**
     * @param deep also read insider trades, takeover-code deals and pledges: four or more
     *   requests, so for one report at a time, not a ranking.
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
        val insidersJob = if (deep) async { guard { extras.insiderBook(listOf(key)) } } else null
        val stories = storiesJob.await()
        val flags = market.tradeFlags().value
        val derivatives = market.derivatives().value
        val sector = SeedSymbols.SECTORS.sectorOf(key)
        val nifty = market.pulse().value?.indices?.firstOrNull { it.name.equals("NIFTY 50", true) }?.changePercent
        val results = stories.filter { it.article.category == Category.RESULTS }
            .map { ResultsStory(it.article.publishedAt, it.article.title, it.article.sourceName) }
        val insiders = insidersJob?.await()
        StrengthInputs(
            symbol = key,
            nowMillis = clock(),
            bars = bars,
            technicals = technicals,
            snapshot = snapshot,
            quote = quote,
            fundamentals = fundamentals,
            scanHits = hits,
            stories = stories.take(MAX_STORIES).map {
                StoryFact(it.article.publishedAt, it.article.title, it.article.category, it.article.outletCount, it.moveProbability)
            },
            results = if (results.isEmpty() || bars.isEmpty()) emptyList() else EarningsHistory.of(results, bars),
            futures = derivatives.futures[key],
            deliveryPercent = flags.delivery[key],
            market = quotes.breadth().value,
            indexChangePercent = nifty,
            sector = sector?.let { quotes.sectorBreadth().value[it] },
            insiderTrades = insiders?.trades.orEmpty(),
            sast = insiders?.sast.orEmpty(),
            pledge = insiders?.pledges?.get(key),
            bulkDeals = derivatives.bulkDeals.filter { it.symbol == key },
            events = eventsJob.await(),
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
    suspend fun sweep(): Sweep {
        val now = clock()
        // After a weekday's close only: weekends and holidays would repeat Friday's price.
        if (com.abhinavxt.newsforge.core.rank.MarketClock.phase(now) != com.abhinavxt.newsforge.core.rank.MarketPhase.POST_CLOSE) return Sweep(0, emptyList())
        val today = ScoreLedger.dayOf(now)
        if (prefs.getString(SWEPT, null) == today) return Sweep(0, emptyList())
        val deskHeld = guard { news.watchlistView().first() }?.desk.orEmpty()
            .filterValues { it == com.abhinavxt.newsforge.core.notify.WatchTier.HOLDING || it == com.abhinavxt.newsforge.core.notify.WatchTier.LEVERAGED }.keys
        val held = holdings?.symbols().orEmpty() + deskHeld
        val symbols = (held + guard { news.watchlist().first() }.orEmpty()).map { it.uppercase() }.distinct().take(MAX_SWEEP)
        if (symbols.isEmpty()) return Sweep(0, emptyList())
        warm()
        val scored = symbols.mapNotNull { symbol ->
            val bars = guard { candles.series(symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.DAY).first() }.orEmpty()
            if (bars.size < MIN_SWEEP_BARS) return@mapNotNull null
            val snapshot = market.snapshots().value[symbol]
            val quote = quotes.quotes().value[symbol]
            val technicals = Technicals.from(bars, snapshot?.ltp ?: quote?.ltp)
            val hits = com.abhinavxt.newsforge.core.scan.ScanEngine.run(
                symbol, bars, com.abhinavxt.newsforge.core.scan.ScanRule.BUILT_IN, newerThanMillis = now - 5 * DAY_MS,
            )
            val inputs = inputs(symbol, bars, technicals, snapshot, quote, research?.cachedFundamentals(symbol), hits, deep = false)
            val strength = com.abhinavxt.newsforge.core.research.BuyStrengthScorer.score(inputs)
            strength to (snapshot?.ltp ?: quote?.ltp ?: technicals?.last)
        }
        record(scored)
        val changes = keepSnapshots(scored.map { StrengthSnapshot.of(it.first, today) }, held)
        prefs.edit().putString(SWEPT, today).apply()
        return Sweep(scored.size, changes)
    }

    /** Keeps [fresh] as the latest per stock and returns the band changes since the last ones. */
    suspend fun keepSnapshots(fresh: List<StrengthSnapshot>, held: Set<String> = emptySet()): List<StrengthChange> =
        ledgerLock.withLock {
            val previous = latestSnapshots()
            val changes = StrengthChanges.diff(previous, fresh, held)
            val merged = previous + fresh.associateBy { it.symbol }
            prefs.edit().putString(SNAPSHOTS, StrengthChanges.encode(merged.values)).apply()
            changes
        }

    /** The last swing score kept per stock, best first. */
    fun latest(): List<StrengthSnapshot> = latestSnapshots().values.sortedByDescending { it.score }

    private fun latestSnapshots(): Map<String, StrengthSnapshot> = StrengthChanges.decode(prefs.getString(SNAPSHOTS, null))

    /** One stock's kept scores, oldest first. */
    fun history(symbol: String): List<ScoreMark> = marks().filter { it.symbol.equals(symbol, ignoreCase = true) }.sortedBy { it.day }

    // ---- Ledger -------------------------------------------------------------------------

    suspend fun record(scores: List<Pair<BuyStrength, Double?>>) = withContext(Dispatchers.IO) {
        val day = ScoreLedger.dayOf(clock())
        val fresh = scores.mapNotNull { (s, price) ->
            price?.takeIf { it > 0 }?.let { ScoreMark(s.symbol, day, s.score, s.verdict, it, StrengthSnapshot.of(s, day).pillars) }
        }
        if (fresh.isEmpty()) return@withContext
        ledgerLock.withLock {
            val merged = ScoreLedger.record(marks(), fresh)
            prefs.edit().putString(KEY, ScoreLedger.encode(merged)).apply()
        }
    }

    fun marks(): List<ScoreMark> = ScoreLedger.decode(prefs.getString(KEY, null))

    suspend fun clearLedger() = ledgerLock.withLock { prefs.edit().remove(KEY).apply() }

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
        val stories = bars.keys.associateWith { s ->
            guard { news.storiesForSymbol(s).first() }.orEmpty()
                .map { StoryFact(it.article.publishedAt, it.article.title, it.article.category, it.article.outletCount) }
        }
        return withContext(Dispatchers.Default) { PredictionReview.report(marks, bars, nifty, stories, clock()) }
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
        private const val MAX_SWEEP = 60
        private const val MIN_SWEEP_BARS = 60
        private const val MAX_STORIES = 80
        private const val MAX_CHECK_SYMBOLS = 80
        private const val PARALLEL = 4
        private const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
