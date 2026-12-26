package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.market.RelativeStrength
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Valuations
import com.abhinavxt.newsforge.core.scan.DatedFacts
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** What typed scans know about each company besides its price: accounts, fair value, and strength against the Nifty. */
class FactsRepository(
    private val research: ResearchRepository,
    private val market: MarketDataRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private var nifty: Pair<Long, Map<LocalDate, Double>> = 0L to emptyMap()

    /** The Nifty's daily closes, fetched at most every six hours; the last good ones when NSE does not answer. */
    suspend fun nifty(): Map<LocalDate, Double> = lock.withLock {
        if (clock() - nifty.first > MAX_AGE_MS) {
            val fresh = RelativeStrength.closes(market.indexYear("NIFTY 50", "5Y"))
            if (fresh.isNotEmpty()) nifty = clock() to fresh
        }
        nifty.second
    }

    /** Facts for the stocks in [bars], only when a rule asks for any. Accounts come from pages already on the phone; [fill] fetches them. */
    suspend fun of(rules: List<ScanRule>, bars: Map<String, List<Candle>>, gaps: Map<String, EventGaps> = emptyMap()): Map<String, Map<Formula.Fact, Double>> {
        val wanted = wanted(rules)
        if (wanted.isEmpty()) return emptyMap()
        val leads = if (wanted.none { it in STRENGTH }) emptyMap() else nifty().let { index -> bars.mapNotNull { (s, b) -> RelativeStrength.of(b, index)?.let { s to it.blend } }.toMap() }
        // A lead measured across a bonus is no lead: it must not move the others' places.
        val broken = leads.keys.filterTo(HashSet()) { s ->
            val last = bars.getValue(s).lastIndex
            gaps[s]?.known?.keys.orEmpty().any { it > last - RelativeStrength.reach(last) }
        }
        val ranks = RelativeStrength.rank(leads) + RelativeStrength.rank(leads - broken)
        // For how many sessions a rule has held: judged by each day's own lead, not today's.
        val past = if (Formula.Fact.LEAD !in wanted) emptyMap() else nifty().let { index -> bars.mapValues { RelativeStrength.history(it.value, index, Formula.MAX_PERIOD) } }
        return withContext(Dispatchers.IO) {
            val pages = if (wanted.all { it in STRENGTH }) emptyMap() else bars.keys.mapNotNull { s -> research.cachedFundamentals(s)?.let { s to it } }.toMap()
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
                }
                past[s]?.let { DatedFacts(today, it) } ?: today
            }
        }
    }

    /** Fetches the company pages the rules need, one at a time as Screener's pace allows. */
    suspend fun fill(rules: List<ScanRule>, symbols: Collection<String>, onEach: () -> Unit) {
        if (wanted(rules).all { it in STRENGTH }) return
        for (s in symbols) if (withContext(Dispatchers.IO) { research.cachedFundamentals(s) } == null && research.fundamentals(s) != null) onEach()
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
        const val MAX_AGE_MS = 6L * 60 * 60 * 1000
        const val MIN_PEERS = 3
        val STRENGTH = setOf(Formula.Fact.STRENGTH, Formula.Fact.LEAD)
    }
}
