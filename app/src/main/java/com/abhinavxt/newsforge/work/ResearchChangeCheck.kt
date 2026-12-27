package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.LastClose
import com.abhinavxt.newsforge.core.research.QuarterHolders
import com.abhinavxt.newsforge.core.research.ScoreLedger
import com.abhinavxt.newsforge.core.research.StockReading
import com.abhinavxt.newsforge.data.PriceEventRepository
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.ResearchChangeRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate

/** The stocks "What changed" covers. */
data class Watched(val followed: Set<String>, val held: Set<String>) {
    val all: Set<String> get() = followed + held
}

/** Followed stocks, and those held: typed in, or in the desk's positions. */
internal fun watchedStocks(container: AppContainer): Flow<Watched> = combine(
    container.repository.watchlist(), container.repository.watchlistView(), container.holdingsRepository.holdings,
) { followed, view, holdings ->
    val desk = view.desk.filterValues { it == WatchTier.HOLDING || it == WatchTier.LEVERAGED }.keys
    Watched(followed.map { it.uppercase() }.toSet(), (holdings.map { it.symbol } + desk).map { it.uppercase() }.toSet())
}

private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

private fun readings(
    pages: List<Fundamentals>, holders: Map<String, List<QuarterHolders>>, bars: Map<String, List<Candle>>, events: PriceEvents?,
): List<StockReading> = pages.map { page ->
    val close = bars[page.symbol]?.lastOrNull()?.let { LastClose(dayOf(it.openTimeMillis), it.close) }
    StockReading(page, holders[page.symbol].orEmpty(), close) { from, to -> events?.takeIf { it.from <= from && it.to >= to }?.between(page.symbol, from, to) }
}

/** A followed or held stock's page, read because the reader opened it. */
internal suspend fun noteOpenedPage(container: AppContainer, page: Fundamentals) {
    if (page.symbol !in watchedStocks(container).first().all) return
    container.shareholderRepository.load()
    val bars = container.candleRepository.dailySeries(setOf(page.symbol), finalOnly = true).first()
    container.researchChangeRepository.see(readings(listOf(page), container.shareholderRepository.book.value, bars, container.priceEventRepository.held()))
}

/** Once a day after the close, from what the phone already holds. */
internal suspend fun checkResearchChanges(container: AppContainer) {
    val now = System.currentTimeMillis()
    if (!MarketClock.isClosedAndSettled(now)) return
    if (container.researchChangeRepository.load().checkedDay == ScoreLedger.dayOf(now)) return
    val watched = watchedStocks(container).first().all
    container.shareholderRepository.load()
    checkStoredPages(
        container.researchChangeRepository, container.researchRepository, container.priceEventRepository, watched,
        container.shareholderRepository.book.value, container.candleRepository.dailySeries(watched, finalOnly = true).first(), now,
    )
}

/** How many watched stocks had their page read in the last week, and which did not; a fund has no page to read. */
internal data class PagesRead(val read: Int, val unread: List<String>, val withoutAccounts: Int)

internal fun readState(research: ResearchRepository, watched: Set<String>, now: Long): PagesRead {
    val (funds, companies) = watched.partition(research::isWithoutAccounts)
    val unread = companies.filter { research.pageAt(it) < now - WEEK_MS }.sorted()
    return PagesRead(companies.size - unread.size, unread, funds.size)
}

private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

/** Compares the pages on the phone, however old; a stock without one is left alone, and nothing is asked for. */
internal suspend fun checkStoredPages(
    changes: ResearchChangeRepository,
    research: ResearchRepository,
    events: PriceEventRepository,
    watched: Set<String>,
    holders: Map<String, List<QuarterHolders>>,
    bars: Map<String, List<Candle>>,
    now: Long,
) {
    val pages = withContext(Dispatchers.IO) { watched.mapNotNull { research.cachedFundamentals(it, Long.MAX_VALUE) } }
    changes.see(readings(pages, holders, bars, events.held()))
    changes.retain(watched, ScoreLedger.dayOf(now))
}
