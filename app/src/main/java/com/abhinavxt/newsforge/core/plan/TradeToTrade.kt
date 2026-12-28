package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate

/**
 * A trade-to-trade (series BE) stock is taken and given in delivery, so shares bought in a session can be
 * sold only from the next one.
 *
 * The series is what the phone knows now, not what it was on the day of the trade. A stock whose series
 * is not known is not in the set given here, and nothing is held back for it. Shorts are not bought
 * shares, so they are left alone.
 */
object TradeToTrade {
    const val SAME_DAY = "Trade-to-trade stock: shares bought today can be sold from the next session"

    /** Whether [t] cannot be sold at [atMillis]. Each lot is judged by the day it was bought. */
    fun locked(t: PaperTrade, stocks: Set<String>, atMillis: Long): Boolean =
        t.long && !t.pending && t.symbol in stocks &&
            (PaperBook.istDay(t.openedAtMillis) + 1..PaperBook.istDay(atMillis)).none { MarketClock.isTradingDay(LocalDate.ofEpochDay(it)) }
}
