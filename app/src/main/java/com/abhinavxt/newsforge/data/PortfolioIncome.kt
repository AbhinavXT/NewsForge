package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.portfolio.DividendIncome
import com.abhinavxt.newsforge.core.portfolio.DividendLine
import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.IncomeSummary
import com.abhinavxt.newsforge.core.portfolio.Payout
import com.abhinavxt.newsforge.core.portfolio.Portfolio
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.portfolio.Trade
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.LocalDate

/** What the portfolio's dividend card shows. */
data class PortfolioIncome(
    val summary: IncomeSummary,
    /** Tradebook dividends with a stated amount, newest first. */
    val received: List<DividendLine>,
    /** Some dividend received has no stated amount, or could not be read: the sums are a floor. */
    val receivedFloor: Boolean,
    /** XIRR once the dividends received are counted; null without a tradebook. */
    val xirr: Double?,
    /** The dividend history does not reach a year back yet, or has not reached today. */
    val collecting: Boolean,
)

/**
 * With only typed or Zerodha holdings, [store] (what the app already keeps for the whole market)
 * is all that is read: [company] is never called. A tradebook needs each company's history back
 * to its first buy, which only [company] has.
 *
 * [held] maps a symbol to (shares, cost a share or null).
 */
suspend fun portfolioIncome(
    trades: List<Trade>,
    held: Map<String, Pair<Double, Double?>>,
    prices: Map<String, Double>,
    flows: List<Pair<LocalDate, Double>>,
    today: LocalDate,
    store: suspend () -> DividendBook?,
    company: suspend (String, LocalDate) -> ShareEvents?,
): PortfolioIncome {
    val yearAgo = today.minusYears(1)
    if (trades.isEmpty()) {
        val book = store()
        val covered = book?.covered
        val summary = DividendIncome.summary(held, book?.bySymbol.orEmpty(), covered, prices, null, today)
        val collecting = covered == null || covered.start.isAfter(yearAgo) || covered.endInclusive.isBefore(today)
        return PortfolioIncome(summary, emptyList(), false, null, collecting)
    }
    val firstBuy = trades.groupBy { it.symbol }.mapValues { (_, ts) -> ts.minOf { it.date } }
    val gate = Semaphore(4)
    val found = coroutineScope {
        (firstBuy.keys + held.keys).map { s ->
            // A year back at least, for the expected income.
            val from = minOf(firstBuy[s] ?: today, yearAgo)
            async { s to gate.withPermit { company(s, from) } }
        }.awaitAll()
    }
    val events = found.mapNotNull { (s, e) -> e?.let { s to it } }.toMap()
    val received = Dividends.received(trades, events, today)
    // Unstated dividends on shares that were held: they count for nothing above.
    val unstated = Dividends.received(
        trades,
        events.mapValues { (s, e) -> e.copy(payouts = e.unpriced.map { Payout(s, it, 0.0) }) },
        today,
    )
    val floor = found.any { it.second == null } || unstated.isNotEmpty() || received.any { it.payout.partial }
    return PortfolioIncome(
        DividendIncome.summary(held, events, null, prices, received, today),
        received,
        floor,
        if (received.isEmpty()) null else Portfolio.xirr(flows + received.map { it.payout.exDate to it.rupees }),
        false,
    )
}
