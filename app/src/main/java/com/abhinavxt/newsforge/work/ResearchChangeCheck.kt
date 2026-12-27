package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.LastClose
import com.abhinavxt.newsforge.core.research.QuarterHolders
import com.abhinavxt.newsforge.core.research.ResearchChanges
import com.abhinavxt.newsforge.core.research.ScoreLedger
import com.abhinavxt.newsforge.core.research.StockReading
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
    val between = close?.let { events?.between(page.symbol, dayOf(page.fetchedAtMillis).minusDays(7), it.day) }
    StockReading(page, holders[page.symbol].orEmpty(), close, ResearchChanges.restated(between))
}

/** A followed or held stock's page, read because the reader opened it. */
internal suspend fun noteOpenedPage(container: AppContainer, page: Fundamentals) {
    if (page.symbol !in watchedStocks(container).first().all) return
    container.shareholderRepository.load()
    val bars = container.candleRepository.dailySeries(setOf(page.symbol), finalOnly = true).first()
    container.researchChangeRepository.see(readings(listOf(page), container.shareholderRepository.book.value, bars, container.priceEventsNow()))
}

/** Once a day after the close, from what the phone already holds. */
internal suspend fun checkResearchChanges(container: AppContainer) {
    val now = System.currentTimeMillis()
    if (!MarketClock.isClosedAndSettled(now)) return
    if (container.researchChangeRepository.load().checkedDay == ScoreLedger.dayOf(now)) return
    val watched = watchedStocks(container).first().all
    container.shareholderRepository.load()
    checkStoredPages(
        container.researchChangeRepository, container.researchRepository, watched, container.shareholderRepository.book.value,
        container.candleRepository.dailySeries(watched, finalOnly = true).first(), container.priceEventsNow(), now,
    )
}

/** Compares the pages on the phone, however old; a stock without one is left alone, and none is asked for. */
internal suspend fun checkStoredPages(
    changes: ResearchChangeRepository,
    research: ResearchRepository,
    watched: Set<String>,
    holders: Map<String, List<QuarterHolders>>,
    bars: Map<String, List<Candle>>,
    events: PriceEvents?,
    now: Long,
) {
    val pages = withContext(Dispatchers.IO) { watched.mapNotNull { research.cachedFundamentals(it, Long.MAX_VALUE) } }
    changes.see(readings(pages, holders, bars, events))
    changes.retain(watched, ScoreLedger.dayOf(now))
}
