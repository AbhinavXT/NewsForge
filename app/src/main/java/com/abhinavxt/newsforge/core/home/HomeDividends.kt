package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.portfolio.DividendIncome
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import java.time.LocalDate

/** An ex-date of a held stock. [perShare] null: the amount is not stated. [shares] null: no quantity typed. */
data class HomeDividend(val symbol: String, val exDate: LocalDate, val perShare: Double?, val atLeast: Boolean, val shares: Double?)

/**
 * The home page's dividend tab. [incomplete]: the dividend history does not reach a year back or
 * up to today, so an empty or short list does not mean nothing else is due.
 */
data class HomeDividends(val rows: List<HomeDividend>, val noHoldings: Boolean, val incomplete: Boolean) {
    companion object {
        const val DAYS = 14L

        /** [holdings] maps a held symbol to its shares, null when none was typed. */
        fun of(holdings: Map<String, Double?>, events: Map<String, ShareEvents>, covered: ClosedRange<LocalDate>?, today: LocalDate): HomeDividends {
            val to = today.plusDays(DAYS)
            // The shares each payout is due on, after any split or bonus before its ex-date.
            val due = DividendIncome.summary(
                holdings.mapNotNull { (s, n) -> n?.let { s to (it to null as Double?) } }.toMap(),
                events, covered, emptyMap(), null, today,
            ).announced
            val priced = DividendIncome.upcoming(holdings.keys, events, today, to).map { (symbol, p) ->
                val shares = due.firstOrNull { it.payout == p }?.shares ?: holdings[symbol]
                HomeDividend(symbol, p.exDate, p.perShare, p.partial, shares)
            }
            // A date with a priced dividend says what it lacks through that one's "at least".
            val unpriced = DividendIncome.upcomingUnpriced(holdings.keys, events, today, to)
                .filter { (symbol, date) -> priced.none { it.symbol == symbol && it.exDate == date } }
                .map { (symbol, date) -> HomeDividend(symbol, date, null, false, holdings[symbol]) }
            return HomeDividends(
                rows = (priced + unpriced).sortedWith(compareBy({ it.exDate }, { it.symbol })),
                noHoldings = holdings.isEmpty(),
                incomplete = covered == null || covered.start.isAfter(today.minusYears(1)) || covered.endInclusive.isBefore(today),
            )
        }
    }
}
