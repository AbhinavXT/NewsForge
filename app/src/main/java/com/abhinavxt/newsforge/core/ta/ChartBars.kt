package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * The full-screen chart's bar sizes. The phone stores three sizes ([source]); the rest are
 * those merged, so no new size has to be asked of the desk.
 */
enum class Timeframe(val label: String, val source: CandleInterval, val minutes: Int = 0) {
    M1("1m", CandleInterval.MINUTE, 1),
    M5("5m", CandleInterval.FIVE_MINUTE, 5),
    M15("15m", CandleInterval.FIVE_MINUTE, 15),
    M30("30m", CandleInterval.FIVE_MINUTE, 30),
    H1("1h", CandleInterval.FIVE_MINUTE, 60),
    DAY("1D", CandleInterval.DAY),
    WEEK("1W", CandleInterval.DAY),
    MONTH("1M", CandleInterval.DAY),
}

enum class ChartType(val label: String) {
    CANDLES("Candles"),
    HOLLOW("Hollow candles"),
    HEIKIN_ASHI("Heikin Ashi"),
    BARS("Bars"),
    LINE("Line"),
    AREA("Area"),
}

object ChartBars {

    /** [bars] merged to [frame]. Intraday buckets count from the 09:15 open, as Kite's do. */
    fun resample(bars: List<Candle>, frame: Timeframe): List<Candle> {
        if (frame == Timeframe.M1 || frame == Timeframe.M5 || frame == Timeframe.DAY) return bars
        return bars.groupBy { bar ->
            val at = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE)
            val day = at.toLocalDate()
            when (frame) {
                Timeframe.WEEK -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) to 0
                Timeframe.MONTH -> day.withDayOfMonth(1) to 0
                else -> day to Math.floorDiv(at.hour * 60 + at.minute - OPEN_MINUTE, frame.minutes)
            }
        }.values.map { group ->
            Candle(
                openTimeMillis = group.first().openTimeMillis,
                open = group.first().open,
                high = group.maxOf { it.high },
                low = group.minOf { it.low },
                close = group.last().close,
                volume = group.sumOf { it.volume },
            )
        }
    }

    /**
     * Daily [bars] with the session [quote] describes as the last one, so the newest candle
     * moves with the price. A quote older than the newest bar changes nothing.
     */
    fun withSession(bars: List<Candle>, quote: Candle): List<Candle> {
        val newest = bars.lastOrNull() ?: return bars
        val day = dayOf(quote.openTimeMillis)
        val barDay = dayOf(newest.openTimeMillis)
        return when {
            day < barDay -> bars
            day == barDay -> bars.dropLast(1) + newest.copy(
                high = maxOf(newest.high, quote.high),
                low = minOf(newest.low, quote.low),
                close = quote.close,
                volume = maxOf(newest.volume, quote.volume),
            )
            else -> bars + quote.copy(openTimeMillis = day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli())
        }
    }

    fun heikinAshi(bars: List<Candle>): List<Candle> {
        val out = ArrayList<Candle>(bars.size)
        for (bar in bars) {
            val close = (bar.open + bar.high + bar.low + bar.close) / 4
            val open = out.lastOrNull()?.let { (it.open + it.close) / 2 } ?: ((bar.open + bar.close) / 2)
            out += bar.copy(open = open, high = maxOf(bar.high, open, close), low = minOf(bar.low, open, close), close = close)
        }
        return out
    }

    private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private const val OPEN_MINUTE = 9 * 60 + 15
}

/** A spot on the chart by time and price, so it stays put when the bar size changes. */
data class ChartPoint(val atMillis: Long, val price: Double)

/**
 * A line the reader drew: a trend line through two points, a level when [b] is null, or,
 * with [fib], the retracement levels of the move from [a] to [b].
 */
data class ChartDrawing(val a: ChartPoint, val b: ChartPoint? = null, val fib: Boolean = false) {

    /** Each retracement and its price: 0 where the move ended, 1 where it began. */
    fun fibLevels(): List<Pair<Double, Double>> {
        val end = b ?: return emptyList()
        return FIB_RATIOS.map { it to end.price + (a.price - end.price) * it }
    }

    /**
     * The part of a trend line from [startMillis] on, or null when it ended before then: a
     * line drawn on daily bars can start long before the first hourly one.
     */
    fun from(startMillis: Long): ChartDrawing? {
        val end = b ?: return this
        // Its levels run on to the newest bar, whenever the move was.
        if (fib) return this
        val (old, new) = if (a.atMillis <= end.atMillis) a to end else end to a
        if (old.atMillis >= startMillis) return this
        if (new.atMillis <= startMillis) return null
        val share = (startMillis - old.atMillis).toDouble() / (new.atMillis - old.atMillis)
        return ChartDrawing(ChartPoint(startMillis, old.price + (new.price - old.price) * share), new)
    }

    companion object {
        private val FIB_RATIOS = listOf(0.0, 0.236, 0.382, 0.5, 0.618, 0.786, 1.0)

        /** `time,price` or `time,price,time,price`, joined with `;`; a retracement starts `F`. */
        fun encode(list: List<ChartDrawing>): String =
            list.joinToString(";") { d -> (if (d.fib) "F" else "") + listOfNotNull(d.a, d.b).joinToString(",") { "${it.atMillis},${it.price}" } }

        fun decode(text: String?): List<ChartDrawing> = text.orEmpty().split(';').mapNotNull { part ->
            val fib = part.startsWith("F")
            val points = part.removePrefix("F").split(',').chunked(2).map { pair ->
                val at = pair[0].toLongOrNull() ?: return@mapNotNull null
                val price = pair.getOrNull(1)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
                ChartPoint(at, price)
            }
            if (points.size in (if (fib) 2 else 1)..2) ChartDrawing(points[0], points.getOrNull(1), fib) else null
        }
    }
}
