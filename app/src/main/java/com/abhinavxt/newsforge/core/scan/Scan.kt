package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.market.RelativeStrength
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.ta.Indicators
import com.abhinavxt.newsforge.core.ta.Studies
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Which way a scan leans, so a backtest knows what "right" means for it. */
enum class ScanSide { BULL, BEAR, NEUTRAL }

/** What a formula works today's figures out from. [published] is empty while the delivery files are not loaded. */
class StockData(
    val page: Fundamentals? = null,
    val delivery: List<DeliveryDay> = emptyList(),
    val published: Set<LocalDate> = emptySet(),
    /** Index closes by date. */
    val nifty: Map<LocalDate, Double> = emptyMap(),
    /** Days without a delivery file that were not sessions. */
    val closed: Set<LocalDate> = emptySet(),
    /** The delivery files have not finished loading a first time. */
    val loading: Boolean = true,
) {
    /** Finished sessions with prices in [bars] after the newest delivery file; none when there is no file. */
    fun after(bars: Collection<List<Candle>>, nowMillis: Long): Set<LocalDate> {
        val from = (published.maxOrNull() ?: return emptySet()).plusDays(1).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()
        return bars.flatMapTo(HashSet()) { own ->
            own.takeLastWhile { it.openTimeMillis >= from }.filter { it.volume > 0 && MarketClock.isFinalDaily(it.openTimeMillis, nowMillis) }
                .map { Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() }.filter(MarketClock::isTradingDay)
        }
    }

    /** Why delivery over [n] sessions is unknown for every stock, or null. [after] is the count of sessions from [after]. */
    fun deliveryGap(n: Int, after: Int): String? = when {
        after <= MAX_AFTER && PriceMeasures.complete(published, n, closed) -> null
        loading -> "Delivery figures are still loading."
        after > MAX_AFTER -> "NSE's newest delivery file on the phone is of ${DAY.format(published.max())}, too old for these prices."
        else -> "NSE's delivery files are incomplete or could not be read."
    }

    companion object {
        /** The last session's file comes out some hours after its prices. */
        const val MAX_AFTER = 1
        private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.US)
    }
}

/** A company's facts today, with the lead over the Nifty as it stood on earlier bars, and by bar the first and last one that lead compares. */
class DatedFacts(
    today: Map<Formula.Fact, Double>,
    val leadByBar: Map<Long, Double>,
    val leadSpans: Map<Long, LongRange> = emptyMap(),
    val data: StockData = StockData(),
) : Map<Formula.Fact, Double> by today

/**
 * One symbol's daily bars with the studies the scans read, each computed once.
 *
 * Lazy because a scan run asks for a handful of studies, and which handful depends on the
 * rules selected; computing all of them for fifty names to answer "breakout" would be the
 * waste this avoids.
 */
