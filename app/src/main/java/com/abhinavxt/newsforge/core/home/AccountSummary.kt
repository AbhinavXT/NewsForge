package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.kite.KitePosition
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.research.HoldingView
import com.abhinavxt.newsforge.core.research.Holdings
import java.time.Instant

/** Where a card's figures come from; [label] is shown with them. */
enum class AccountSource(val label: String) { ZERODHA("Zerodha"), PHONE("On this phone"), PAPER("Paper") }

/** A price for a symbol: [live], or else the last one known, which marks the totals partial. [atMillis] is when it was. */
data class HomePrice(val last: Double, val live: Boolean = true, val atMillis: Long? = null)

/** What is held, in rupees. A figure is null when nothing could be counted towards it. */
data class HeldTotals(
    val source: AccountSource,
    val invested: Double?,
    val current: Double?,
    val pnl: Double?,
    /** P&L on what was invested; null when nothing was. */
    val percent: Double?,
    /**
     * Holdings with shares but no buy price. They count in [current] and not in [invested] or [pnl],
     * so current less invested is [pnl] plus [uncostedValue].
     */
    val uncostedSymbols: List<String> = emptyList(),
    val uncostedShares: Double = 0.0,
    /** Their worth, as far as they are priced. */
    val uncostedValue: Double = 0.0,
    /** Holdings left out of [current] for want of a price or a number of shares. */
    val unpriced: Int = 0,
    /** Holdings counted at an old price. */
    val stalePrices: Int = 0,
) {
    val uncostedCount: Int get() = uncostedSymbols.size

    /** Says what [pnl] leaves out; null when it leaves nothing out for want of a buy price. */
    val uncostedNote: String?
        get() = if (uncostedCount == 0) null
        else "P&L leaves out $uncostedCount ${if (uncostedCount == 1) "holding" else "holdings"} with no buy price: ${uncostedSymbols.joinToString(", ")}"

    /** True when something held is left out of a figure, or priced at an old price. */
    val partial: Boolean get() = uncostedCount > 0 || unpriced > 0 || stalePrices > 0
}

/** The positions still open. */
data class OpenPositions(
    val source: AccountSource,
    val count: Int,
    /**
     * Open positions P&L. Zerodha's net `pnl` counts from the average price, and closed positions are
     * not in it. For paper, the unrealised P&L before charges.
     */
    val openPnl: Double?,
    val partial: Boolean,
    /**
     * A session's P&L on Zerodha's positions, those closed in it among them; holdings are not in it. Null when
     * it is not known: a position came without its figure, the read is older than the last session, or this is paper.
     */
    val dayPnl: Double? = null,
    /** Whether [dayPnl] is of a session that has opened today; otherwise it is the last session's. */
    val dayIsToday: Boolean = true,
)

