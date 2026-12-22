package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.market.BlockDeal
import com.abhinavxt.newsforge.core.market.BlockDeals
import com.abhinavxt.newsforge.core.market.InstitutionalFlow
import com.abhinavxt.newsforge.core.market.InstitutionalFlows
import com.abhinavxt.newsforge.core.market.PreOpenSnapshot
import com.abhinavxt.newsforge.core.market.PreOpens
import com.abhinavxt.newsforge.core.market.TradeFlagParser
import com.abhinavxt.newsforge.core.market.TradeFlags
import com.abhinavxt.newsforge.core.market.Vix
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.ExchangeQuotes
import com.abhinavxt.newsforge.core.quote.NseHistory
import com.abhinavxt.newsforge.core.quote.OptionChainSummary
import com.abhinavxt.newsforge.core.quote.OptionChains
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.MarketMoversBuilder
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.FetchResult
import com.abhinavxt.newsforge.data.net.NseJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * The exchange's other public data: index membership, daily history and option chains.
 *
 * All through the shared fetcher with NSE's session priming, and all quiet on failure —
 * the same terms as [QuoteRepository]. These endpoints are unofficial; a refusal is an
 * ordinary answer and the screens say "not available" rather than raising an error.
 */
class MarketDataRepository(
    private val fetcher: FeedFetcher,
    private val preferences: ScanPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** Constituents of [index], refreshed at most weekly; the cached list on failure. */
    suspend fun members(index: String): List<String> = withContext(Dispatchers.IO) {
        val (held, at) = preferences.members(index)
        if (held.isNotEmpty() && clock() - at < MEMBERS_MAX_AGE_MS) return@withContext held
        val bytes = get(ExchangeQuotes.urlFor(index)) ?: return@withContext held
        val fresh = runCatching { MarketMoversBuilder.members(NseJson.rows(bytes), index) }.getOrDefault(emptyList())
        if (fresh.isEmpty()) return@withContext held
        preferences.setMembers(index, fresh, clock())
        fresh
    }

    /**
     * Daily bars from the exchange; null when it would not answer.
     *
     * @param bars how many the caller wants. A top-up of a few sessions is one window; a
     *   backfill is a year, four windows.
     */
    suspend fun history(symbol: String, bars: Int = 300): List<Candle>? = withContext(Dispatchers.IO) {
        val today = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
        // Windows on the current route, newest first; one that fails ends the walk, since
        // the next one back would fail the same way. The old route is the last resort.
        val rows = ArrayList<Map<String, String?>>()
        val windows = if (bars <= TOP_UP_LIMIT) 1 else NseHistory.YEAR_WINDOWS
        for (end in NseHistory.windowEnds(today, windows)) {
            val bytes = get(NseHistory.nextApiUrlFor(symbol, end)) ?: break
            val page = runCatching { NseJson.rows(bytes) }.getOrNull() ?: break
            if (page.isEmpty()) break
            rows += page
        }
        if (rows.isEmpty()) {
            get(NseHistory.urlFor(symbol, today))?.let { bytes ->
                runCatching { NseJson.rows(bytes) }.getOrNull()?.let { rows += it }
            }
        }
        NseHistory.parse(rows).takeIf { it.isNotEmpty() }
    }

    /**
     * The nearest expiry's chain for an index (`NIFTY`, `BANKNIFTY`).
     *
     * The current endpoint wants an expiry, which comes from the contract-info call; the
     * older one returned every expiry at once and is tried when the first route fails.
     */
    suspend fun optionChain(symbol: String): OptionChainSummary? = withContext(Dispatchers.IO) {
        val expiry = get("$NSE_API/option-chain-contract-info?symbol=$symbol")
            ?.let { NseJson.expiries(it) }
            ?.minByOrNull { OptionChains.parseExpiry(it) ?: Long.MAX_VALUE }
        val routes = buildList {
            if (expiry != null) {
                add("$NSE_API/option-chain-v3?type=Indices&symbol=$symbol&expiry=" + expiry.replace(" ", "%20"))
            }
            add("$NSE_API/option-chain-indices?symbol=$symbol")
        }
        for (url in routes) {
            val bytes = get(url) ?: continue
            val (rows, underlying) = runCatching { NseJson.optionChain(bytes) }.getOrNull() ?: continue
            OptionChains.summarise(symbol, rows, underlying, clock(), expiry)?.let { return@withContext it }
            // An expiry the rows do not carry: summarise whatever is nearest instead.
            OptionChains.summarise(symbol, rows, underlying, clock())?.let { return@withContext it }
        }
        null
    }

    private val preOpenState = kotlinx.coroutines.flow.MutableStateFlow<PreOpenSnapshot?>(null)
    private val flagsState = kotlinx.coroutines.flow.MutableStateFlow(TradeFlags())
    private val moodState = kotlinx.coroutines.flow.MutableStateFlow<MoodInputsPart?>(null)
    private val blockState = kotlinx.coroutines.flow.MutableStateFlow<List<BlockDeal>>(emptyList())

    /** India VIX and the latest FII flow: the parts of the mood the quote fetch lacks. */
    data class MoodInputsPart(
        val vix: Double?,
        val vixChange: Double?,
        val flows: List<InstitutionalFlow>,
        val atMillis: Long,
    )

    fun preOpenSnapshot(): kotlinx.coroutines.flow.StateFlow<PreOpenSnapshot?> = preOpenState
    fun tradeFlags(): kotlinx.coroutines.flow.StateFlow<TradeFlags> = flagsState
    fun moodInputs(): kotlinx.coroutines.flow.StateFlow<MoodInputsPart?> = moodState
    fun blockDeals(): kotlinx.coroutines.flow.StateFlow<List<BlockDeal>> = blockState

    private val cueState = kotlinx.coroutines.flow.MutableStateFlow<com.abhinavxt.newsforge.core.quote.OvernightCue?>(null)
    private val snapshotState =
        kotlinx.coroutines.flow.MutableStateFlow<Map<String, com.abhinavxt.newsforge.core.quote.SymbolSnapshot>>(emptyMap())

    fun overnightCue(): kotlinx.coroutines.flow.StateFlow<com.abhinavxt.newsforge.core.quote.OvernightCue?> = cueState

    /** The latest quote-page snapshot per symbol: VWAP, book, delivery, band. */
    fun snapshots(): kotlinx.coroutines.flow.StateFlow<Map<String, com.abhinavxt.newsforge.core.quote.SymbolSnapshot>> =
        snapshotState

    /** One stock's live quote from NSE's quote page, kept in [snapshots]. */
    suspend fun symbolQuote(symbol: String): com.abhinavxt.newsforge.core.quote.SymbolSnapshot? = withContext(Dispatchers.IO) {
        val bytes = get(com.abhinavxt.newsforge.core.quote.NseSymbolQuotes.url(symbol)) ?: return@withContext null
        val snapshot = com.abhinavxt.newsforge.core.quote.NseSymbolQuotes.parse(NseJson.flattenFirst(bytes, "equityResponse"))
            ?: return@withContext null
        snapshotState.value = snapshotState.value + (snapshot.symbol to snapshot)
        snapshot
    }

    /** Today's bars of [minutes] from NSE's price line; empty when it has none. */
    suspend fun intraday(symbol: String, minutes: Int): List<Candle> = withContext(Dispatchers.IO) {
        val bytes = get(com.abhinavxt.newsforge.core.quote.NseIntradayBars.url(symbol)) ?: return@withContext emptyList()
        com.abhinavxt.newsforge.core.quote.NseIntradayBars.bars(NseJson.graphPoints(bytes), minutes)
    }

    /** Gift Nifty and USD/INR, at most every [MOOD_GAP_MS]. */
    suspend fun refreshCue(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!force && cueState.value != null && clock() - cueAt < MOOD_GAP_MS) return@withContext
        val bytes = get("$NSE_API/NextApi/apiClient?functionName=getGiftNifty") ?: return@withContext
        NseJson.overnightCue(bytes)?.let {
            cueState.value = it
            cueAt = clock()
        }
    }

    @Volatile
    private var cueAt = 0L

    /** The F&O pre-open auction; kept as the last good snapshot when NSE has nothing. */
    suspend fun refreshPreOpen(category: String = PreOpens.DEFAULT_CATEGORY): PreOpenSnapshot? = withContext(Dispatchers.IO) {
        val bytes = get(PreOpens.url(category)) ?: return@withContext preOpenState.value
        val rows = runCatching { NseJson.rows(bytes) }.getOrDefault(emptyList())
        val snapshot = PreOpens.parse(rows, NseJson.meta(bytes), clock())
        if (snapshot.rows.isNotEmpty()) preOpenState.value = snapshot
        preOpenState.value
    }

    /** VIX and FII/DII flows, at most every [MOOD_GAP_MS]. */
    suspend fun refreshMood(force: Boolean = false) = withContext(Dispatchers.IO) {
        val held = moodState.value
        if (!force && held != null && clock() - held.atMillis < MOOD_GAP_MS) return@withContext
        val vix = get("$NSE_API/allIndices")?.let { runCatching { Vix.from(NseJson.rows(it)) }.getOrNull() }
        val flows = get("$NSE_API/fiidiiTradeReact")
            ?.let { runCatching { InstitutionalFlows.parse(NseJson.rows(it)) }.getOrDefault(emptyList()) }
            .orEmpty()
        if (vix != null || flows.isNotEmpty()) {
            moodState.value = MoodInputsPart(vix?.first, vix?.second, flows, clock())
        }
    }

    /**
     * The daily restriction files: F&O ban, price bands, surveillance and delivery.
     *
     * Each refreshed on its own and kept when a fetch fails, at most every [FLAGS_GAP_MS]:
     * they change once a day, and the band list alone is forty kilobytes.
     */
    suspend fun refreshFlags(force: Boolean = false) = withContext(Dispatchers.IO) {
        val held = flagsState.value
        if (!force && clock() - held.fetchedAtMillis < FLAGS_GAP_MS) return@withContext
        val ban = getArchive("$ARCHIVES/content/fo/fo_secban.csv")?.let { TradeFlagParser.fnoBan(it) }
        val bands = getArchive("$ARCHIVES/content/equities/sec_list.csv")?.let { TradeFlagParser.priceBands(it) }
        val asm = get("$NSE_API/reportASM")
            ?.let { TradeFlagParser.surveillance(NseJson.rowsUnder(it, "longterm", "shortterm")) }
        val (delivery, deliveryDate) = latestDelivery() ?: (null to null)
        flagsState.value = TradeFlags(
            fnoBan = ban ?: held.fnoBan,
            priceBands = bands?.takeIf { it.isNotEmpty() } ?: held.priceBands,
            surveillance = asm?.takeIf { it.isNotEmpty() } ?: held.surveillance,
            delivery = delivery ?: held.delivery,
            deliveryDate = deliveryDate ?: held.deliveryDate,
            fetchedAtMillis = clock(),
        )
    }

    /** The newest full bhavcopy, walking back from today over at most a week of days. */
    private suspend fun latestDelivery(): Pair<Map<String, Double>, String>? {
        var day = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
        repeat(7) {
            if (day.dayOfWeek != java.time.DayOfWeek.SATURDAY && day.dayOfWeek != java.time.DayOfWeek.SUNDAY) {
                val name = day.format(java.time.format.DateTimeFormatter.ofPattern("ddMMyyyy"))
                val csv = getArchive("$ARCHIVES/products/content/sec_bhavdata_full_$name.csv")
                val parsed = csv?.let { TradeFlagParser.delivery(it) }
                if (!parsed.isNullOrEmpty()) return parsed to day.toString()
            }
            day = day.minusDays(1)
        }
        return null
    }

    /** Today's block-window deals. */
    suspend fun refreshBlockDeals() = withContext(Dispatchers.IO) {
        val bytes = get("$NSE_API/NextApi/apiClient/marketWatchApi?functionName=getBlockDealsData") ?: return@withContext
        val deals = runCatching { BlockDeals.parse(NseJson.rows(bytes)) }.getOrDefault(emptyList())
        blockState.value = deals
    }

    /** A plain file from NSE's archive host, which needs no session. */
    private suspend fun getArchive(url: String): String? {
        val result = try {
            fetcher.fetch(url = url, validators = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "archive fetch failed: $url", e)
            return null
        }
        if (result !is FetchResult.Success) return null
        val text = result.bytes.decodeToString()
        // A missing file comes back as an HTML page with a 200 often enough to check.
        return text.takeUnless { it.trimStart().startsWith("<") }
    }

    private suspend fun get(url: String): ByteArray? {
        val result = try {
            fetcher.fetch(url = url, validators = null, referer = FeedFetcher.NSE_HOME, prime = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fetch failed: $url", e)
            return null
        }
        if (result !is FetchResult.Success) {
            Log.w(TAG, "$url: $result")
            return null
        }
        return result.bytes
    }

    private companion object {
        const val TAG = "MarketData"
        const val NSE_API = "https://www.nseindia.com/api"
        const val ARCHIVES = "https://nsearchives.nseindia.com"
        const val MOOD_GAP_MS = 5L * 60 * 1000
        const val FLAGS_GAP_MS = 6L * 60 * 60 * 1000
        /** Up to this many bars fit in one ninety-day window. */
        const val TOP_UP_LIMIT = 50
        const val MEMBERS_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    }
}
