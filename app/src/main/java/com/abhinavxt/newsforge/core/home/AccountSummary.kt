package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.kite.KitePosition
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.research.HoldingView
import com.abhinavxt.newsforge.core.research.Holdings

/** Where a card's figures come from; [label] is shown with them. */
enum class AccountSource(val label: String) { ZERODHA("Zerodha"), PHONE("On this phone"), PAPER("Paper") }

/** A price for a symbol: [live], or else the last one known, which marks the totals partial. */
data class HomePrice(val last: Double, val live: Boolean = true)

/** What is held, in rupees. A figure is null when nothing could be counted towards it. */
data class HeldTotals(
    val source: AccountSource,
    val invested: Double?,
    val current: Double?,
    val pnl: Double?,
    /** P&L on what was invested; null when nothing was. */
    val percent: Double?,
    /** True when something held is left out of a figure, or priced at an old price. */
    val partial: Boolean,
)

/** Open positions. For Zerodha this is its own P&L on them, for paper the unrealised P&L before charges. */
data class OpenPositions(val source: AccountSource, val count: Int, val pnl: Double?, val partial: Boolean)

data class AccountSummary(
    /** Null when nothing is held. */
    val holdings: HeldTotals?,
    /** Money free to trade with; only Zerodha says. */
    val funds: Double?,
    /** Null when there are none. */
    val positions: OpenPositions?,
) {
    companion object {
        /** [prices] are newer than the account read; a symbol without one keeps Zerodha's own price. */
        fun zerodha(held: List<KitePosition>, positions: List<KitePosition>, free: Double?, prices: Map<String, HomePrice> = emptyMap()): AccountSummary {
            val views = held.map { p ->
                val last = prices[p.symbol]?.last ?: p.lastPrice.takeIf { it > 0 }
                // Zerodha gives no average for some shares (gifts, transfers in): no P&L on those, as the desk has it.
                view(p.symbol, p.quantity.toDouble(), p.averagePrice.takeIf { it > 0 }, last)
            }
            val stale = held.any { prices[it.symbol]?.live == false }
            val open = positions.filter { it.quantity != 0 }
            return AccountSummary(
                holdings = totals(AccountSource.ZERODHA, views, stale),
                funds = free,
                positions = if (open.isEmpty()) null else OpenPositions(
                    AccountSource.ZERODHA,
                    open.size,
                    // Zerodha's figure, carried on by what the price has moved since it was read; a short's quantity is negative.
                    open.sumOf { p ->
                        val now = prices[p.symbol]?.last
                        p.pnl + if (now != null && p.lastPrice > 0) p.quantity * (now - p.lastPrice) else 0.0
                    },
                    open.any { prices[it.symbol]?.live == false },
                ),
            )
        }

        /** Signed out: the phone's own holdings, and the paper book in place of positions. */
        fun phone(held: List<Holding>, paper: List<PaperTrade>, prices: Map<String, HomePrice>): AccountSummary {
            val views = held.map { view(it.symbol, it.quantity, it.averagePrice, prices[it.symbol]?.last) }
            val open = paper.filter { it.open && !it.pending }
            return AccountSummary(
                holdings = totals(AccountSource.PHONE, views, held.any { prices[it.symbol]?.live == false }),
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
                open.any { prices[it.symbol]?.live != true },
            )
        }

        private fun view(symbol: String, quantity: Double?, average: Double?, last: Double?) =
            HoldingView(Holding(symbol, quantity, average), last, changePercent = null, strength = null)

        /** The same sums as the Portfolio tab and the desk's `portfolio`. */
        private fun totals(source: AccountSource, views: List<HoldingView>, stale: Boolean): HeldTotals? {
            if (views.isEmpty()) return null
            val health = Holdings.health(views)
            return HeldTotals(
                source, health.cost, health.value, health.pnl, health.pnlPercent,
                stale || views.any { it.value == null || it.cost == null },
            )
        }
    }
}
