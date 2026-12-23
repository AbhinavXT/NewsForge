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
import com.abhinavxt.newsforge.core.research.LedgerReport
import com.abhinavxt.newsforge.core.research.ScoreLedger
import com.abhinavxt.newsforge.core.research.ScoreMark
import com.abhinavxt.newsforge.core.research.StoryFact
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

    /**
     * Scores every followed stock once a day after the close, from what the phone already
     * holds (no per-stock requests), so the ledger fills without the reader opening each
     * report. Returns how many were scored; 0 when already done today or still trading.
     */
    suspend fun sweep(): Int {
        val now = clock()
        // After a weekday's close only: weekends and holidays would repeat Friday's price.
        if (com.abhinavxt.newsforge.core.rank.MarketClock.phase(now) != com.abhinavxt.newsforge.core.rank.MarketPhase.POST_CLOSE) return 0
        val today = ScoreLedger.dayOf(now)
        if (prefs.getString(SWEPT, null) == today) return 0
        val symbols = guard { news.watchlist().first() }.orEmpty().take(MAX_SWEEP)
        if (symbols.isEmpty()) return 0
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
        prefs.edit().putString(SWEPT, today).apply()
        return scored.size
    }

    // ---- Ledger -------------------------------------------------------------------------

    suspend fun record(scores: List<Pair<BuyStrength, Double?>>) = withContext(Dispatchers.IO) {
        val day = ScoreLedger.dayOf(clock())
        val fresh = scores.mapNotNull { (s, price) ->
            price?.takeIf { it > 0 }?.let { ScoreMark(s.symbol, day, s.score, s.verdict, it) }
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
     * a few at a time, for at most [MAX_CHECK_SYMBOLS] names with marks old enough to judge.
     */
    suspend fun report(): LedgerReport = coroutineScope {
        val marks = marks()
        val cutoff = ScoreLedger.dayOf(clock() - 6 * DAY_MS)
        val symbols = marks.filter { it.day <= cutoff }.groupingBy { it.symbol }.eachCount()
            .entries.sortedByDescending { it.value }.take(MAX_CHECK_SYMBOLS).map { it.key }
        val gate = Semaphore(PARALLEL)
        val bars = symbols.map { s -> async { s to gate.withPermit { guard { candles.dailyBars(s) }.orEmpty() } } }
            .awaitAll().toMap()
        ScoreLedger.report(marks, bars)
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
        private const val MAX_SWEEP = 60
        private const val MIN_SWEEP_BARS = 60
        private const val MAX_STORIES = 80
        private const val MAX_CHECK_SYMBOLS = 80
        private const val PARALLEL = 4
        private const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
