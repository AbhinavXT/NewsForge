package com.abhinavxt.newsforge.core.scan

import java.util.Locale

/** One constituent's day, as the exchange's index response describes it. */
data class Mover(
    val symbol: String,
    val last: Double,
    val changePercent: Double,
    val dayHigh: Double?,
    val dayLow: Double?,
    val yearHigh: Double?,
    val yearLow: Double?,
    val volume: Long?,
) {
    /** Where the price sits in the day's range: 0 at the low, 1 at the high. */
    val placeInDay: Double?
        get() {
            val low = dayLow ?: return null
            val high = dayHigh?.takeIf { it > low } ?: return null
            return (last - low) / (high - low)
        }
}

/**
 * The whole index's day in lists: super gainers and losers, new 52-week highs and lows.
 *
 * These need no history on the phone. The exchange's index response already carries
 * each constituent's day range and its 52-week range, so "made a new 52-week high today"
 * is a comparison of two numbers in the same row — the one screen that can cover five
 * hundred names without five hundred candle requests.
 */
data class MarketMovers(
    val index: String,
    val takenAtMillis: Long,
    val constituents: Int,
    val gainers: List<Mover>,
    val losers: List<Mover>,
    val newHighs: List<Mover>,
    val newLows: List<Mover>,
    /** Within [MarketMoversBuilder.NEAR_PERCENT] of the 52-week high, not through it. */
    val nearHighs: List<Mover>,
    val volumeLeaders: List<Mover>,
    /** The index's own move, when its row came with the constituents. */
    val indexChangePercent: Double? = null,
    /** Furthest ahead of the index today, by percentage points. */
    val leaders: List<Mover> = emptyList(),
    /** Furthest behind it. */
    val laggards: List<Mover> = emptyList(),
) {
    /** Points ahead of (or behind) the index; null when the index move is unknown. */
    fun relative(mover: Mover): Double? = indexChangePercent?.let { mover.changePercent - it }

    val isEmpty: Boolean
        get() = gainers.isEmpty() && losers.isEmpty() && newHighs.isEmpty() && newLows.isEmpty()
}

object MarketMoversBuilder {

    /** PKScreener's "super gainer": a day's move of at least this, either way. */
    const val SUPER_MOVE_PERCENT = 5.0
    const val NEAR_PERCENT = 2.0
    const val MAX_PER_LIST = 15
    const val LEADERS = 10

    /** Fewer rows than this is a broken response, not a quiet market. */
    const val MIN_ROWS = 20

    fun fromRows(rows: List<Map<String, String?>>, index: String, nowMillis: Long): MarketMovers? {
        val movers = rows.mapNotNull { row -> mover(row, index) }
        if (movers.size < MIN_ROWS) return null

        fun List<Mover>.top(by: (Mover) -> Double) = sortedByDescending(by).take(MAX_PER_LIST)
        val indexChange = indexChange(rows, index)

        return MarketMovers(
            index = index,
            takenAtMillis = nowMillis,
            constituents = movers.size,
            gainers = movers.filter { it.changePercent >= SUPER_MOVE_PERCENT }.top { it.changePercent },
            losers = movers.filter { it.changePercent <= -SUPER_MOVE_PERCENT }.top { -it.changePercent },
            // The day's high at or through the year's: NSE's year range already includes
            // today, so a new high is the two being equal.
            newHighs = movers.filter { m ->
                val year = m.yearHigh
                val day = m.dayHigh
                year != null && day != null && year > 0 && day >= year
            }.top { it.changePercent },
            newLows = movers.filter { m ->
                val year = m.yearLow
                val day = m.dayLow
                year != null && day != null && year > 0 && day <= year
            }.top { -it.changePercent },
            nearHighs = movers.filter { m ->
                val year = m.yearHigh ?: return@filter false
                val day = m.dayHigh ?: return@filter false
                year > 0 && day < year && m.last >= year * (1 - NEAR_PERCENT / 100.0)
            }.top { it.last / (it.yearHigh ?: it.last) },
            volumeLeaders = movers.filter { (it.volume ?: 0L) > 0L }.top { (it.volume ?: 0L).toDouble() },
            indexChangePercent = indexChange,
            // Against the index rather than in absolute terms: on a red day the stock up
            // one per cent is the leader, and that is the one that runs when it turns.
            leaders = movers.top { it.changePercent }.take(LEADERS),
            laggards = movers.top { -it.changePercent }.take(LEADERS),
        )
    }

    /** Every constituent's day, unsorted. */
    fun all(rows: List<Map<String, String?>>, index: String): List<Mover> = rows.mapNotNull { mover(it, index) }

    /** The index's own move, from its row among the constituents. */
    fun indexChange(rows: List<Map<String, String?>>, index: String): Double? =
        rows.firstOrNull { it["symbol"]?.trim().equals(index.trim(), ignoreCase = true) }?.let { number(it["pChange"]) }

    private fun mover(row: Map<String, String?>, index: String): Mover? {
        val symbol = row["symbol"]?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        // The index's own row rides along in its constituent list.
        if (symbol.equals(index.trim(), ignoreCase = true) || ' ' in symbol) return null
        val last = number(row["lastPrice"]) ?: return null
        val change = number(row["pChange"]) ?: run {
            val prev = number(row["previousClose"]) ?: return null
            if (prev <= 0.0) return null
            (last - prev) / prev * 100.0
        }
        return Mover(
            symbol = symbol,
            last = last,
            changePercent = change,
            dayHigh = number(row["dayHigh"]),
            dayLow = number(row["dayLow"]),
            yearHigh = number(row["yearHigh"]),
            yearLow = number(row["yearLow"]),
            volume = number(row["totalTradedVolume"])?.toLong(),
        )
    }

    /** The symbols of an index, from the same response; used to pick a scan universe. */
    fun members(rows: List<Map<String, String?>>, index: String): List<String> =
        rows.mapNotNull { row -> mover(row, index)?.symbol }.distinct()

    private fun number(raw: String?): Double? =
        raw?.trim()?.replace(",", "")?.toDoubleOrNull()?.takeIf { it.isFinite() }
}
