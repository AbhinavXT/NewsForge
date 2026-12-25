package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.market.RelativeStrength
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Valuations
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
    suspend fun of(rules: List<ScanRule>, bars: Map<String, List<Candle>>): Map<String, Map<Formula.Fact, Double>> {
        val wanted = wanted(rules)
        if (wanted.isEmpty()) return emptyMap()
        val leads = if (wanted.none { it in STRENGTH }) emptyMap() else nifty().let { index -> bars.mapNotNull { (s, b) -> RelativeStrength.of(b, index)?.let { s to it.blend } }.toMap() }
        val ranks = RelativeStrength.rank(leads)
        return withContext(Dispatchers.IO) {
            bars.keys.associateWith { s ->
                val company = if (wanted.all { it in STRENGTH }) null else research.cachedFundamentals(s)
                buildMap {
                    company?.let { putAll(company(it)) }
                    leads[s]?.let { put(Formula.Fact.LEAD, it) }
                    ranks[s]?.let { put(Formula.Fact.STRENGTH, it) }
                }
            }
        }
    }

    /** Fetches the company pages the rules need, one at a time as Screener's pace allows. */
    suspend fun fill(rules: List<ScanRule>, symbols: Collection<String>, onEach: () -> Unit) {
        if (wanted(rules).all { it in STRENGTH }) return
        for (s in symbols) if (withContext(Dispatchers.IO) { research.cachedFundamentals(s) } == null && research.fundamentals(s) != null) onEach()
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
        Formula.Fact.MARGIN to Valuations.of(f)?.marginPercent,
    ).mapNotNull { (k, v) -> v?.let { k to it } }.toMap()

    private companion object {
        const val MAX_AGE_MS = 6L * 60 * 60 * 1000
        val STRENGTH = setOf(Formula.Fact.STRENGTH, Formula.Fact.LEAD)
    }
}