class ScanInput(
    val candles: List<Candle>,
    val facts: Map<Formula.Fact, Double> = emptyMap(),
    /** Bars whose overnight move was not trading, from [EventGaps]: a value comparing prices across one is unknown. */
    val breaks: Set<Int> = emptySet(),
    /** Tells today's unfinished bar, and accounts gone stale. */
    private val nowMillis: Long = System.currentTimeMillis(),
) {
    private val data: StockData? get() = (facts as? DatedFacts)?.data

    /** The sector or industry on the company page, as [Formula.groupName] writes it; null when not known. */
    fun group(industry: Boolean): String? = data?.page?.let { if (industry) it.industry else it.broadIndustry }?.let(Formula::groupName)?.ifEmpty { null }

    private val unfinished: Boolean by lazy { candles.isNotEmpty() && !MarketClock.isFinalDaily(candles.last().openTimeMillis, nowMillis) }

    private val breakDates: Set<LocalDate> by lazy { breaks.mapTo(HashSet()) { day(candles[it].openTimeMillis) } }

    private fun day(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private val days: List<LocalDate> by lazy { RelativeStrength.days(candles.map { it.openTimeMillis }) }

    /** Volatility as it stood on bar [i]; today's unfinished bar reads the one before. */
    fun volatility(i: Int, n: Int): Double? {
        val end = if (i == size - 1 && unfinished) i - 1 else i
        return PriceMeasures.volatility(candles, days, end, n, breakDates)
    }

    fun beta(n: Int): Double? {
        val nifty = data?.nifty?.filterKeys { MarketClock.isFinalDaily(MarketClock.closeMillis(it), nowMillis) } ?: return null
        return PriceMeasures.beta(if (unfinished) candles.dropLast(1) else candles, nifty, n, breakDates)
    }

    private val afterFiles: Int by lazy { data?.after(listOf(candles), nowMillis)?.size ?: 0 }

    /** Unknown when the newest file is more than a session behind the bars. */
    fun delivery(n: Int): Delivery? = data?.takeIf { afterFiles <= StockData.MAX_AFTER }?.let { PriceMeasures.delivery(it.delivery, it.published, candles, n, it.closed) }

    fun cagr(years: Int): Double? = data?.page?.priceCagr?.get(if (years == 1) "1 Year" else "$years Years")

    private val figures = HashMap<Pair<CompanyLine, Boolean>, CompanyFigures?>()

    private fun figures(line: CompanyLine, quarterly: Boolean): CompanyFigures? = figures.getOrPut(line to quarterly) {
        data?.page?.let { if (quarterly) CompanyLines.quarterly(it, line) else CompanyLines.yearly(it, line) }
    }

    /** The newest year ended over 18 months ago, or the newest quarter over 9: too old to be today's. */
    private fun stale(figures: CompanyFigures): Boolean {
        val end = figures.newest?.atEndOfMonth() ?: return true
        return end < day(nowMillis).minusMonths(if (figures.quarterly) 9 else 18)
    }

    fun company(o: Formula.Operand.Line): Double? {
        val figures = figures(o.line, o.quarterly)?.takeUnless(::stale) ?: return null
        return when (o.function) {
            LineFunction.VALUE -> figures.value()
            LineFunction.AGO -> figures.ago(o.n)
            LineFunction.GROWTH -> figures.growth(o.n)
            LineFunction.AVERAGE -> figures.average(o.n)
            LineFunction.MEDIAN -> figures.median(o.n)
            LineFunction.CHANGE -> figures.change(o.n)
        }
    }

    /** The period a figure is of, for a reader asking why; null for values that are the bar's own. */
    fun asOf(o: Formula.Operand): String? = when {
        o is Formula.Operand.Line -> figures(o.line, o.quarterly)?.let { f ->
            f.newest?.let {
                when {
                    stale(f) -> "too old, accounts end " + PERIOD.format(it)
                    o.function == LineFunction.AGO -> "accounts for " + PERIOD.format(it.minusMonths(o.n * if (o.quarterly) 3L else 12L))
                    else -> "accounts to " + PERIOD.format(it)
                }
            }
        }
        o is Formula.Operand.Of && o.series == Formula.Series.DELIVERY ->
            delivery(o.period!!)?.let { "delivery to ${DAY.format(it.upTo)}" } ?: data?.deliveryGap(o.period, afterFiles)?.removeSuffix(".")
        o is Formula.Operand.Known && o.fact in Formula.DATE_FACTS && o.fact !in facts ->
            if (o.fact == Formula.Fact.RESULTS_IN) "no results date announced" else "no results meeting on record"
        else -> null
    }

    val size: Int get() = candles.size

    /** [fact] on bar [i]. Only the lead has a past; every other fact is today's, whatever the bar. */
    fun fact(fact: Formula.Fact, i: Int): Double? = when {
        breaks.isNotEmpty() && fact in ScanResults.STRENGTH_FACTS && leadCrosses(i) -> null
        fact == Formula.Fact.LEAD && i < size - 1 && facts is DatedFacts -> facts.leadByBar[candles[i].openTimeMillis]
        else -> facts[fact]
    }

    /** By the days the lead really compares, since those without a Nifty close are left out of it. */
    private fun leadCrosses(i: Int): Boolean {
        val span = (facts as? DatedFacts)?.leadSpans?.get(candles[i].openTimeMillis) ?: return crosses(i - RelativeStrength.reach(i), i)
        return breaks.any { candles[it].openTimeMillis in span.first + 1..span.last }
    }

    /** The same bars taken as they stand. */
    val unguarded: ScanInput by lazy { if (breaks.isEmpty()) this else ScanInput(candles, facts, nowMillis = nowMillis) }

    /** Whether a price on bar [from] and one on bar [to] have one of [breaks] between them. */
    fun crosses(from: Int, to: Int): Boolean = breaks.any { it in from + 1..to }

    private val starts = HashMap<Timeframe, List<Int>>()

    /** The first bar of each week or month. */
    fun starts(frame: Timeframe): List<Int> = starts.getOrPut(frame) {
        val opens = ChartBars.resample(candles, frame).mapTo(HashSet()) { it.openTimeMillis }
        candles.indices.filter { candles[it].openTimeMillis in opens }
    }

    val closes: List<Double> = candles.map { it.close }
    val volumes: List<Double> = candles.map { it.volume }

    val rsi: List<Double?> by lazy { Indicators.rsi(closes) }
    val macd: Indicators.Macd by lazy { Indicators.macd(closes) }
    val sma20: List<Double?> by lazy { Studies.sma(closes, 20) }
    val sma50: List<Double?> by lazy { Studies.sma(closes, 50) }
    val sma200: List<Double?> by lazy { Studies.sma(closes, 200) }
    val squeeze: List<Boolean?> by lazy { Studies.squeeze(candles) }

    private val formulaCache = HashMap<Triple<Formula.Series, Int?, Timeframe>, List<Double?>>()

    /** One of [Formula]'s values over the whole history, computed once per input. */
    fun series(series: Formula.Series, period: Int?, frame: Timeframe = Timeframe.DAY): List<Double?> =
        formulaCache.getOrPut(Triple(series, period, frame)) {
            if (frame == Timeframe.DAY) Formula.compute(series, period, this) else Formula.compute(series, period, frame, this)
        }

    fun close(i: Int): Double = candles[i].close

    /** Highest high over bars `from..to`, both inclusive. */
    fun highest(from: Int, to: Int): Double {
        var best = Double.NEGATIVE_INFINITY
        for (j in from..to) best = maxOf(best, candles[j].high)
        return best
    }

    fun lowest(from: Int, to: Int): Double {
        var best = Double.POSITIVE_INFINITY
        for (j in from..to) best = minOf(best, candles[j].low)
        return best
    }

    fun averageVolume(from: Int, to: Int): Double {
        var sum = 0.0
        for (j in from..to) sum += candles[j].volume
        return sum / (to - from + 1)
    }

    fun barRange(i: Int): Double = candles[i].high - candles[i].low

    private companion object {
        val PERIOD: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.US)
    }

    /** Change from the previous close, per cent; null on the first bar, a zero close or one of [breaks]. */
    fun changePercent(i: Int): Double? {
        if (i < 1 || i in breaks) return null
        val prev = candles[i - 1].close
        if (prev <= 0.0) return null
        return (candles[i].close - prev) / prev * 100.0
    }
}

