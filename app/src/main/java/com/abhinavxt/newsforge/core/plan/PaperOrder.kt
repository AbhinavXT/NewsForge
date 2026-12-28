package com.abhinavxt.newsforge.core.plan

import java.util.Locale

/** A paper order as asked for; [price] is the last trade it was worked out from. */
data class PaperAsk(
    val symbol: String,
    val long: Boolean,
    val price: Double,
    /** Null sizes it from the risk. */
    val quantity: Int?,
    val stop: Double?,
    val target: Double?,
    val limit: Double?,
    val trail: Double?,
    val intraday: Boolean,
    val setup: String = "",
    /** The stock is known to be in BE: see [TradeToTrade]. */
    val tradeToTrade: Boolean = false,
)

sealed interface PaperOrder {
    data class Ok(val trade: PaperTrade) : PaperOrder
    data class Bad(val why: String) : PaperOrder
}

/** A price to the paisa at any size, as a typed or stored level has to be read back. */
fun exactRupees(v: Double): String = "₹" + String.format(Locale.US, "%,.2f", v)

/** The rules for opening a paper trade, shared by the Paper screen and the Desk. */
object PaperOrders {

    fun riskRupees(setting: Double): Double = setting.takeIf { it > 0 } ?: 5000.0

    /** What a share is expected to cost: the limit, or the market with its slippage. */
    fun entry(price: Double, long: Boolean, limit: Double?): Double = limit ?: PaperBook.slipped(price, buying = long)

    fun place(ask: PaperAsk, cash: Double, riskRupees: Double, marketOpen: Boolean, now: Long): PaperOrder {
        val entry = entry(ask.price, ask.long, ask.limit)
        val shares = ask.quantity ?: PaperBook.sizeFor(entry, ask.stop, riskRupees, cash)
        val side = if (ask.long) "buy" else "short"
        val rupees = exactRupees(entry)
        return when {
            ask.tradeToTrade && (ask.intraday || !ask.long) -> PaperOrder.Bad("${TradeToTrade.DELIVERY_ONLY}.")
            shares <= 0 -> PaperOrder.Bad("Not a single share fits that.")
            !(shares * entry <= cash) -> PaperOrder.Bad("Not enough cash: that takes ${PaperBook.compact(shares * entry)} of ${PaperBook.compact(cash)}.")
            ask.trail != null && !(ask.trail > 0) -> PaperOrder.Bad("The trail has to be above 0.")
            ask.stop != null && !(if (ask.long) ask.stop < entry else ask.stop > entry) ->
                PaperOrder.Bad("A $side's stop must be ${if (ask.long) "below" else "above"} $rupees.")
            ask.target != null && !(if (ask.long) ask.target > entry else ask.target < entry) ->
                PaperOrder.Bad("A $side's target must be ${if (ask.long) "above" else "below"} $rupees.")
            else -> {
                val waits = ask.limit != null || !marketOpen
                PaperOrder.Ok(
                    PaperTrade(
                        id = now, symbol = ask.symbol, long = ask.long, quantity = shares, entry = entry, stop = ask.stop, target = ask.target,
                        openedAtMillis = now, setup = ask.setup, pending = waits, limit = ask.limit, trail = ask.trail,
                        // Shares cannot be sold short overnight in the cash market.
                        intraday = ask.intraday || !ask.long,
                        best = if (waits) null else entry, worst = if (waits) null else entry,
                    ),
                )
            }
        }
    }
}
