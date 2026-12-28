package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.desk.DeskPayload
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
    M3("3m", CandleInterval.MINUTE, 3),
    M5("5m", CandleInterval.FIVE_MINUTE, 5),
    M10("10m", CandleInterval.FIVE_MINUTE, 10),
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
    HLC("High-low-close bars"),
    LINE("Line"),
    STEP("Step line"),
    BASELINE("Baseline"),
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

    /** When an intraday [bar] of size [frame] is complete; the day's last one is cut short by the close. */
    fun endMillis(bar: Candle, frame: Timeframe): Long {
        val at = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE)
        val bucket = Math.floorDiv(at.hour * 60 + at.minute - OPEN_MINUTE, frame.minutes)
        val end = at.toLocalDate().atStartOfDay(MarketClock.ZONE).plusMinutes(OPEN_MINUTE + (bucket + 1L) * frame.minutes)
        val close = at.with(MarketClock.CLOSE_TIME)
        return (if (at < close && end > close) close else end).toInstant().toEpochMilli()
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

    /**
     * Daily [bars] with [quote]'s session as the last one. The exchange's history has no bar for a session
     * still running, so without this a daily chart ends a session behind the price above it.
     * A quote from a shut day or from before the open is not a session and adds nothing; that
     * skips a weekend muhurat session too. A zero open, high or low is the exchange saying
     * it has none, not a price.
     */
    fun withQuote(bars: List<Candle>, quote: DeskPayload?): List<Candle> {
        val last = quote?.ltp?.takeIf { it > 0 } ?: return bars
        val at = quote.timestampMillis ?: return bars
        val time = Instant.ofEpochMilli(at).atZone(MarketClock.ZONE)
        if (!MarketClock.isTradingDay(time.toLocalDate()) || time.toLocalTime() < MarketClock.OPEN_TIME) return bars
        val open = quote.dayOpen?.takeIf { it > 0 }
        return withSession(
            bars,
            Candle(
                openTimeMillis = at,
                open = open ?: last,
                high = maxOf(quote.dayHigh ?: last, open ?: last, last),
                low = minOf(quote.dayLow?.takeIf { it > 0 } ?: last, open ?: last, last),
                close = last,
                volume = quote.volume?.toDouble() ?: 0.0,
            ),
        )
    }

    /**
     * The daily [stored] bars whose session is over, for anything that judges or plans: a bar
     * still running can make or undo a finding before the day is out.
     */
    fun closed(stored: List<Candle>, nowMillis: Long): List<Candle> =
        stored.filter { MarketClock.isFinalDaily(it.openTimeMillis, nowMillis) }

    /**
     * The finished session [quote] describes as the bar after [last], or null when it is not
     * the next one: a missed day, or a split since, needs the history read again instead.
     */
    fun nextSession(last: Candle, quote: DeskPayload): Candle? {
        val close = quote.ltp?.takeIf { it > 0 } ?: return null
        val before = quote.previousClose?.takeIf { it > 0 } ?: return null
        val day = dayOf(quote.timestampMillis ?: return null)
        val lastDay = dayOf(last.openTimeMillis)
        val previous = generateSequence(day.minusDays(1)) { it.minusDays(1) }.first { MarketClock.isTradingDay(it) }
        if (lastDay != previous || kotlin.math.abs(last.close / before - 1) > SAME_CLOSE) return null
        return Candle(
            // The same time of day as the bar before, so a later reading of this session replaces it.
            openTimeMillis = last.openTimeMillis + java.time.temporal.ChronoUnit.DAYS.between(lastDay, day) * DAY_MS,
            open = quote.dayOpen ?: close,
            high = maxOf(quote.dayHigh ?: close, close),
            low = minOf(quote.dayLow ?: close, close),
            close = close,
            volume = quote.volume?.toDouble() ?: return null,
        )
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
    private const val DAY_MS = 86_400_000L

    /** Half a per cent: the closing price and the last trade differ a little; a split differs a lot. */
    private const val SAME_CLOSE = 0.005
}

/** A spot on the chart by time and price, so it stays put when the bar size changes. */
data class ChartPoint(val atMillis: Long, val price: Double)

/** What a drawing with two points is. [mark] is stored; do not change it. */
enum class DrawingShape(val mark: String) {
    LINE(""),
    FIB("F"),
    /** Runs on past its later point to the edge of the chart. */
    RAY("R"),
    BOX("B"),
}

/**
 * Something the reader drew: a level when [b] is null, else a [shape] set by two points. A
 * [DrawingShape.FIB] marks the retracement levels of the move from [a] to [b].
 */