data class AccountSummary(
    /** Null when nothing is held. */
    val holdings: HeldTotals?,
    /** Money free to trade with; only Zerodha says. */
    val funds: Double?,
    /** Null when there are none open, and none closed today. */
    val positions: OpenPositions?,
) {
    companion object {
        /** A quote row as a price: live when it is of the session trading now or last traded. Null when it has none. */
        fun price(row: DeskPayload, nowMillis: Long): HomePrice? = row.ltp?.takeIf { it > 0 }?.let { ltp ->
            val at = row.timestampMillis
            val live = at != null && !Instant.ofEpochMilli(at).atZone(MarketClock.ZONE).toLocalDate().isBefore(MarketClock.lastSession(nowMillis))
            HomePrice(ltp, live, at)
        }

        /**
         * The prices in [rows] that are newer than the account read at [atMillis]; Zerodha's own price is better than
         * an older quote. [price] says what a row is worth as a price, or null when it has none.
         */
        fun newer(rows: Map<String, DeskPayload>, atMillis: Long, price: (DeskPayload) -> HomePrice?): Map<String, HomePrice> =
            rows.filterValues { (it.timestampMillis ?: 0L) > atMillis }
                .mapNotNull { (s, row) -> price(row)?.let { s to it } }.toMap()

        /**
         * [prices] are newer than the account read; a symbol without one keeps Zerodha's own price.
         * [positions] may hold those closed in the session, at no shares. [readMillis], when Zerodha was read,
         * and [nowMillis] say which session the day's figure is of; without them it is today's.
         */
        fun zerodha(
            held: List<KitePosition>, positions: List<KitePosition>, free: Double?, prices: Map<String, HomePrice> = emptyMap(),
            readMillis: Long? = null, nowMillis: Long? = null,
        ): AccountSummary {
            val views = held.map { p ->
                val last = prices[p.symbol]?.last ?: p.lastPrice.takeIf { it > 0 }
                // Zerodha gives no average for some shares (gifts, transfers in): no P&L on those, as the desk has it.
                view(p.symbol, p.quantity.toDouble(), p.averagePrice.takeIf { it > 0 }, last)
            }
            val stale = held.count { prices[it.symbol]?.live == false }
            val open = positions.filter { it.quantity != 0 }
            // What the price has moved since the read; a short's quantity is negative.
            fun moved(p: KitePosition): Double {
                val now = prices[p.symbol]?.last
                return if (now != null && p.lastPrice > 0) p.quantity * p.multiplier * (now - p.lastPrice) else 0.0
            }
            val current = nowMillis?.let(MarketClock::lastSession)
            val read = readMillis?.let(MarketClock::lastSession)
            // Older than the session before the current one: neither today's figure nor the last session's.
            val old = current != null && read != null && read < MarketClock.sessionBefore(current)
            // A later session's price would put that session's move into this one's figure.
            fun movedInSession(p: KitePosition): Double {
                val at = prices[p.symbol]?.atMillis
                return if (read != null && at != null && MarketClock.lastSession(at) > read) 0.0 else moved(p)
            }
            return AccountSummary(
                holdings = totals(AccountSource.ZERODHA, views, stale),
                funds = free,
                positions = if (positions.isEmpty()) null else OpenPositions(
                    AccountSource.ZERODHA,
                    open.size,
                    // Zerodha's figures, carried on by what the price has moved.
                    open.sumOf { it.pnl + moved(it) },
                    open.any { prices[it.symbol]?.live == false },
                    if (old || positions.any { it.m2m == null }) null else positions.sumOf { it.m2m!! + movedInSession(it) },
                    nowMillis == null || (current == Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE).toLocalDate() && (read == null || read == current)),
                ),
            )
        }

        /** Signed out: the phone's own holdings, and the paper book in place of positions. */
        fun phone(held: List<Holding>, paper: List<PaperTrade>, prices: Map<String, HomePrice>): AccountSummary {
            val views = held.map { view(it.symbol, it.quantity, it.averagePrice, prices[it.symbol]?.last) }
            val open = paper.filter { it.open && !it.pending }
            return AccountSummary(
                holdings = totals(AccountSource.PHONE, views, held.count { prices[it.symbol]?.live == false }),
                funds = null,
                positions = paper(open, prices)?.let { OpenPositions(AccountSource.PAPER, open.size, it.pnl, it.partial) },
            )
        }

        /** The paper book's open trades as holdings; null when none is open. A trade without a price counts at its entry. */
        fun paper(trades: List<PaperTrade>, prices: Map<String, HomePrice>): HeldTotals? {
            val open = trades.filter { it.open && !it.pending }
            if (open.isEmpty()) return null
            // Starting cash does not enter into either figure read here.
            val book = PaperBook.stats(PaperBook.DEFAULT_CASH, open, prices.mapValues { it.value.last })
            val invested = book.openValue - book.unrealised
            return HeldTotals(
                AccountSource.PAPER,
                invested,
                book.openValue,
                book.unrealised,
                if (invested > 0) book.unrealised / invested * 100 else null,
                stalePrices = open.count { prices[it.symbol]?.live != true },
            )
        }

        private fun view(symbol: String, quantity: Double?, average: Double?, last: Double?) =
            HoldingView(Holding(symbol, quantity, average), last, changePercent = null, strength = null)

        /** The same sums as the Portfolio tab and the desk's `portfolio`. */
        private fun totals(source: AccountSource, views: List<HoldingView>, stale: Int): HeldTotals? {
            if (views.isEmpty()) return null
            val health = Holdings.health(views)
            val uncosted = views.filter { it.holding.quantity != null && it.holding.averagePrice == null }
            return HeldTotals(
                source, health.cost, health.value, health.pnl, health.pnlPercent,
                uncostedSymbols = uncosted.map { it.symbol },
                uncostedShares = uncosted.sumOf { it.holding.quantity!! },
                uncostedValue = uncosted.sumOf { it.value ?: 0.0 },
                unpriced = views.count { it.value == null },
                stalePrices = stale,
            )
        }
    }
}
