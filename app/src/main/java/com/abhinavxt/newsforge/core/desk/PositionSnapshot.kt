package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.kite.Kite
import com.abhinavxt.newsforge.core.notify.WatchTier
import org.json.JSONException
import org.json.JSONObject

/** What you are exposed to, as of a moment. */
data class PositionSnapshot(
    val takenAtMillis: Long?,
    /** Symbol to exposure. Already de-duplicated to the strongest tier per symbol. */
    val tiers: Map<String, WatchTier>,
    /**
     * Symbol to share of the portfolio, as a percentage. Optional and often empty.
     *
     * A tier says what kind of exposure; this says how much, which is what separates the
     * position that can move the account from the one bought to have a reason to look.
     */
    val weights: Map<String, Double> = emptyMap(),
) {
    val isEmpty: Boolean get() = tiers.isEmpty()
}

/** Exposure read off Zerodha's two answers, by TickerForge's `build_positions` rules. */
object PositionSnapshots {

    /**
     * Null unless both answers carry their list: an empty account clears yesterday's
     * positions, a failed read must not.
     *
     * Delivery shares are HOLDING; any other open position is LEVERAGED on its underlying.
     * Weights are each holding's share of the holdings' value, and omitted when that is nothing.
     */
    fun fromKite(
        holdingsJson: String?,
        positionsJson: String?,
        atMillis: Long,
        underlyings: Set<String> = emptySet(),
    ): PositionSnapshot? {
        if (holdingsJson == null || positionsJson == null) return null
        try {
            if (JSONObject(holdingsJson).optJSONArray("data") == null) return null
            if (JSONObject(positionsJson).optJSONObject("data")?.optJSONArray("net") == null) return null
            val held = Kite.holdings(holdingsJson)
            val tiers = HashMap<String, WatchTier>()
            for (h in held) tiers[h.symbol.uppercase()] = WatchTier.HOLDING
            for (p in Kite.positions(positionsJson)) {
                if (p.product == "CNC") {
                    // Bought for delivery today; a negative one is a holding being sold.
                    if (p.quantity > 0) tiers.putIfAbsent(p.symbol.uppercase(), WatchTier.HOLDING)
                } else {
                    tiers[underlying(p.symbol, p.exchange, underlyings)] = WatchTier.LEVERAGED
                }
            }
            val total = held.sumOf { it.value }
            val weights = if (total > 0) {
                held.groupBy { it.symbol.uppercase() }
                    .mapValues { (_, own) -> Math.round(own.sumOf { it.value } / total * 10_000) / 100.0 }
                    .filterValues { it > 0 }
            } else {
                emptyMap()
            }
            return PositionSnapshot(atMillis, tiers, weights)
        } catch (e: JSONException) {
            return null
        }
    }

    /** RELIANCE24DECFUT is RELIANCE. Cash symbols come back unchanged. */
    fun underlying(tradingSymbol: String, exchange: String?, known: Set<String> = emptySet()): String {
        val symbol = tradingSymbol.uppercase()
        if (exchange?.uppercase() !in DERIVATIVE_EXCHANGES) return symbol
        return known.filter { symbol.startsWith(it) && symbol.getOrNull(it.length)?.isDigit() == true }.maxByOrNull { it.length }
            ?: CONTRACT.matchEntire(symbol)?.groupValues?.get(1)
            ?: symbol
    }

    private val DERIVATIVE_EXCHANGES = setOf("NFO", "BFO", "MCX", "CDS")
    // The whole contract is matched, so digits inside a name (360ONE) are not taken for its expiry.
    private val CONTRACT = Regex("([A-Z0-9&\\-]+?)(\\d{2}[A-Z]{3}FUT|(\\d{2}[A-Z]{3}|\\d{2}[1-9OND]\\d{2})\\d+(\\.\\d+)?(CE|PE))")
}
