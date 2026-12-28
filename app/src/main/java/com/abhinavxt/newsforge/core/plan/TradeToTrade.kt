package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.quote.NseSeries
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate

/**
 * A trade-to-trade (series BE) stock is taken and given in delivery, so shares bought in a session can be
 * sold only from the next one, once it has opened: before that the price is still the buying day's.
 * It is bought for delivery only, so there is no intraday or short order in one.
 *
 * The series is what the phone knows now, not what it was on the day of the trade. A stock whose series
 * is not known is not in the set given here, and nothing is held back for it. Shorts are not bought
 * shares, so they are left alone. BZ, also trade-to-trade, is not covered.
 */
object TradeToTrade {
    const val SAME_DAY = "Trade-to-trade stock: shares bought today can be sold from the next session"

    const val DELIVERY_ONLY = "Trade-to-trade stock: delivery only, so no intraday or short orders"

    /**
     * Whether a stock is in BE: by today's quote, else by whichever is newer of NSE's price file (its day and
     * series) and the day BE was last noted. A note goes when a later answer says otherwise, so none means not BE.
     */
    fun inBe(quotedToday: String?, filed: Pair<LocalDate, String>?, notedOn: LocalDate?): Boolean = when {
        quotedToday != null -> quotedToday == NseSeries.BE
        filed == null || notedOn != null && notedOn > filed.first -> notedOn != null
        else -> filed.second == NseSeries.BE
    }

    /**
     * [t] as held at [atMillis]: an intraday buy of one of [stocks] that reached a later session was taken in
     * delivery, so it is charged as such and no longer squared off.
     */
    fun delivered(t: PaperTrade, stocks: Set<String>, atMillis: Long): PaperTrade =
        if (t.intraday && t.long && !t.pending && t.symbol in stocks && !locked(t, stocks, atMillis)) t.copy(intraday = false) else t

    /** Whether [t] cannot be sold at [atMillis]. Each lot is judged by the day it was bought. */
    fun locked(t: PaperTrade, stocks: Set<String>, atMillis: Long): Boolean =
        t.long && !t.pending && t.symbol in stocks &&
            (PaperBook.istDay(t.openedAtMillis) + 1..PaperBook.istDay(atMillis)).none {
                MarketClock.isTradingDay(LocalDate.ofEpochDay(it)) &&
                    (it < PaperBook.istDay(atMillis) || PaperBook.minuteOfDay(atMillis) >= PaperBook.OPEN_MINUTE)
            }
}
