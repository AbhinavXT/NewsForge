package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.feed.NseSession
import com.abhinavxt.newsforge.core.market.BlockDeal
import com.abhinavxt.newsforge.core.market.BlockDeals
import com.abhinavxt.newsforge.core.market.Derivatives
import com.abhinavxt.newsforge.core.market.DerivativesDay
import com.abhinavxt.newsforge.core.market.ExchangePulse
import com.abhinavxt.newsforge.core.market.ExchangePulseParser
import com.abhinavxt.newsforge.core.market.SnapshotList
import com.abhinavxt.newsforge.core.market.SymbolMeta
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
import com.abhinavxt.newsforge.core.quote.NseSeries
import com.abhinavxt.newsforge.core.quote.OptionChainSummary
import com.abhinavxt.newsforge.core.quote.OptionChains
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.MarketMoversBuilder
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.FetchResult
import com.abhinavxt.newsforge.data.net.NseJson
import com.abhinavxt.newsforge.data.net.NsePrimer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.time.Instant

/** What asking for one day's file gave. */
sealed interface DayFile {
    class Csv(val text: String) : DayFile
    /** There is no file of that day: the server says so. */
    data object Absent : DayFile
    /** Another day's file came in its place, which NSE does for a day without a session. */
    data object OtherDay : DayFile
    /** NSE turned the request away; nothing more is asked for a while. */
    data object Refused : DayFile
    /** No connection, a timeout or a fault at the server: worth another try soon. */
    data object NoAnswer : DayFile
    /** Anything else, such as a page in place of the file, which says nothing about the day. */
    data object Failed : DayFile

    companion object {
        fun of(text: String, day: java.time.LocalDate): DayFile =
            if ((com.abhinavxt.newsforge.core.market.DeliveryHistory.dateOf(text) ?: day) == day) Csv(text) else OtherDay

        /** Why no text came: the HTTP [status], -1 when the request never completed, null when a page came instead. */
        fun without(status: Int?): DayFile = when {
            status == null -> Failed
            status == 404 -> Absent
            status == 401 || status == 403 || status == 429 -> Refused
            // A 200 without a body was cut off on the way.
            status < 300 || status == 408 || status >= 500 -> NoAnswer
            else -> Failed
        }
    }
}