data class ChartDrawing(val a: ChartPoint, val b: ChartPoint? = null, val shape: DrawingShape = DrawingShape.LINE) {

    /** Each retracement and its price: 0 where the move ended, 1 where it began. */
    fun fibLevels(): List<Pair<Double, Double>> {
        val end = b ?: return emptyList()
        return FIB_RATIOS.map { it to end.price + (a.price - end.price) * it }
    }

    /**
     * The part of the drawing from [startMillis] on, or null when it ended before then: a
     * line drawn on daily bars can start long before the first hourly one.
     */
    fun from(startMillis: Long): ChartDrawing? {
        val end = b ?: return this
        // Its levels run on to the newest bar, whenever the move was.
        if (shape == DrawingShape.FIB) return this
        val (old, new) = if (a.atMillis <= end.atMillis) a to end else end to a
        if (old.atMillis >= startMillis) return this
        if (shape == DrawingShape.BOX) return if (new.atMillis <= startMillis) null else copy(a = old.copy(atMillis = startMillis), b = new)
        val length = new.atMillis - old.atMillis
        if (new.atMillis <= startMillis && (shape != DrawingShape.RAY || length == 0L)) return null
        fun at(millis: Long) = ChartPoint(millis, old.price + (new.price - old.price) * (millis - old.atMillis) / length)
        return copy(a = at(startMillis), b = if (new.atMillis <= startMillis) at(startMillis + length) else new)
    }

    companion object {
        private val FIB_RATIOS = listOf(0.0, 0.236, 0.382, 0.5, 0.618, 0.786, 1.0)

        /** `time,price` or `time,price,time,price`, joined with `;`; anything but a plain line starts with its [DrawingShape.mark]. */
        fun encode(list: List<ChartDrawing>): String =
            list.joinToString(";") { d -> d.shape.mark + listOfNotNull(d.a, d.b).joinToString(",") { "${it.atMillis},${it.price}" } }

        fun decode(text: String?): List<ChartDrawing> = text.orEmpty().split(';').mapNotNull { part ->
            val shape = DrawingShape.entries.firstOrNull { it.mark == part.take(1) } ?: DrawingShape.LINE
            val points = part.removePrefix(shape.mark).split(',').chunked(2).map { pair ->
                val at = pair[0].toLongOrNull() ?: return@mapNotNull null
                val price = pair.getOrNull(1)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
                ChartPoint(at, price)
            }
            if (points.size in (if (shape == DrawingShape.LINE) 1 else 2)..2) ChartDrawing(points[0], points.getOrNull(1), shape) else null
        }
    }
}

/** A chart set-up saved under a name. */
data class ChartLayout(val name: String, val frame: Timeframe, val type: ChartType, val studies: List<StudyInstance>) {
    companion object {
        /** One a line: name, bar size, look and indicators, separated by tabs. */
        fun encode(list: List<ChartLayout>): String =
            list.joinToString("\n") { listOf(it.name.replace(Regex("\\s+"), " "), it.frame.name, it.type.name, StudyInstance.encode(it.studies)).joinToString("\t") }

        fun decode(raw: String?): List<ChartLayout> = raw.orEmpty().lines().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size != 4) return@mapNotNull null
            ChartLayout(
                p[0], Timeframe.entries.firstOrNull { it.name == p[1] } ?: return@mapNotNull null,
                ChartType.entries.firstOrNull { it.name == p[2] } ?: return@mapNotNull null, StudyInstance.decode(p[3]).orEmpty(),
            )
        }
    }
}

/** A moment worth marking on the chart: under the bar when [up], over it when not. */
data class ChartEvent(val atMillis: Long, val up: Boolean, val label: String)

object ChartEvents {
    /** Where Supertrend (10, 3) turned, and where the 20-bar EMA crossed the 50. */
    fun of(bars: List<Candle>, intraday: Boolean): List<ChartEvent> {
        val c = StudyContext(bars, intraday)
        val (line, turn) = ChartStudies.superTrend(c, 10, 3.0)
        val fast = Series.ema(c.close, 20)
        val slow = Series.ema(c.close, 50)
        return (1 until bars.size).flatMap { i ->
            listOfNotNull(
                if (!line[i - 1].isNaN() && turn[i] != turn[i - 1]) ChartEvent(bars[i].openTimeMillis, turn[i] == 1, "ST") else null,
                if (!slow[i - 1].isNaN() && fast[i] > slow[i] != fast[i - 1] > slow[i - 1]) ChartEvent(bars[i].openTimeMillis, fast[i] > slow[i], "EMA") else null,
            )
        }
    }
}
