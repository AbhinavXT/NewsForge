package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.ExchangeQuotes
import com.abhinavxt.newsforge.core.quote.MarketBreadth
import com.abhinavxt.newsforge.core.quote.MarketBreadths
import com.abhinavxt.newsforge.core.quote.SectorBreadth
import com.abhinavxt.newsforge.core.quote.SectorBreadths
import com.abhinavxt.newsforge.core.scan.MarketMovers
import com.abhinavxt.newsforge.core.scan.MarketMoversBuilder
import com.abhinavxt.newsforge.core.scan.ScanAlerts
import com.abhinavxt.newsforge.core.tag.Sector
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.FetchResult
import com.abhinavxt.newsforge.data.net.NseJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Prices for the names in the news, from the exchange.
 *
 * The baseline under the broker login: it needs no account, and it is the exchange
 * publishing its own data rather than anything scraped. One request returns a
 * whole index; only the symbols the feed has actually tagged are kept.
 *
 * Held in memory rather than a table, which looks like a shortcut and is not. A quote is
 * worth showing for twenty-odd minutes and the app is cold-started far less often than
 * that — so a persisted one would be stale in every case where persistence would have
 * helped, and the schema, the migration and the pruning would all exist to serve a row
 * that is discarded on read.
 *
 * Failures are silent by design. No price is an ordinary state here — the endpoint is
 * unofficial, session-gated and occasionally blocks a phone outright — and an error
 * banner over the news because a nice-to-have did not load would be the wrong trade.
 */
