package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.SymbolSignalsBuilder
import com.abhinavxt.newsforge.core.ta.OrderBlocks
import com.abhinavxt.newsforge.core.ta.Studies
import java.time.Instant

/** Everything worth knowing about one followed stock before the bell, on one card. */
data class GamePlanCard(
    val symbol: String,
    /** The pre-open auction's gap, per cent, when the auction has run. */
    val gapPercent: Double?,
    val newsSinceClose: Int,
    val latestHeadline: String?,
    val previousHigh: Double?,
    val previousLow: Double?,
    val previousClose: Double?,
    val pivots: Studies.Pivots?,
    /** The order block in play, bottom to top. */
    val block: Pair<Double, Double>?,
    val blockBullish: Boolean?,
    val warnings: List<BuyerWarning>,
    val deliveryPercent: Double?,
) {
    /** Gap with news first, then biggest gap, then news, then the rest. */
    val priority: Double
        get() = (if (newsSinceClose > 0 && gapPercent != null) 100.0 else 0.0) +
            kotlin.math.abs(gapPercent ?: 0.0) * 10 + newsSinceClose
}

object GamePlans {

    data class Story(val title: String, val publishedAt: Long, val symbols: List<String>)

    fun build(
        symbols: Collection<String>,
        daily: Map<String, List<Candle>>,
        preOpen: PreOpenSnapshot?,
        stories: List<Story>,
        events: List<UpcomingEvent>,
        flags: TradeFlags,
        nowMillis: Long,
    ): List<GamePlanCard> {
        val sinceClose = MarketClock.lastCloseMillis(nowMillis)
        val gaps = preOpen?.rows?.associate { it.symbol to it.gapPercent }.orEmpty()
        return symbols.map { symbol ->
            val bars = daily[symbol].orEmpty()
            val session = SymbolSignalsBuilder.completedSession(bars, nowMillis)
            val news = stories.filter { symbol in it.symbols && it.publishedAt >= sinceClose }
                .sortedByDescending { it.publishedAt }
            val zones = if (bars.size >= 30) runCatching { OrderBlocks.analyze(bars) }.getOrNull() else null
            val block = zones?.active
            GamePlanCard(
                symbol = symbol,
                gapPercent = gaps[symbol],
                newsSinceClose = news.size,
                latestHeadline = news.firstOrNull()?.title,
                previousHigh = session?.high,
                previousLow = session?.low,
                previousClose = session?.close,
                pivots = session?.let(Studies::pivots),
                block = block?.let { it.bottom to it.top },
                blockBullish = block?.bullish,
                warnings = BuyerWarnings.of(symbol, flags, events, nowMillis),
                deliveryPercent = flags.delivery[symbol],
            )
        }.sortedByDescending { it.priority }
    }

    /** "21-Dec-2026" style label for the session the levels come from. */
    fun sessionLabel(bars: List<Candle>, nowMillis: Long): String? =
        SymbolSignalsBuilder.completedSession(bars, nowMillis)?.let {
            Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate().toString()
        }
}

/** One block deal from the exchange's block window. */
data class BlockDeal(val symbol: String, val price: Double, val quantity: Long, val valueRupees: Double, val changePercent: Double?)

object BlockDeals {
    fun parse(rows: List<Map<String, String?>>): List<BlockDeal> = rows.mapNotNull { row ->
        val symbol = row["symbol"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val price = row["lastPrice"]?.replace(",", "")?.toDoubleOrNull() ?: return@mapNotNull null
        BlockDeal(
            symbol = symbol.uppercase(),
            price = price,
            quantity = row["totalTradedVolume"]?.replace(",", "")?.toDoubleOrNull()?.toLong() ?: 0L,
            valueRupees = row["totalTradedValue"]?.replace(",", "")?.toDoubleOrNull() ?: 0.0,
            changePercent = row["pChange"]?.toDoubleOrNull(),
        )
    }.sortedByDescending { it.valueRupees }
}
