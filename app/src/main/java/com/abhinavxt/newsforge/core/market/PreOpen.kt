package com.abhinavxt.newsforge.core.market

import java.util.Locale
import kotlin.math.abs

/** One stock's pre-open: where the 09:00–09:08 auction says it will open. */
data class PreOpenRow(
    val symbol: String,
    /** The equilibrium price the auction discovered, or the order book's best guess. */
    val price: Double,
    val previousClose: Double,
    val gapPercent: Double,
    /** Shares matched at that price. */
    val quantity: Long,
    val buyQuantity: Long,
    val sellQuantity: Long,
) {
    /** Buy orders over sell orders left in the book; above 1 leans to buyers. */
    val buySellRatio: Double? get() = if (sellQuantity > 0) buyQuantity.toDouble() / sellQuantity else null
}

data class PreOpenSnapshot(
    val rows: List<PreOpenRow>,
    /** NSE's own words: "Pre-Open Order Collection Closed" and so on. */
    val status: String?,
    val stampedAt: String?,
    val advances: Int,
    val declines: Int,
    val fetchedAtMillis: Long,
) {
    /** Gaps of at least [minPercent] either way, biggest first. */
    fun gappers(minPercent: Double = PreOpens.GAP_PERCENT, max: Int = PreOpens.MAX_GAPPERS): List<PreOpenRow> =
        rows.filter { abs(it.gapPercent) >= minPercent }.sortedByDescending { abs(it.gapPercent) }.take(max)
}

/**
 * NSE's pre-open session: the auction that sets each stock's opening price.
 *
 * Read at 09:08 it is the first honest look at the day. A stock gapping three per cent
 * on news is usually the trade of the morning, and one gapping on nothing is usually a
 * trap. The app joins the gap to the overnight story; this only reads the auction.
 */
object PreOpens {

    const val GAP_PERCENT = 2.0
    const val MAX_GAPPERS = 25

    /** The F&O list: liquid enough to trade intraday, small enough to read in one go. */
    const val DEFAULT_CATEGORY = "FO"

    fun url(category: String = DEFAULT_CATEGORY): String =
        "https://www.nseindia.com/api/NextApi/apiClient/cmPreOpenApi?functionName=getPreOpenData&category=" +
            java.net.URLEncoder.encode(category, "UTF-8").replace("+", "%20") + "&symbol="

    /**
     * @param rows the `data` array's objects, flattened to strings.
     * @param meta the envelope's top-level scalars.
     */
    fun parse(rows: List<Map<String, String?>>, meta: Map<String, String?>, nowMillis: Long): PreOpenSnapshot {
        val parsed = rows.mapNotNull { row ->
            val symbol = row["symbol"]?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val prev = num(row["prevClose"])?.takeIf { it > 0 } ?: return@mapNotNull null
            // IEP is zero once the auction has closed; the order-book price is the match.
            val price = listOf(row["IEP"], row["finalPrice"], row["iepOrderBook"])
                .firstNotNullOfOrNull { num(it)?.takeIf { p -> p > 0 } } ?: return@mapNotNull null
            PreOpenRow(
                symbol = symbol,
                price = price,
                previousClose = prev,
                gapPercent = (price - prev) / prev * 100.0,
                quantity = num(row["finalQuantity"])?.toLong() ?: 0L,
                buyQuantity = num(row["totalBuyQuantity"])?.toLong() ?: 0L,
                sellQuantity = num(row["totalSellQuantity"])?.toLong() ?: 0L,
            )
        }
        return PreOpenSnapshot(
            rows = parsed,
            status = meta["statusMsg"]?.takeIf { it.isNotBlank() && it != "null" },
            stampedAt = meta["timestamp"]?.takeIf { it.isNotBlank() && it != "null" },
            advances = num(meta["advances"])?.toInt() ?: 0,
            declines = num(meta["declines"])?.toInt() ?: 0,
            fetchedAtMillis = nowMillis,
        )
    }

    private fun num(raw: String?): Double? =
        raw?.trim()?.replace(",", "")?.toDoubleOrNull()?.takeIf { it.isFinite() }
}