class QuoteRepository(
    private val fetcher: FeedFetcher,
    /** Every fetched price is written down, so stories can later be measured against it. */
    private val history: PriceHistoryRepository? = null,
    /** Accumulates each session's volume shape, so "unusually busy" can mean something. */
    private val volume: VolumeHistoryRepository? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val index: String = ExchangeQuotes.DEFAULT_INDEX,
    /**
     * Classifies a constituent for the sector rollup.
     *
     * Injected rather than reached for, because it is the one input that decides whether
     * a sector has enough names to be reportable at all, and a test needs to be able to
     * say so without standing up the whole lexicon.
     */
    private val sectorOf: (String) -> Sector? = SeedSymbols.SECTORS::sectorOf,
    /**
     * One stock's full quote from the exchange's quote page — VWAP, relative volume — for
     * readers without a broker login. Null in tests and wherever only the index list is wanted.
     */
    private val symbolSource: (suspend (String) -> DeskPayload?)? = null,
    /** While true, every row of the index is also held in memory for [today] and [rows]. */
    private val keepRows: () -> Boolean = { false },
) {

    /** Every row of the last index response while [keepRows] held, for the scan alerts: never recorded anywhere. */
    private val indexRows = MutableStateFlow<Map<String, DeskPayload>>(emptyMap())

    /** Kept whether or not anyone is looking, so that the home page has its lists the moment it is shown. */
    private val lastRows = MutableStateFlow<Map<String, DeskPayload>>(emptyMap())

    /** Every row of the last index response that was read, for the home page's lists; each carries its own time. */
    fun rows(): StateFlow<Map<String, DeskPayload>> = lastRows.asStateFlow()

    /** Whether the last request for the index did not work. */
    @Volatile
    var lastFetchFailed = false
        private set

    /** Today's bars so far, of the index rows held and the quotes; a stock not in it is not known today. */
    fun today(): Map<String, DeskPayload> = ScanAlerts.today(indexRows.value + state.value, clock())

    /** Quote-page quotes, overlaid on the index list's thinner ones; see [refreshLive]. */
    private val live = java.util.concurrent.ConcurrentHashMap<String, DeskPayload>()

    /** When each symbol's quote-page quote was last asked for. */
    private val liveAskedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Fetches the full quote for up to [max] of [symbols], each at most every [minGapMillis].
     *
     * The index list says where a stock trades; this says where it trades against VWAP
     * and how busy it is, which every intraday read in the app wants and which otherwise
     * only a broker supplied. One request per stock, so it is spent on what the reader
     * follows or is looking at, not on the whole index.
     */
    suspend fun refreshLive(
        symbols: Collection<String>,
        max: Int = LIVE_PER_PASS,
        minGapMillis: Long = LIVE_GAP_MS,
    ) {
        val source = symbolSource ?: return
        val now = clock()
        val due = symbols.map { it.trim().uppercase() }.distinct()
            .filter { now - (liveAskedAt[it] ?: 0L) >= minGapMillis }
            // Longest unasked first, so a pass cut short is carried on where it stopped.
            .sortedBy { liveAskedAt[it] ?: 0L }
            .take(max)
        if (due.isEmpty()) return
        withContext(ioDispatcher) {
            // Published even when the pass is cut off, so what did arrive is used.
            try {
                for (symbol in due) {
                    liveAskedAt[symbol] = now
                    val quote = try {
                        source(symbol)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "live quote failed: ${e.javaClass.simpleName}")
                        null
                    } ?: continue
                    put(quote)
                }
            } finally {
                state.update(::overlay)
            }
        }
    }

    /** Live prices pushed from the reader's own broker login; laid over the index list like a quote-page quote. */
    fun accept(quotes: List<DeskPayload>) {
        for (q in quotes) put(q.copy(relativeVolume = q.relativeVolume ?: live[q.symbol]?.relativeVolume, yearHigh = live[q.symbol]?.yearHigh, yearLow = live[q.symbol]?.yearLow))
        state.update(::overlay)
    }

    /** Keeps [quote] unless the one already held beats it; see [DeskPayload.yieldsTo]. */
    private fun put(quote: DeskPayload) {
        val held = live[quote.symbol]
        if (held == null || held.yieldsTo(quote, clock())) live[quote.symbol] = quote
    }

    /** [accept], and writes the prices down too. */
    suspend fun file(quotes: List<DeskPayload>) {
        accept(quotes)
        history?.record(quotes)
    }

    /** The index list's quotes with any fresher quote-page quote laid over them. */
    private fun overlay(base: Map<String, DeskPayload>): Map<String, DeskPayload> {
        val now = clock()
        live.entries.removeAll { now - (it.value.timestampMillis ?: 0L) > LIVE_KEEP_MS }
        if (live.isEmpty()) return base
        val out = HashMap(base)
        for ((symbol, quote) in live) {
            val held = out[symbol]
            val wins = when {
                held == null -> true
                held.isDelayed != quote.isDelayed -> held.yieldsTo(quote, now)
                else -> (quote.timestampMillis ?: 0L) >= (held.timestampMillis ?: 0L) - LIVE_TOLERANCE_MS
            }
            if (wins) {
                out[symbol] = quote
            }
        }
        return out
    }

    private val state = MutableStateFlow<Map<String, DeskPayload>>(emptyMap())
    private val breadthState = MutableStateFlow<MarketBreadth?>(null)
    private val sectorState = MutableStateFlow<Map<Sector, SectorBreadth>>(emptyMap())
    private val moversState = MutableStateFlow<MarketMovers?>(null)

    /**
     * The whole index's gainers, losers and new 52-week extremes, from the same rows.
     *
     * Free for the reason [breadth] is: the rows are already parsed when the narrowing to
     * tagged names throws the rest away.
     */
    fun movers(): StateFlow<MarketMovers?> = moversState.asStateFlow()

    /** Latest exchange quotes, by symbol. Empty until the first successful fetch. */
    fun quotes(): StateFlow<Map<String, DeskPayload>> = state.asStateFlow()

    /**
     * What the whole index did, alongside the handful of quotes that were kept.
     *
     * Free: the rows are already parsed and already in memory when the narrowing happens,
     * so this costs a fold over a list that was about to be discarded. Nullable because a
     * response too short to describe a market should read as "no context" rather than as
     * a flat one.
     */
    fun breadth(): StateFlow<MarketBreadth?> = breadthState.asStateFlow()

    /**
     * What each sector did, from the same rows and at the same cost.
     *
     * Empty until a response arrives with enough classified constituents in at least one
     * sector, which on a thin response is the honest answer rather than a set of medians
     * taken over two names each.
     */
    fun sectorBreadth(): StateFlow<Map<Sector, SectorBreadth>> = sectorState.asStateFlow()

    /** Serialises fetches, so three callers arriving together make one request. */
    private val lock = Mutex()

    private var lastFetchedAt = 0L

    /**
     * @param wanted symbols the feed has tagged. Empty means "keep nothing" rather than
     *   "keep everything" — before the first article is stored there is no reason to hold
     *   five hundred quotes, and an empty feed should cost an empty map.
     * @param minGapMillis skip when a fetch finished less than this ago. The live watch
     *   and the open feed both call this on their own timers and would otherwise ask the
     *   exchange twice for a response neither of them could have used differently.
     */
    suspend fun refresh(wanted: Set<String>, minGapMillis: Long = MIN_GAP_MS) {
        val keep = keepRows()
        if (!keep) indexRows.value = emptyMap()
        if (wanted.isEmpty()) {
            state.value = emptyMap()
            if (!keep) return
        }
        lock.withLock {
            if (clock() - lastFetchedAt < minGapMillis) return
            withContext(ioDispatcher) {
                val result = try {
                    fetcher.fetch(
                        url = ExchangeQuotes.urlFor(index),
                        validators = null,
                        // The endpoint refuses anything without a browser session, the
                        // same way the filing feeds do, and priming is already handled.
                        referer = FeedFetcher.NSE_HOME,
                        prime = true,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "quote fetch failed", e)
                    lastFetchFailed = true
                    return@withContext
                }

                if (result !is FetchResult.Success) {
                    Log.w(TAG, "quotes: $result")
                    lastFetchFailed = true
                    return@withContext
                }

                val rows = try {
                    NseJson.rows(result.bytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "quote parse failed", e)
                    lastFetchFailed = true
                    return@withContext
                }
                // An empty set would keep every row.
                val quotes = if (wanted.isEmpty()) emptyList() else ExchangeQuotes.fromRows(rows, wanted, clock())
                val all = ExchangeQuotes.fromRows(rows, emptySet(), clock()).associateBy { it.symbol }
                if (keep) indexRows.value = all
                if (all.isNotEmpty()) lastRows.value = all
                lastFetchFailed = all.isEmpty()
                // Taken from every row, before the narrowing. The four hundred and eighty
                // constituents nobody has tagged are what makes the twenty that were
                // tagged mean anything.
                val marketBreadth = MarketBreadths.fromRows(rows, index, clock())
                // Same rows, same fold, one more pass. The classification is the only
                // extra work, and it happens over a list that was about to be dropped.
                val sectorBreadth =
                    SectorBreadths.fromRows(rows, sectorOf, index, clock())

                lastFetchedAt = clock()
                // Replaced rather than merged. A symbol that has dropped out of the index
                // or out of the news should stop having a price, not keep the last one it
                // had — which would go on ageing invisibly behind a fresh-looking map.
                state.value = overlay(quotes.associateBy { it.symbol })
                // Left alone on a response too short to measure, rather than blanked: a
                // momentary bad response should not make the market context flicker away
                // and back on a screen somebody is reading.
                marketBreadth?.let { breadthState.value = it }
                MarketMoversBuilder.fromRows(rows, index, clock())?.let { moversState.value = it }
                // Same reasoning: an empty result means this response could not say,
                // not that every sector went quiet.
                if (sectorBreadth.isNotEmpty()) sectorState.value = sectorBreadth
                history?.record(quotes)
                history?.prune()
                volume?.record(quotes)
                Log.i(TAG, "quotes: ${quotes.size} of ${wanted.size} wanted")
            }
        }
    }

    private companion object {
        const val TAG = "QuoteRepository"

        /**
         * Exchange data is delayed before it is published, so asking more often than this
         * returns the same numbers and spends the request anyway.
         */
        const val MIN_GAP_MS = 60_000L
        const val LIVE_PER_PASS = 12
        const val LIVE_GAP_MS = 2L * 60 * 1000
        /** A quote-page quote older than this gives way to the index list's. */
        const val LIVE_KEEP_MS = 15L * 60 * 1000
        /** The two calls are stamped a few seconds apart; the richer one wins a near tie. */
        const val LIVE_TOLERANCE_MS = 90_000L
    }
}
