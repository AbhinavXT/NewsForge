package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.market.RelativeStrength
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Valuations
import com.abhinavxt.newsforge.core.scan.DatedFacts
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.GroupNames
import com.abhinavxt.newsforge.core.scan.ResultsDays
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.StockData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.time.Instant
import java.time.LocalDate

/** What typed scans know about each company besides its price: accounts, fair value, and strength against the Nifty. */
class FactsRepository(
    private val research: ResearchRepository,
    private val market: MarketDataRepository,
    private val delivery: DeliveryRepository? = null,
    private val meetings: Flow<Map<String, List<ResultsMeeting>>> = flowOf(emptyMap()),
    /** When the calendar that [meetings] is from was last loaded without fail; null for never. */
    private val calendarAt: suspend () -> Long? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private val niftyRead = MutableStateFlow(0)

    /** How many runs of [fill] are fetching company pages. */
    val filling = MutableStateFlow(0)

    /** India's date, looked at once a minute: days to and since results move with it. */
    private val days = flow {
        while (true) {
            emit(Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate().toEpochDay().toInt())
            delay(DAY_CHECK_MS)
        }
    }.distinctUntilChanged()

    /** Moves when accounts, delivery files, the Nifty's prices or results dates have arrived on the phone, however they came, and at midnight. */
    val changes: Flow<Int> = combine(niftyRead, research.written, delivery?.written ?: flowOf(0), meetings, days) { a, b, c, m, d ->
        a + b + c + m.values.sumOf { list -> list.sumOf { it.dateMillis.hashCode() } } + d
    }.distinctUntilChanged()
    @Volatile private var nifty: Pair<Long, Map<LocalDate, Double>> = 0L to emptyMap()

    /** The Nifty's daily closes, fetched at most every six hours; the last good ones when NSE does not answer. */
    suspend fun nifty(): Map<LocalDate, Double> = lock.withLock {
        if (clock() - nifty.first > MAX_AGE_MS) {
            val fresh = RelativeStrength.closes(market.indexYear("NIFTY 50", "5Y"))
            if (fresh.isNotEmpty()) {
                nifty = clock() to fresh
                niftyRead.update { it + 1 }
            }
        }
        nifty.second
    }

    /**
     * Facts for the stocks in [bars], only when a rule asks for any. Accounts come from pages already on the phone; [fill] fetches them.
     * [live] is for bars that end in today's forming one: the Nifty's last price is then read too, when it is on the phone.
     * Without [awaitFiles] only delivery files already read are used, and [fill] loads them; with it they are
     * waited for at most [filesMillis]. [soon] as in [DeliveryRepository.sessions].
     * [heldOnly] asks no server: the Nifty and delivery files are only what is already here.
     */
    suspend fun of(rules: List<ScanRule>, bars: Map<String, List<Candle>>, gaps: Map<String, EventGaps> = emptyMap(), live: Boolean = false, awaitFiles: Boolean = true, filesMillis: Long = DeliveryRepository.WAIT_MS, soon: Boolean = false, heldOnly: Boolean = false): Map<String, Map<Formula.Fact, Double>> =
        of(rules, bars, gaps, sources(rules, awaitFiles, filesMillis, soon, heldOnly), live)

    /** What [of] needs besides the bars and the company pages; only getting it may wait for a server. */
    class Sources internal constructor(internal val closes: Map<LocalDate, Double>, internal val closesAt: Long, internal val files: DeliveryFiles)

    /** The arguments are those of [of]. */
    suspend fun sources(rules: List<ScanRule>, awaitFiles: Boolean = true, filesMillis: Long = DeliveryRepository.WAIT_MS, soon: Boolean = false, heldOnly: Boolean = false): Sources {
        val asksNifty = wanted(rules).any { it in STRENGTH } || asks(rules, Formula.Series.BETA)
        // Not under the lock when only held: a fetch in flight would be waited for.
        val closes = if (!asksNifty) emptyMap() else if (heldOnly) nifty.second else nifty()
        val files = if (!asks(rules, Formula.Series.DELIVERY)) NO_FILES else if (heldOnly) delivery?.held() ?: NO_FILES else files(awaitFiles, filesMillis, soon)
        return Sources(closes, nifty.first, files)
    }

    /** As the other, asking no server: [sources] has the rest. */
    suspend fun of(rules: List<ScanRule>, bars: Map<String, List<Candle>>, gaps: Map<String, EventGaps>, sources: Sources, live: Boolean = false, pageMaxAge: Long = ResearchRepository.PAGE_MAX_AGE_MS): Map<String, Map<Formula.Fact, Double>> {
        val wanted = wanted(rules)
        val accounts = rules.any { it.needsAccounts }
        val asksDelivery = asks(rules, Formula.Series.DELIVERY)
        val asksBeta = asks(rules, Formula.Series.BETA)
        if (wanted.isEmpty() && !accounts && !asksDelivery && !asksBeta) return emptyMap()
        val ranked = wanted.any { it in STRENGTH }
        val closes = sources.closes
        // A close read before its day was final is not that day's close.
        val final = if (asksBeta) closes.filterKeys { MarketClock.isFinalDaily(MarketClock.closeMillis(it), sources.closesAt) } else emptyMap()
        val files = sources.files
        val sessions = files.days
        val index = if (!ranked) emptyMap() else closes + (if (live) niftyLive() else emptyMap())
        val leads = if (index.isEmpty()) emptyMap() else bars.mapNotNull { (s, b) -> RelativeStrength.of(b, index)?.let { s to it.blend } }.toMap()
        // Made again when asked for: held for the whole market they would outweigh its prices.
        val spans = leads.keys.associateWith { s -> Remade { RelativeStrength.spans(bars.getValue(s), index, Formula.MAX_PERIOD, live) } }
        // A lead measured across a bonus is no lead: it must not move the others' places.
        val broken = leads.keys.filterTo(HashSet()) { s ->
            val known = gaps[s]?.known?.keys.orEmpty().ifEmpty { return@filterTo false }
            val own = bars.getValue(s)
            val span = spans.getValue(s)[own.last().openTimeMillis] ?: return@filterTo false
            known.any { own[it].openTimeMillis in span.first + 1..span.last }
        }
        val ranks = RelativeStrength.rank(leads) + RelativeStrength.rank(leads - broken)
        // For how many sessions a rule has held: judged by each day's own lead, not today's.
        val past = if (Formula.Fact.LEAD !in wanted) emptyMap() else bars.keys.associateWith { s -> Remade { RelativeStrength.history(bars.getValue(s), index, Formula.MAX_PERIOD, live) } }
        val results = if (wanted.none { it in Formula.DATE_FACTS }) emptyMap() else meetings.first()
        val now = clock()
        return withContext(Dispatchers.IO) {
            val pages = if (!accounts) emptyMap() else bars.keys.mapNotNull { s -> research.cachedFundamentals(s, pageMaxAge)?.let { s to it } }.toMap()
            val sectors = middlePe(pages.values) { it.broadIndustry }
            val industries = middlePe(pages.values) { it.industry }
            bars.keys.associateWith { s ->
                val today = buildMap {
                    pages[s]?.let { page ->
                        putAll(company(page))
                        sectors[page.broadIndustry]?.let { put(Formula.Fact.SECTOR_PE, it) }
                        industries[page.industry]?.let { put(Formula.Fact.INDUSTRY_PE, it) }
                    }
                    leads[s]?.let { put(Formula.Fact.LEAD, it) }
                    ranks[s]?.let { put(Formula.Fact.STRENGTH, it) }
                    results[s]?.let { putAll(ResultsDays.of(it, now)) }
                }
                if (s !in past && s !in spans && !accounts && !asksDelivery && !asksBeta) return@associateWith today
                val data = StockData(pages[s], sessions.values.mapNotNull { it[s] }, sessions.keys, final, files.closed, files.loading)
                DatedFacts(today, past[s].orEmpty(), spans[s].orEmpty(), data)
            }
        }
    }

    /**
     * Whether the results calendar was loaded in the last day, so that a stock without a date in it has none
     * announced. An empty one was cleared, or its load brought nothing.
     */
    suspend fun calendarLoaded(): Boolean = calendarAt()?.let { clock() - it < CALENDAR_MAX_AGE_MS } == true && meetings.first().isNotEmpty()

    /** Fetches the company pages the rules need, one at a time as Screener's pace allows. */
    suspend fun fill(rules: List<ScanRule>, symbols: Collection<String>, onEach: () -> Unit) {
        // Reported however it went: results drawn while it ran say the files are still loading.
        if (asks(rules, Formula.Series.DELIVERY)) {
            // The whole load, so that the results drawn next have it.
            files(true, DeliveryRepository.LOAD_MS, soon = true)
            onEach()
        }
        if (rules.none { it.needsAccounts }) return
        val missing = withContext(Dispatchers.IO) { symbols.filter { research.cachedFundamentals(it) == null && !research.hasNoAccounts(it) } }
        if (missing.isEmpty()) return
        filling.update { it + 1 }
        try {
            // Asked again in turn: another screen may have brought it meanwhile.
            for (s in missing) if (withContext(Dispatchers.IO) { research.cachedFundamentals(s) } == null && research.fundamentals(s) != null) onEach()
        } finally {
            filling.update { it - 1 }
        }
    }

    /** Fetches the company pages of [symbols] that are over a day old, the oldest first, for as long as the caller lets it. */
    suspend fun refreshPages(symbols: Collection<String>) {
        val due = withContext(Dispatchers.IO) {
            symbols.map { it to research.pageAt(it) }.filter { (_, at) -> clock() - at > ResearchRepository.PAGE_MAX_AGE_MS }.sortedBy { it.second }
        }
        for ((symbol) in due) research.fundamentals(symbol)
    }

    private fun asks(rules: List<ScanRule>, series: Formula.Series) = rules.any { it.formula?.uses(series) == true }

    private suspend fun files(fetch: Boolean, waitMillis: Long, soon: Boolean) = try {
        delivery?.sessions(fetch, waitMillis, soon) ?: NO_FILES
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        NO_FILES
    }

    /** The sectors and industries on the company pages held for [symbols]; none is fetched. */
    suspend fun groups(symbols: Collection<String>): GroupNames = withContext(Dispatchers.IO) {
        GroupNames.of(symbols.mapNotNull { research.cachedFundamentals(it) })
    }

    /** The company pages held for [symbols], as old as a scan takes them; none is fetched. */
    suspend fun pages(symbols: Collection<String>): Map<String, Fundamentals> = withContext(Dispatchers.IO) {
        symbols.mapNotNull { s -> research.cachedFundamentals(s)?.let { s to it } }.toMap()
    }

    /** Those of [symbols], none of which [pages] gave, that have a page on the phone too old for it. */
    suspend fun olderPages(symbols: Collection<String>): Set<String> = withContext(Dispatchers.IO) {
        symbols.filterTo(HashSet()) { research.hasPage(it) }
    }

    /** One bar each from the price on the company pages held, for stocks whose history is not on the phone. */
    suspend fun pagePrices(symbols: Collection<String>): Map<String, List<Candle>> = withContext(Dispatchers.IO) {
        symbols.mapNotNull { s -> research.cachedFundamentals(s)?.let { page -> page.price?.let { s to listOf(Candle(page.fetchedAtMillis, it, it, it, it, 0.0)) } } }.toMap()
    }

    /** The median P/E of each group with enough profitable companies to have a middle. */
    private fun middlePe(pages: Collection<Fundamentals>, group: (Fundamentals) -> String?): Map<String?, Double> = pages
        .filter { group(it) != null }.groupBy(group) { it.pe?.takeIf { pe -> pe > 0 } }
        .mapValues { (_, all) -> all.filterNotNull().sorted() }.filterValues { it.size >= MIN_PEERS }
        .mapValues { (_, pes) -> (pes[(pes.size - 1) / 2] + pes[pes.size / 2]) / 2 }

    /** Today's Nifty as the exchange last gave it; empty when that was too long ago. Nothing is fetched for it. */
    private fun niftyLive(): Map<LocalDate, Double> {
        val at = market.indicesAtMillis
        if (clock() - at !in 0..LIVE_MS) return emptyMap()
        val last = market.pulse().value?.indices?.firstOrNull { it.name.equals("NIFTY 50", true) }?.last?.takeIf { it > 0 } ?: return emptyMap()
        return mapOf(Instant.ofEpochMilli(at).atZone(MarketClock.ZONE).toLocalDate() to last)
    }

    private fun wanted(rules: List<ScanRule>) = rules.flatMap { it.formula?.facts.orEmpty() }.toSet()

    private fun company(f: Fundamentals): Map<Formula.Fact, Double> = listOf(
        Formula.Fact.PE to f.pe,
        Formula.Fact.PB to f.priceToBook,
        Formula.Fact.ROE to f.roe,
        Formula.Fact.ROCE to f.roce,
        Formula.Fact.MARKET_CAP to f.marketCapCrore,
        Formula.Fact.YIELD to f.dividendYield,
        Formula.Fact.SALES_GROWTH to f.growth3y(f.salesGrowth),
        Formula.Fact.PROFIT_GROWTH to f.growth3y(f.profitGrowth),
        Formula.Fact.SALES_YOY to f.salesYoY,
        Formula.Fact.PROFIT_YOY to f.profitYoY,
        Formula.Fact.PROMOTER to f.promoterHolding,
        Formula.Fact.DEBT_EQUITY to f.debtToEquity,
        Formula.Fact.OPERATING_CASH to f.lastYear("Cash from Operating Activity"),
        Formula.Fact.FREE_CASH to f.lastYear("Free Cash Flow"),
        Formula.Fact.CASH_SHARE to f.lastYear("Net Profit")?.takeIf { it > 0 }?.let { profit -> f.lastYear("Cash from Operating Activity")?.let { it / profit * 100 } },
        Formula.Fact.OPERATING_MARGIN to f.lastYear("OPM %"),
        Formula.Fact.DEBTOR_DAYS to f.lastYear("Debtor Days"),
        Formula.Fact.CASH_CYCLE to f.lastYear("Cash Conversion Cycle"),
        Formula.Fact.INTEREST_COVER to f.interestCover,
        Formula.Fact.PAYOUT to f.lastYear("Dividend Payout %"),
        Formula.Fact.MARGIN to Valuations.of(f)?.marginPercent,
    ).mapNotNull { (k, v) -> v?.let { k to it } }.toMap()

    private companion object {
        val NO_FILES = DeliveryFiles(emptyMap(), emptySet(), loading = false)
        const val MAX_AGE_MS = 6L * 60 * 60 * 1000
        const val CALENDAR_MAX_AGE_MS = 24L * 60 * 60 * 1000
        const val MIN_PEERS = 3
        const val DAY_CHECK_MS = 60_000L
        const val LIVE_MS = 10L * 60 * 1000
        val STRENGTH = setOf(Formula.Fact.STRENGTH, Formula.Fact.LEAD)
    }
}

/** A map that is worked out when read, and again if the memory was needed in between. */
private class Remade<V>(private val make: () -> Map<Long, V>) : AbstractMap<Long, V>() {
    @Volatile private var last = WeakReference<Map<Long, V>>(null)
    private fun map() = last.get() ?: make().also { last = WeakReference(it) }
    override val entries get() = map().entries
    override val size get() = map().size
    override fun containsKey(key: Long) = map().containsKey(key)
    override fun get(key: Long): V? = map()[key]
}
