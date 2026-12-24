package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.links.Filing
import com.abhinavxt.newsforge.core.links.Headline
import com.abhinavxt.newsforge.core.links.Industries
import com.abhinavxt.newsforge.core.links.Listed
import com.abhinavxt.newsforge.core.links.Material
import com.abhinavxt.newsforge.core.links.MaterialUser
import com.abhinavxt.newsforge.core.links.Materials
import com.abhinavxt.newsforge.core.links.Sensitivity
import com.abhinavxt.newsforge.core.links.StockWeb
import com.abhinavxt.newsforge.core.links.asBars
import com.abhinavxt.newsforge.core.links.closesByDay
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/**
 * Gathers one company's web: its profile from Screener, two years of filings from NSE, deal
 * headlines from Google News, and material prices from CNBC. Asked for when the screen opens.
 */
class StockWebRepository(
    private val research: ResearchRepository,
    private val extras: MarketExtrasRepository,
    private val candles: CandleRepository,
    private val directory: SymbolDirectory,
    private val documents: FilingDocuments,
    private val lexicon: () -> SymbolLexicon,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val built = ConcurrentHashMap<String, Pair<Long, StockWeb>>()

    /**
     * The web from what filings and headlines say, then again once the filings' own PDFs have
     * been read for the prices and names the first pass lacked.
     */
    fun load(symbol: String): Flow<StockWeb> = flow {
        val sources = gather(symbol)
        val first = build(sources, emptyMap())
        emit(first)
        val links = StockWeb.worthReading(sources.filings.orEmpty()).mapNotNull { it.link }
        val texts = documents.texts(links)
        val full = if (texts.isEmpty()) first else build(sources, texts).also { emit(it) }
        if (full.missing.isEmpty()) built[full.symbol] = clock() to full
    }

    /** The first pass alone, or a full one from the last half hour: for comparing several, and for the background. */
    suspend fun quick(symbol: String): StockWeb {
        built[symbol]?.let { (at, web) -> if (clock() - at < KEEP_MS) return web }
        return build(gather(symbol), emptyMap()).also { if (it.missing.isEmpty()) built[it.symbol] = clock() to it }
    }

    /** Others in the same industry, largest first. */
    suspend fun peers(web: StockWeb): List<Listed> =
        research.industries().firstOrNull { it.name.equals(web.industry, ignoreCase = true) }
            ?.let { research.companiesIn(it) }.orEmpty().filter { it.symbol != web.symbol }

    /**
     * The larger companies in every industry that uses [material], growing as pages arrive; then
     * the largest few measured against its price, which takes two years of bars each.
     */
    fun usersOf(material: Material): Flow<List<MaterialUser>> = flow {
        var found = emptyList<MaterialUser>()
        for ((industry, use) in Industries.using(material, research.industries())) {
            found = (found + research.companiesIn(industry).map { MaterialUser(it, use, industry.name) })
                .sortedByDescending { it.company.marketCapCrore ?: 0.0 }
            emit(found)
        }
        val closes = material.code?.let { extras.dailyCloses(it) } ?: return@flow
        val nifty = extras.dailyCloses(NIFTY) ?: return@flow
        for (user in found.take(MEASURED)) {
            val measured = Sensitivity.of(candles.deepDailyBars(user.company.symbol).closesByDay(), nifty, closes) ?: continue
            found = found.map { if (it.company.symbol == user.company.symbol) it.copy(measured = measured) else it }
            emit(found)
        }
    }

    private class Sources(
        val symbol: String,
        val name: String,
        val profile: Fundamentals?,
        val filings: List<Filing>?,
        val stories: List<Headline>,
        val bars: List<Candle>,
        val nifty: List<Candle>,
        val prices: Map<Material, Map<LocalDate, Double>>,
    )

    private suspend fun build(s: Sources, documents: Map<String, String>): StockWeb = withContext(Dispatchers.Default) {
        val names = lexicon()
        StockWeb.build(s.symbol, s.name, s.profile, s.filings?.map { it.copy(document = documents[it.link]) }, s.stories, s.bars, s.nifty, s.prices, names::match)
    }

    private suspend fun gather(symbol: String): Sources = coroutineScope {
        val key = symbol.trim().uppercase()
        val name = directory.search(key, 1).firstOrNull { it.symbol == key }?.name ?: key
        val quoted = "\"${StockWeb.shortName(name)}\""
        val fundamentals = async { research.fundamentals(key) }
        val filings = async { extras.filings(key) }
        val bars = async { candles.deepDailyBars(key) }
        val nifty = async { extras.dailyCloses(NIFTY) }
        // Two searches, because one stops at a hundred stories and orders crowd out the rest.
        val news = listOf("order OR contract", "acquires OR stake OR partnership OR MoU OR \"joint venture\"")
            .map { async { research.searchNews("$quoted ($it) when:1y", MAX_HEADLINES) } }
        val profile = fundamentals.await()
        val prices = Materials.usedBy(key, profile?.industry, profile?.broadIndustry)
            .mapNotNull { use -> use.material.code?.let { code -> async { extras.dailyCloses(code)?.let { use.material to it } } } }
            .awaitAll().filterNotNull().toMap()
        val filed = filings.await()
        val stories = news.awaitAll().flatten().distinctBy { it.link }
            .mapNotNull { story -> story.publishedAtMillis?.let { Headline(it, story.title, story.link) } }
        val own = bars.await()
        val market = nifty.await().orEmpty().asBars()
        Sources(key, name, profile, filed, stories, own, market, prices)
    }

    private companion object {
        const val NIFTY = ".NSEI"
        const val MAX_HEADLINES = 100
        const val MEASURED = 12
        const val KEEP_MS = 30L * 60 * 1000
    }
}