/**
 * The on-phone screeners: rules evaluated against daily bars, one bar at a time.
 *
 * Each rule answers "did this fire on bar i", never "is it true now", so the same
 * definition serves today's list, a streak (how many sessions running it has held) and a
 * backtest across a year of history. Thresholds follow PKScreener's defaults where it has
 * one — a volume gainer at 2.5× the last seven sessions, a consolidation inside 10 %.
 *
 * Every rule assumes `i >= minBars - 1`; [ScanEngine] guards that, so the bodies index
 * freely.
 */
enum class Scan(
    val label: String,
    val blurb: String,
    val side: ScanSide,
    /** Bars needed before bar i can be judged at all, i itself included. */
    val minBars: Int,
    /** Bars back to the oldest price it compares with bar i's; 0 when it compares none. */
    val compares: Int = 0,
) {
    BREAKOUT("Breakout", "Closed above the 20-day high on 1.5× its average volume", ScanSide.BULL, 21, 20) {
        override fun at(s: ScanInput, i: Int): Boolean =
            s.close(i) > s.highest(i - 20, i - 1) &&
                s.volumes[i] >= VOLUME_CONFIRM * s.averageVolume(i - 20, i - 1)
    },
    BREAKDOWN("Breakdown", "Closed below the 20-day low on 1.5× its average volume", ScanSide.BEAR, 21, 20) {
        override fun at(s: ScanInput, i: Int): Boolean =
            s.close(i) < s.lowest(i - 20, i - 1) &&
                s.volumes[i] >= VOLUME_CONFIRM * s.averageVolume(i - 20, i - 1)
    },
    NEAR_BREAKOUT("Probable breakout", "Tight 20-day base, closing within 2 % of its top", ScanSide.BULL, 21, 20) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val top = s.highest(i - 20, i - 1)
            val bottom = s.lowest(i - 20, i - 1)
            if (bottom <= 0.0) return false
            val close = s.close(i)
            return (top - bottom) / bottom * 100.0 <= BASE_PERCENT &&
                close <= top && close >= top * (1 - NEAR_PERCENT / 100.0)
        }
    },
    CONSOLIDATING("Consolidating", "The last 20 sessions traded inside a 10 % range", ScanSide.NEUTRAL, 20, 19) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val bottom = s.lowest(i - 19, i)
            if (bottom <= 0.0) return false
            return (s.highest(i - 19, i) - bottom) / bottom * 100.0 <= BASE_PERCENT
        }
    },
    NR4("NR4", "Narrowest daily range of the last four sessions", ScanSide.NEUTRAL, 4) {
        override fun at(s: ScanInput, i: Int): Boolean = narrowest(s, i, 4)
    },
    NR7("NR7", "Narrowest daily range of the last seven sessions", ScanSide.NEUTRAL, 7) {
        override fun at(s: ScanInput, i: Int): Boolean = narrowest(s, i, 7)
    },
    INSIDE_BAR("Inside bar", "Today's range sat inside yesterday's", ScanSide.NEUTRAL, 2, 1) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val today = s.candles[i]
            val before = s.candles[i - 1]
            return today.high < before.high && today.low > before.low
        }
    },
    YEAR_HIGH("52-week high", "Traded above every high of the past year", ScanSide.BULL, 150, 252) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val from = yearStart(s, i) ?: return false
            return s.candles[i].high > s.highest(from, i - 1)
        }
    },
    YEAR_LOW("52-week low", "Traded below every low of the past year", ScanSide.BEAR, 150, 252) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val from = yearStart(s, i) ?: return false
            return s.candles[i].low < s.lowest(from, i - 1)
        }
    },
    VOLUME_SURGE("Volume gainer", "Volume at least 2.5× its last seven sessions", ScanSide.NEUTRAL, 8) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val base = s.averageVolume(i - 7, i - 1)
            return base > 0.0 && s.volumes[i] >= VOLUME_SURGE_RATIO * base
        }
    },
    MOMENTUM("RSI + MACD bullish", "MACD crossed up in the last 3 sessions, RSI 50–70", ScanSide.BULL, 36) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val rsi = s.rsi[i] ?: return false
            return rsi in 50.0..70.0 && crossed(s, i, up = true)
        }
    },
    MACD_BEARISH("RSI + MACD bearish", "MACD crossed down in the last 3 sessions, RSI under 50", ScanSide.BEAR, 36) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val rsi = s.rsi[i] ?: return false
            return rsi < 50.0 && crossed(s, i, up = false)
        }
    },
    OVERSOLD_BOUNCE("Oversold bounce", "RSI climbed back over 30 within three sessions", ScanSide.BULL, 18) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val now = s.rsi[i] ?: return false
            if (now < 30.0) return false
            return (i - 3 until i).any { j -> (s.rsi[j] ?: 100.0) < 30.0 }
        }
    },
    THREE_UP("Three up days", "Closed at least 2 % higher three sessions running", ScanSide.BULL, 4, 3) {
        override fun at(s: ScanInput, i: Int): Boolean =
            (i - 2..i).all { j -> (s.changePercent(j) ?: 0.0) >= 2.0 }
    },
    HIGHER_HIGHS("Higher highs & lows", "Three sessions of higher highs and higher lows", ScanSide.BULL, 4, 3) {
        override fun at(s: ScanInput, i: Int): Boolean = (i - 2..i).all { j ->
            s.candles[j].high > s.candles[j - 1].high && s.candles[j].low > s.candles[j - 1].low
        }
    },
    GOLDEN_CROSS("Golden cross", "50-day average crossed above the 200-day this week", ScanSide.BULL, 206) {
        override fun at(s: ScanInput, i: Int): Boolean = averagesCrossed(s, i, up = true)
    },
    DEATH_CROSS("Death cross", "50-day average crossed below the 200-day this week", ScanSide.BEAR, 206) {
        override fun at(s: ScanInput, i: Int): Boolean = averagesCrossed(s, i, up = false)
    },
    UPTREND("Above the 200-day", "Above a rising 200-day average", ScanSide.BULL, 221) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val now = s.sma200[i] ?: return false
            val before = s.sma200[i - 20] ?: return false
            return s.close(i) > now && now > before
        }
    },
    SQUEEZE("In a squeeze", "Bollinger bands inside Keltner for five sessions", ScanSide.NEUTRAL, 24) {
        override fun at(s: ScanInput, i: Int): Boolean = (i - 4..i).all { s.squeeze[it] == true }
    },
    SQUEEZE_FIRED("Squeeze fired up", "A squeeze just released with price above its 20-day", ScanSide.BULL, 21) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val average = s.sma20[i] ?: return false
            return s.squeeze[i - 1] == true && s.squeeze[i] == false && s.close(i) > average
        }
    },
    VCP("Volatility contraction", "Three shrinking pullbacks on drying volume, above the 50-day", ScanSide.BULL, 60, 59) {
        override fun at(s: ScanInput, i: Int): Boolean {
            val average = s.sma50[i] ?: return false
            if (s.close(i) <= average) return false
            val depths = (0 until 3).map { k ->
                val from = i - 59 + k * 20
                val top = s.highest(from, from + 19)
                if (top <= 0.0) return false
                (top - s.lowest(from, from + 19)) / top * 100.0
            }
            val volumeEarly = s.averageVolume(i - 59, i - 40)
            val volumeLate = s.averageVolume(i - 19, i)
            return depths[0] > depths[1] && depths[1] > depths[2] &&
                depths[2] <= VCP_FINAL_PERCENT && volumeLate < volumeEarly
        }
    },
    GAP_UP("Gap up", "Opened at least 1 % above yesterday's high", ScanSide.BULL, 2, 1) {
        override fun at(s: ScanInput, i: Int): Boolean =
            s.candles[i].open >= s.candles[i - 1].high * (1 + GAP_PERCENT / 100.0)
    },
    GAP_DOWN("Gap down", "Opened at least 1 % below yesterday's low", ScanSide.BEAR, 2, 1) {
        override fun at(s: ScanInput, i: Int): Boolean =
            s.candles[i].open <= s.candles[i - 1].low * (1 - GAP_PERCENT / 100.0)
    },
    ;

    /** Whether the rule fired on bar [i]. Callers go through [ScanEngine.fires]. */
    abstract fun at(s: ScanInput, i: Int): Boolean

    companion object {
        const val VOLUME_CONFIRM = 1.5
        const val VOLUME_SURGE_RATIO = 2.5
        const val BASE_PERCENT = 10.0
        const val NEAR_PERCENT = 2.0
        const val VCP_FINAL_PERCENT = 8.0
        const val GAP_PERCENT = 1.0

        /** Bars wanted before "a year's high" means a year rather than whatever is held. */
        const val YEAR_MIN_BARS = 150
        private const val YEAR_MS = 365L * 24 * 60 * 60 * 1000

        fun parse(name: String): Scan? = entries.firstOrNull { it.name == name }

        private fun narrowest(s: ScanInput, i: Int, n: Int): Boolean {
            val today = s.barRange(i)
            return (i - n + 1 until i).all { s.barRange(it) > today }
        }

        /** First bar inside the year before bar i, or null when too little history is held. */
        private fun yearStart(s: ScanInput, i: Int): Int? {
            val since = s.candles[i].openTimeMillis - YEAR_MS
            var from = i
            while (from > 0 && s.candles[from - 1].openTimeMillis >= since) from--
            return if (i - from >= YEAR_MIN_BARS - 1) from else null
        }

        /** MACD line crossed its signal, in the given direction, on one of the last 3 bars. */
        private fun crossed(s: ScanInput, i: Int, up: Boolean): Boolean {
            val line = s.macd.line
            val signal = s.macd.signal
            val nowLine = line[i] ?: return false
            val nowSignal = signal[i] ?: return false
            if (up != (nowLine > nowSignal)) return false
            return (i - 2..i).any { j ->
                val l0 = line[j - 1]
                val s0 = signal[j - 1]
                val l1 = line[j]
                val s1 = signal[j]
                if (l0 == null || s0 == null || l1 == null || s1 == null) {
                    false
                } else if (up) {
                    l0 <= s0 && l1 > s1
                } else {
                    l0 >= s0 && l1 < s1
                }
            }
        }

        private fun averagesCrossed(s: ScanInput, i: Int, up: Boolean): Boolean =
            (i - 4..i).any { j ->
                val f0 = s.sma50[j - 1]
                val l0 = s.sma200[j - 1]
                val f1 = s.sma50[j]
                val l1 = s.sma200[j]
                if (f0 == null || l0 == null || f1 == null || l1 == null) {
                    false
                } else if (up) {
                    f0 <= l0 && f1 > l1
                } else {
                    f0 >= l0 && f1 < l1
                }
            } && ((s.sma50[i] ?: 0.0) > (s.sma200[i] ?: 0.0)) == up
    }
}
