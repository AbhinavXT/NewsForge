package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.plan.LossLimit
import com.abhinavxt.newsforge.core.plan.PreTrade
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.strategy.MarketTypes
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private suspend fun <T> guard(block: suspend () -> T): T? = try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

/** The Nifty's closes as bars, which is all the market-type rule reads. */
fun closeBars(closes: Map<LocalDate, Double>): List<Candle> = closes.toSortedMap().map { (day, v) ->
    Candle(day.atTime(MarketClock.OPEN_TIME).atZone(MarketClock.ZONE).toInstant().toEpochMilli(), v, v, v, v, 0.0)
}

/** Everything the checklist looks at before a trade in [symbol]. Whatever cannot be read is left out, not guessed. */
suspend fun preTradeFacts(app: AppContainer, symbol: String): PreTrade.Companion.Facts {
    val now = System.currentTimeMillis()
    fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
    val journal = app.tradingPreferences.journal.value
    return PreTrade.Companion.Facts(
        daysToResults = guard { app.repository.upcomingEvents().first() }.orEmpty()
            .filter { it.symbol.equals(symbol, ignoreCase = true) && it.type == EventType.RESULTS }
            .map { ChronoUnit.DAYS.between(day(now), day(it.dateMillis)).toInt() }.filter { it >= 0 }.minOrNull(),
        market = guard { MarketTypes.of(closeBars(app.factsRepository.nifty())).lastOrNull() },
        insiderNet = guard { app.marketExtrasRepository.insiderBook(listOf(symbol)) }?.trades
            ?.mapNotNull { t -> t.valueRupees?.let { v -> t.buy?.let { if (it) v else -v } } }?.takeIf { it.isNotEmpty() }?.sum(),
        bars = guard { app.candleRepository.dailyBars(symbol) }.orEmpty(),
        open = journal.filter { it.open && !it.symbol.equals(symbol, ignoreCase = true) }.distinctBy { it.symbol }.associate { e ->
            e.symbol to (e.long to guard { app.candleRepository.series(e.symbol, CandleInterval.DAY).first() }.orEmpty())
        },
        overLimit = LossLimit.reached(journal, app.tradingPreferences.settings.value.dayLossLimit, now),
    )
}