/** The exchange's index values, and when they were read. */
data class Headline(val indices: List<com.abhinavxt.newsforge.core.market.HeadlineIndex> = emptyList(), val atMillis: Long = 0L) {
    companion object {
        /** The least time between two requests for the indices alone. */
        const val GAP_MS = 2L * 60 * 1000
    }
}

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
    /** Where [SeriesNotes] are kept; null keeps them in memory only. */
    seriesFile: java.io.File? = null,
    /** The market's ex-dates, asked only when a history has a gap to size. */
    private val priceEvents: suspend () -> PriceEvents? = { null },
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

    /** Every constituent of [index] with today's open, range, last price and volume, in one request. */
    suspend fun indexQuotes(index: String): List<com.abhinavxt.newsforge.core.desk.DeskPayload> = withContext(Dispatchers.IO) {
        val bytes = get(ExchangeQuotes.urlFor(index)) ?: return@withContext emptyList()
        runCatching { ExchangeQuotes.fromRows(NseJson.rows(bytes), emptySet(), clock()) }.getOrDefault(emptyList())
    }

    /**
     * Daily bars from the exchange; null when it would not answer.
     *
     * @param bars how many the caller wants. A top-up of a few sessions is one window; a
     *   backfill is a year, four windows.
     */
    suspend fun history(symbol: String, bars: Int = 300): List<Candle>? = fetched(symbol, bars).bars.takeIf { it.isNotEmpty() }

    /** [history] for a store, which says when it has written it down. */
    suspend fun fetched(symbol: String, bars: Int): FetchedHistory {
        val key = symbol.trim().uppercase()
        val read = read(key, bars)
        val actions = com.abhinavxt.newsforge.core.quote.CorporateActions
        val listed = if (actions.actions(read.days.map { it.bar }).isEmpty()) null else priceEvents()
        val sized = HashMap<Long, Boolean>()
        val bars = actions.adjustDays(read.days, sized) { from, to -> listed?.between(key, from, to).orEmpty() }
        return FetchedHistory(bars, read.complete, sized = sized) {
            read.found.forEach { seriesNotes.stored(key, it) }
            if (read.found.isNotEmpty()) seriesNotes.save()
        }
    }

    /** NSE's daily bars as traded, before splits and bonuses are adjusted out. */
    suspend fun rawHistory(symbol: String, bars: Int = 300): List<Candle>? =
        read(symbol.trim().uppercase(), bars).days.map { it.bar }.takeIf { it.isNotEmpty() }

    /** [found] are the days before which the other series had the missing sessions. */
    private class Read(val days: List<NseHistory.Day>, val complete: Boolean, val found: List<java.time.LocalDate>)

    private suspend fun read(key: String, bars: Int): Read = withContext(Dispatchers.IO) {
        val today = today()
        // Past a year (the backtest asks for two), one more ~62-session window per step.
        val windows = when {
            bars <= TOP_UP_LIMIT -> 1
            bars <= 300 -> NseHistory.YEAR_WINDOWS
            else -> (bars / 60 + 1).coerceAtMost(NseHistory.MAX_WINDOWS)
        }
        val topUp = windows == 1
        val start = seriesNow(key)
        val found = ArrayList<java.time.LocalDate>()
        var complete = true
        // Windows on the current route, newest first; one that fails ends the walk, since
        // the next one back would fail the same way. The old route is the last resort.
        var days = try {
            NseSeries.walk(
                today, windows, start,
                mayAsk = { before -> seriesNotes.mayAsk(key, before, topUp, fromBe = start == NseSeries.BE) },
                asked = { before, any ->
                    seriesNotes.asked(key, before, any)
                    if (any && before != null) found += before
                },
                cut = { complete = false },
            ) { series, to, back ->
                get(NseHistory.nextApiUrlFor(key, to, back, series))?.let { runCatching { NseHistory.days(NseJson.rows(it)) }.getOrNull() }
            }.also { got -> got.lastOrNull()?.let { seriesNotes.newest(key, it.series) } }
        } finally {
            seriesNotes.save()
        }
        // Sessions not asked for again leave a gap here. What lies before it is stored, perhaps restated for a split inside it.
        if (topUp) days.indexOfLast { seriesNotes.isStored(key, it.day) }.let { if (it > 0) days = days.drop(it) }
        if (days.isEmpty()) {
            days = get(NseHistory.urlFor(key, today))?.let { runCatching { NseHistory.days(NseJson.rows(it)) }.getOrNull() }.orEmpty()
        }
        Read(days, complete, found)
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

    /**
     * Every strike of one expiry, with prices and IV, for an index or an F&O stock.
     *
     * @param expiry as NSE writes it ("29-Dec-2026"); the nearest when null.
     */
    suspend fun optionLadder(symbol: String, expiry: String? = null): com.abhinavxt.newsforge.core.quote.OptionLadder? =
        withContext(Dispatchers.IO) {
            val clean = symbol.trim().uppercase(java.util.Locale.US)
            val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
            val expiries = get("$NSE_API/option-chain-contract-info?symbol=$encoded")
                ?.let { NseJson.expiries(it) }
                .orEmpty()
                .sortedBy { OptionChains.parseExpiry(it) ?: Long.MAX_VALUE }
            val wanted = expiry ?: expiries.firstOrNull()
            val type = if (clean in com.abhinavxt.newsforge.core.quote.OptionLadders.INDICES) "Indices" else "Equity"
            val routes = buildList {
                if (wanted != null) {
                    add("$NSE_API/option-chain-v3?type=$type&symbol=$encoded&expiry=" + wanted.replace(" ", "%20"))
                }
                if (type == "Indices") add("$NSE_API/option-chain-indices?symbol=$encoded")
                else add("$NSE_API/option-chain-equities?symbol=$encoded")
            }
            for (url in routes) {
                val bytes = get(url) ?: continue
                val (rows, underlying) = runCatching { NseJson.optionChain(bytes) }.getOrNull() ?: continue
                com.abhinavxt.newsforge.core.quote.OptionLadders.from(clean, rows, underlying, expiries, clock(), wanted)
                    ?.let { return@withContext it }
            }
            null
        }

    /** Every constituent row of an index (`NIFTY 50`, `NIFTY 500`, `NIFTY BANK`…), as NSE sends it. */
    suspend fun indexRows(index: String): List<Map<String, String?>>? = withContext(Dispatchers.IO) {
        val bytes = get(ExchangeQuotes.urlFor(index)) ?: return@withContext null
        runCatching { NseJson.rows(bytes) }.getOrNull()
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

    private val silent = kotlinx.coroutines.flow.MutableStateFlow(emptyMap<String, Long>())

    /** Symbols whose last quote request NSE did not answer, with when it was asked. */
    fun unanswered(): kotlinx.coroutines.flow.StateFlow<Map<String, Long>> = silent

    /** The day NSE last said it has no quote for a symbol. [symbolQuote] still asks: NSE can say so by mistake. */
    private val noQuote = java.util.concurrent.ConcurrentHashMap<String, java.time.LocalDate>()

    private fun today() = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()

    fun hasNoQuote(symbol: String): Boolean = noQuote[symbol.trim().uppercase()] == today()

    private val seriesNotes = SeriesNotes(seriesFile, ::today)

    /** The day and series of a stock's last quote. */
    private val quotedSeries = java.util.concurrent.ConcurrentHashMap<String, Pair<java.time.LocalDate, String>>()

    /** When neither series had a quote, which can pass in a moment and says nothing of the series. */
    private val noneAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * One stock's live quote from NSE's quote page, kept in [snapshots]. NSE answers EQ for a stock in BE with
     * everything empty; BE is then asked, and goes first for the rest of the day when it has the quote.
     */
    suspend fun symbolQuote(symbol: String): com.abhinavxt.newsforge.core.quote.SymbolSnapshot? = withContext(Dispatchers.IO) {
        val key = symbol.trim().uppercase()
        var series = quotedSeries[key]?.takeIf { it.first == today() }?.second ?: NseSeries.EQ
        var fields = quoteFields(key, series) ?: return@withContext null
        if (fields.isNotEmpty() && fields["symbol"] == null) {
            if (noneAt[key]?.let { clock() - it in 0 until NONE_GAP_MS } == true) return@withContext null
            series = NseSeries.other(series)
            fields = quoteFields(key, series) ?: return@withContext null
            if (fields.isNotEmpty() && fields["symbol"] == null) noneAt[key] = clock()
        }
        if (fields["symbol"] != null) {
            quotedSeries[key] = today() to series
            // Kept past the process: a trade-to-trade stock must still be known as one later.
            val noted = seriesNotes.beNotedOn(key)
            if (if (series == NseSeries.BE) noted != today() else noted != null) {
                seriesNotes.newest(key, series)
                seriesNotes.save()
            }
        }
        val snapshot = com.abhinavxt.newsforge.core.quote.NseSymbolQuotes.parse(fields)
            ?.copy(fetchedAtMillis = clock()) ?: return@withContext null
        noQuote.remove(key)
        snapshotState.value = snapshotState.value + (snapshot.symbol to snapshot)
        snapshot
    }

    private suspend fun quoteFields(key: String, series: String): Map<String, String?>? {
        val fields = get(com.abhinavxt.newsforge.core.quote.NseSymbolQuotes.url(key, series), notFound = { noQuote[key] = today() })
            ?.let { NseJson.flattenFirst(it, "equityResponse") }
        silent.update { com.abhinavxt.newsforge.core.quote.Silences.note(it, key, fields != null || hasNoQuote(key), clock()) }
        return fields
    }

    /** The series of today's quote of a stock; null when there was none. */
    fun quotedSeriesToday(symbol: String): String? = quotedSeries[symbol.trim().uppercase()]?.takeIf { it.first == today() }?.second

    /** The day NSE last gave a stock as in BE; null when it has not lately. */
    fun beNotedOn(symbol: String): java.time.LocalDate? = seriesNotes.beNotedOn(symbol.trim().uppercase())

    /** The series a stock trades in as far as the phone knows, without a request. */
    private fun seriesNow(symbol: String): String {
        val key = symbol.trim().uppercase()
        return quotedSeries[key]?.takeIf { it.first == today() }?.second ?: if (seriesNotes.inBe(key)) NseSeries.BE else NseSeries.EQ
    }

    /** Today's bars of [minutes] from NSE's price line; empty when it has none. */
    suspend fun intraday(symbol: String, minutes: Int): List<Candle> = withContext(Dispatchers.IO) {
        val bytes = get(com.abhinavxt.newsforge.core.quote.NseIntradayBars.url(symbol, seriesNow(symbol))) ?: return@withContext emptyList()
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

    /** When [overnightCue] was last read. */
    val cueAtMillis: Long get() = cueAt

    /** When the pulse's breadth and indices were each last read; a failed call keeps the older ones. */
    @Volatile
    var statsAtMillis = 0L
        private set

    @Volatile
    var indicesAtMillis = 0L
        private set

    /** The F&O pre-open auction; kept as the last good snapshot when NSE has nothing. */
    suspend fun refreshPreOpen(category: String = PreOpens.DEFAULT_CATEGORY): PreOpenSnapshot? = withContext(Dispatchers.IO) {
        val bytes = get(PreOpens.url(category)) ?: return@withContext preOpenState.value
        val rows = runCatching { NseJson.rows(bytes) }.getOrDefault(emptyList())
        val snapshot = PreOpens.parse(rows, NseJson.meta(bytes), clock())
        if (snapshot.rows.isNotEmpty()) preOpenState.value = snapshot
        preOpenState.value
    }

    /** An index's daily closes from NSE's index chart, as (millis, close); [flag] is 1Y, 5Y or 10Y. */
    suspend fun indexYear(index: String, flag: String = "1Y"): List<Pair<Long, Double>> = withContext(Dispatchers.IO) {
        val url = "$NSE_API/NextApi/apiClient/marketWatchApi?functionName=getIndexChart&identifier=" +
            java.net.URLEncoder.encode(index, "UTF-8").replace("+", "%20") + "&flag=$flag"
        val bytes = get(url) ?: return@withContext emptyList()
        NseJson.graphPoints(bytes).map { it.wallMillis to it.price }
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
        val limitUse = latestArchive({ "$ARCHIVES/archives/nsccl/mwpl/combineoi_${it.format(DDMMYYYY)}.zip" }) { bytes ->
            Derivatives.fromZip(bytes) { lines -> Derivatives.limitUse(lines.joinToString("\n")) }?.takeIf { it.isNotEmpty() }
        }?.first
        flagsState.value = TradeFlags(
            fnoBan = ban ?: held.fnoBan,
            priceBands = bands?.takeIf { it.isNotEmpty() } ?: held.priceBands,
            surveillance = asm?.takeIf { it.isNotEmpty() } ?: held.surveillance,
            delivery = delivery ?: held.delivery,
            deliveryDate = deliveryDate ?: held.deliveryDate,
            limitUse = limitUse ?: held.limitUse,
            fetchedAtMillis = clock(),
        )
    }

    /** Set by the app to read through the one queue for daily files. */
    var dayDelivery: suspend (java.time.LocalDate) -> Map<String, Double>? = { day -> dailyPrices(day)?.let { TradeFlagParser.delivery(it) } }

    /** NSE's file of every share's prices, volume and delivery on [day]; null when it did not come. */
    suspend fun dailyPrices(day: java.time.LocalDate): String? = (dailyFile(day) as? DayFile.Csv)?.text

    /** [dailyPrices], telling a file that does not exist from one that could not be had. */
    suspend fun dailyFile(day: java.time.LocalDate): DayFile {
        var status: Int? = null
        val text = getArchive("$ARCHIVES/products/content/sec_bhavdata_full_${day.format(DDMMYYYY)}.csv") { status = it }
        return text?.let { DayFile.of(it, day) } ?: DayFile.without(status)
    }

    /** The newest full bhavcopy, walking back from today over at most a week of days. */
    private suspend fun latestDelivery(): Pair<Map<String, Double>, String>? {
        var day = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
        repeat(7) {
            if (MarketClock.isTradingDay(day)) {
                val parsed = dayDelivery(day)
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

    private val pulseState = kotlinx.coroutines.flow.MutableStateFlow<ExchangePulse?>(null)

    /** The exchange's indices as last read by [refreshIndices] or [refreshPulse]; empty before either. */
    val headline: kotlinx.coroutines.flow.StateFlow<Headline> get() = headlineState

    private val headlineState = kotlinx.coroutines.flow.MutableStateFlow(Headline())

    @Volatile
    private var headlineAskedAt = 0L

    /**
     * The index call of [refreshPulse] alone, for the home page's header: at most every
     * [Headline.GAP_MS], whether or not the last one was answered. When to ask is the caller's choice.
     */
    suspend fun refreshIndices(): Unit = withContext(Dispatchers.IO) {
        val last = maxOf(headlineAskedAt, headlineState.value.atMillis)
        if (last != 0L && clock() - last < Headline.GAP_MS) return@withContext
        headlineAskedAt = clock()
        val indices = get("$NEXT_API?functionName=getIndexData&type=All")
            ?.let { runCatching { ExchangePulseParser.indices(NseJson.rows(it)) }.getOrNull() }
        if (indices.isNullOrEmpty()) return@withContext
        headlineState.value = Headline(indices, clock())
        // The pulse's own age is left alone, so that the rest of it is still read when due.
        pulseState.value?.let {
            pulseState.value = it.copy(indices = indices)
            indicesAtMillis = clock()
        }
    }
    private val derivativesState = kotlinx.coroutines.flow.MutableStateFlow(DerivativesDay())
    private val metaCache = java.util.concurrent.ConcurrentHashMap<String, SymbolMeta>()

    /** The exchange's whole-market read: breadth, indices, busiest options, turnover, lists. */
    fun pulse(): kotlinx.coroutines.flow.StateFlow<ExchangePulse?> = pulseState

    /** Yesterday's futures open interest, participant positions and bulk deals. */
    fun derivatives(): kotlinx.coroutines.flow.StateFlow<DerivativesDay> = derivativesState

    /**
     * The home page's market calls, at most every [MOOD_GAP_MS]. Each part is kept from
     * the last good fetch when its call fails, so one refusal does not blank the card.
     */
    suspend fun refreshPulse(force: Boolean = false) = withContext(Dispatchers.IO) {
        val held = pulseState.value
        if (!force && held != null && clock() - held.atMillis < MOOD_GAP_MS) return@withContext
        val stats = get("$NEXT_API?functionName=getMarketStatistics")
            ?.let { ExchangePulseParser.stats(NseJson.flatten(it)) }
        val indices = get("$NEXT_API?functionName=getIndexData&type=All")
            ?.let { runCatching { ExchangePulseParser.indices(NseJson.rows(it)) }.getOrNull() }
        val active = get("$NEXT_API?functionName=getActiveContracts")?.let { bytes ->
            ExchangePulseParser.activeOptions(
                NseJson.arrays(bytes, "mostActiveCall", "mostActivePut", "mostActiveContractbyOI"),
                NseJson.meta(bytes)["as_on_date"],
            )
        }
        val turnover = get("$NEXT_API?functionName=getMarketTurnover")
            ?.let { runCatching { ExchangePulseParser.turnover(NseJson.rows(it)) }.getOrNull() }
        val ipo = get("$NEXT_API?functionName=getIpoTracker")
            ?.let { runCatching { ExchangePulseParser.ipo(NseJson.rows(it).firstOrNull()) }.getOrNull() }
        val movers = LinkedHashMap<SnapshotList, List<com.abhinavxt.newsforge.core.market.SnapshotMover>>()
        var stamp: String? = null
        for (list in SnapshotList.entries) {
            val bytes = get("$NEXT_API?functionName=getMarketSnapshot&type=${list.code}") ?: continue
            val rows = ExchangePulseParser.movers(NseJson.arrays(bytes, list.key)[list.key].orEmpty())
            if (rows.isNotEmpty()) movers[list] = rows
            stamp = stamp ?: NseJson.flatten(bytes)["data.Timestamp"]
        }
        if (stats == null && indices.isNullOrEmpty() && active == null && turnover.isNullOrEmpty() && movers.isEmpty()) {
            return@withContext
        }
        if (stats != null) statsAtMillis = clock()
        if (!indices.isNullOrEmpty()) {
            indicesAtMillis = clock()
            headlineState.value = Headline(indices, clock())
        }
        pulseState.value = ExchangePulse(
            stats = stats ?: held?.stats,
            indices = indices?.takeIf { it.isNotEmpty() } ?: held?.indices.orEmpty(),
            activeOptions = active ?: held?.activeOptions,
            turnover = turnover?.takeIf { it.isNotEmpty() } ?: held?.turnover.orEmpty(),
            ipo = ipo ?: held?.ipo,
            movers = movers.ifEmpty { held?.movers.orEmpty() },
            moversStampedAt = stamp ?: held?.moversStampedAt,
            atMillis = clock(),
        )
    }

    /**
     * The end-of-day derivatives files, at most every [FLAGS_GAP_MS]: the F&O bhavcopy
     * for futures open interest (a 1.4 MB zip), participant-wise open interest for the
     * same session, and the latest bulk and block deal files. Without the futures file the
     * next try is due after [FLAGS_RETRY_MS] instead.
     */
    suspend fun refreshDerivatives(force: Boolean = false) = withContext(Dispatchers.IO) {
        val held = derivativesState.value
        if (!force && clock() - held.fetchedAtMillis < FLAGS_GAP_MS) return@withContext
        val futures = latestArchive({ "$ARCHIVES/content/fo/BhavCopy_NSE_FO_0_0_0_${it.format(YYYYMMDD)}_F_0000.csv.zip" }) { bytes ->
            Derivatives.fromZip(bytes) { lines -> Derivatives.futures(lines) }?.takeIf { it.second.isNotEmpty() }
        }
        val day = futures?.second
        // The participant file for the bhavcopy's session, so the two describe one day.
        val participants = (day?.let { listOf(it) } ?: lastWeekdays(7)).firstNotNullOfOrNull { d ->
            getArchive("$ARCHIVES/content/nsccl/fao_participant_oi_${d.format(DDMMYYYY)}.csv")
                ?.let { Derivatives.participants(it) }?.takeIf { it.isNotEmpty() }
        }
        val bulk = getArchive("$ARCHIVES/content/equities/bulk.csv")?.let { Derivatives.deals(it, block = false) }
        val block = getArchive("$ARCHIVES/content/equities/block.csv")?.let { Derivatives.deals(it, block = true) }
        val deals = if (bulk == null && block == null) null else (bulk.orEmpty() + block.orEmpty()).sortedByDescending { it.valueRupees }
        derivativesState.value = DerivativesDay(
            date = futures?.first?.first ?: day?.toString() ?: held.date,
            futures = futures?.first?.second ?: held.futures,
            participants = participants ?: held.participants,
            bulkDeals = deals ?: held.bulkDeals,
            fetchedAtMillis = if (futures != null) clock() else clock() - FLAGS_GAP_MS + FLAGS_RETRY_MS,
        )
    }

    /** Listing facts from the quote page: F&O, lendable, ISIN. Cached for the process. */
    suspend fun symbolMeta(symbol: String): SymbolMeta? = withContext(Dispatchers.IO) {
        val key = symbol.trim().uppercase()
        metaCache[key]?.let { return@withContext it }
        val bytes = get("$NSE_API/NextApi/apiClient/GetQuoteApi?functionName=getMetaData&symbol=" +
            java.net.URLEncoder.encode(key, "UTF-8")) ?: return@withContext null
        ExchangePulseParser.symbolMeta(NseJson.meta(bytes))?.also { metaCache[key] = it }
    }

    /** Weekdays from today back, newest first. */
    private fun lastWeekdays(count: Int): List<java.time.LocalDate> {
        val today = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
        return (0L until count).map { today.minusDays(it) }
            .filter(MarketClock::isTradingDay)
    }

    /** The newest dated archive file that parses, walking back a week; with its date. */
    private suspend fun <T : Any> latestArchive(
        urlFor: (java.time.LocalDate) -> String,
        parse: (ByteArray) -> T?,
    ): Pair<T, java.time.LocalDate>? {
        for (day in lastWeekdays(7)) {
            val bytes = getArchiveBytes(urlFor(day)) ?: continue
            val parsed = runCatching { parse(bytes) }.getOrNull() ?: continue
            return parsed to day
        }
        return null
    }

    /** A plain file from NSE's archive host, which needs no session. */
    private suspend fun getArchive(url: String, failed: (status: Int) -> Unit = {}): String? {
        val bytes = getArchiveBytes(url, failed) ?: return null
        val text = bytes.decodeToString()
        // A missing file comes back as an HTML page with a 200 often enough to check.
        return text.takeUnless { it.trimStart().startsWith("<") }
    }

    private suspend fun getArchiveBytes(url: String, failed: (status: Int) -> Unit = {}): ByteArray? {
        val result = try {
            fetcher.fetch(url = url, validators = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "archive fetch failed: $url", e)
            failed(-1)
            return null
        }
        if (result !is FetchResult.Success) {
            (result as? FetchResult.Failure)?.let { failed(it.status) }
            return null
        }
        return result.bytes
    }

    private val primer = NsePrimer { fetcher.primeNse() }

    private suspend fun get(url: String, notFound: () -> Unit = {}): ByteArray? {
        val result = try {
            primer.fetch {
                val answer = fetcher.fetch(url = url, validators = null, referer = FeedFetcher.NSE_HOME)
                // A refusal page can arrive as a 200; every address asked here answers JSON.
                if (answer is FetchResult.Success && NseSession.isBlocked(answer.bytes)) {
                    FetchResult.Failure(NseSession.REJECTED_STATUS, NseSession.REJECTED_MESSAGE)
                } else {
                    answer
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fetch failed: ${url.substringBefore('?')}: ${e.javaClass.simpleName}")
            return null
        }
        if (result !is FetchResult.Success) {
            if ((result as? FetchResult.Failure)?.status == 404) notFound()
            Log.w(TAG, "${url.substringBefore('?')}: ${(result as? FetchResult.Failure)?.status ?: result.javaClass.simpleName}")
            return null
        }
        return result.bytes
    }

    private companion object {
        const val TAG = "MarketData"
        const val NSE_API = "https://www.nseindia.com/api"
        const val ARCHIVES = "https://nsearchives.nseindia.com"
        const val NEXT_API = "$NSE_API/NextApi/apiClient"
        val DDMMYYYY: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("ddMMyyyy")
        val YYYYMMDD: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.BASIC_ISO_DATE
        const val MOOD_GAP_MS = 5L * 60 * 1000
        const val FLAGS_GAP_MS = 6L * 60 * 60 * 1000
        const val FLAGS_RETRY_MS = 10L * 60 * 1000
        /** Up to this many bars fit in one ninety-day window. */
        const val TOP_UP_LIMIT = 50
        /** Before both series are asked again for a stock that had a quote in neither. */
        const val NONE_GAP_MS = 10L * 60 * 1000
        const val MEMBERS_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    }
}
