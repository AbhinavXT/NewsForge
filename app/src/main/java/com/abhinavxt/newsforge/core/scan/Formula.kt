package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.ta.Indicators
import com.abhinavxt.newsforge.core.ta.Studies
import java.util.Locale

/**
 * A typed scan: conditions on daily bars, in a small language a reader can write on a
 * phone keyboard, the way Chartink and Streak let you describe a set-up.
 *
 * ```
 * rsi(14) < 30 and close > sma(200)
 * close crosses above high(20) and volratio(20) > 2
 * ret(5) > 8 and from52h > -5
 * close > 1.02 * ema(21)
 * ```
 *
 * Every condition must hold on the bar. The values are the [Series] below; a number may
 * scale a value (`2 * atr(14)`). Parsing never throws: a bad formula comes back as a
 * [Parsed.Error] naming what went wrong and where.
 */
object Formula {

    /** A value per bar. [period] is the look-back where the value has one. */
    enum class Series(val word: String, val help: String, val defaultPeriod: Int?) {
        CLOSE("close", "Closing price", null),
        OPEN("open", "Opening price", null),
        HIGH_BAR("dayhigh", "The bar's high", null),
        LOW_BAR("daylow", "The bar's low", null),
        VOLUME("volume", "Shares traded", null),
        CHANGE("change", "Change from the previous close, %", null),
        GAP("gap", "Open against the previous close, %", null),
        SMA("sma", "Simple moving average of closes", 20),
        EMA("ema", "Exponential moving average of closes", 20),
        RSI("rsi", "Relative strength index, 0–100", 14),
        MFI("mfi", "Money flow index, 0–100", 14),
        MACD("macd", "MACD line (12, 26)", null),
        MACD_SIGNAL("signal", "MACD signal line (9)", null),
        MACD_HIST("hist", "MACD histogram", null),
        ATR("atr", "Average true range, in rupees", 14),
        ATR_PCT("atrpct", "Average true range as % of the close", 14),
        VOL_AVG("volavg", "Average volume of the previous n sessions", 20),
        VOL_RATIO("volratio", "Volume against the previous n sessions' average", 20),
        HIGHEST("high", "Highest high of the previous n sessions, today excluded", 20),
        LOWEST("low", "Lowest low of the previous n sessions, today excluded", 20),
        RETURN("ret", "Change over the last n sessions, %", 5),
        FROM_HIGH("from52h", "Distance from the 52-week high, % (0 at the high, negative below)", null),
        FROM_LOW("from52l", "Distance above the 52-week low, %", null),
        BB_UPPER("bbupper", "Upper Bollinger band (n, 2σ)", 20),
        BB_LOWER("bblower", "Lower Bollinger band (n, 2σ)", 20),
        RANGE_PCT("rangepct", "The bar's high–low range as % of the close", null),
        ;

        companion object {
            fun of(word: String): Series? = entries.firstOrNull { it.word == word }
        }
    }

    enum class Op(val text: String) {
        GT(">"), LT("<"), GE(">="), LE("<="), CROSS_ABOVE("crosses above"), CROSS_BELOW("crosses below");
    }

    /** A value: a series (scaled by [factor]) or a constant. */
    sealed interface Operand {
        data class Of(val series: Series, val period: Int?, val factor: Double = 1.0) : Operand
        data class Const(val value: Double) : Operand
    }

    data class Condition(val left: Operand, val op: Op, val right: Operand)

    sealed interface Parsed {
        data class Ok(val conditions: List<Condition>) : Parsed
        data class Error(val message: String) : Parsed
    }

    const val MAX_PERIOD = 250

    fun parse(text: String): Parsed {
        val clauses = text.lowercase(Locale.ROOT)
            .replace('\n', ' ')
            .split(Regex("\\s+and\\s+|\\s*&&\\s*|\\s*;\\s*"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (clauses.isEmpty()) return Parsed.Error("Write at least one condition, like rsi(14) < 30")
        val out = ArrayList<Condition>()
        for ((n, clause) in clauses.withIndex()) {
            val c = condition(clause) ?: return Parsed.Error("Condition ${n + 1} (“$clause”) isn't one I can read")
            if (c is String) return Parsed.Error("Condition ${n + 1}: $c")
            out += c as Condition
        }
        return Parsed.Ok(out)
    }

    /** A condition, or a String saying what is wrong, or null when no operator was found. */
    private fun condition(clause: String): Any? {
        val ops = listOf(
            "crosses above" to Op.CROSS_ABOVE, "crosses below" to Op.CROSS_BELOW,
            ">=" to Op.GE, "<=" to Op.LE, ">" to Op.GT, "<" to Op.LT,
        )
        for ((text, op) in ops) {
            val at = clause.indexOf(text)
            if (at < 0) continue
            val left = operand(clause.substring(0, at).trim())
            val right = operand(clause.substring(at + text.length).trim())
            if (left is String) return left
            if (right is String) return right
            left as Operand
            right as Operand
            if (left is Operand.Const && right is Operand.Const) return "both sides are numbers"
            return Condition(left, op, right)
        }
        return null
    }

    private val SERIES = Regex("^([a-z0-9]+)(?:\\(\\s*(\\d+)\\s*\\))?$")

    /** An operand, or a String saying what is wrong with it. */
    private fun operand(raw: String): Any {
        if (raw.isEmpty()) return "a side is empty"
        raw.toDoubleOrNull()?.let { return Operand.Const(it) }
        // "2 * atr(14)" or "atr(14) * 2"
        val star = raw.indexOf('*')
        if (star >= 0) {
            val a = raw.substring(0, star).trim()
            val b = raw.substring(star + 1).trim()
            val (num, rest) = a.toDoubleOrNull()?.let { it to b } ?: (b.toDoubleOrNull() ?: return "“$raw” needs a number on one side of *") to a
            val inner = operand(rest)
            if (inner !is Operand.Of) return if (inner is String) inner else "“$raw” multiplies two numbers"
            return inner.copy(factor = inner.factor * num)
        }
        val m = SERIES.matchEntire(raw) ?: return "“$raw” isn't a value I know"
        val series = Series.of(m.groupValues[1]) ?: return "“${m.groupValues[1]}” isn't a value I know"
        val given = m.groupValues[2].toIntOrNull()
        if (given != null && series.defaultPeriod == null) return "${series.word} takes no period"
        val period = given ?: series.defaultPeriod
        if (period != null && (period < 1 || period > MAX_PERIOD)) return "${series.word}'s period must be 1–$MAX_PERIOD"
        return Operand.Of(series, period)
    }

    /** The formula written back in one canonical form, for storage and display. */
    fun format(conditions: List<Condition>): String = conditions.joinToString(" and ") { c ->
        "${format(c.left)} ${c.op.text} ${format(c.right)}"
    }

    private fun format(o: Operand): String = when (o) {
        is Operand.Const -> number(o.value)
        is Operand.Of -> {
            val base = if (o.period != null) "${o.series.word}(${o.period})" else o.series.word
            if (o.factor == 1.0) base else "${number(o.factor)} * $base"
        }
    }

    private fun number(v: Double): String =
        if (v == Math.floor(v) && kotlin.math.abs(v) < 1e9) v.toLong().toString() else v.toString()

    /** Bars needed before every condition can be judged. */
    fun minBars(conditions: List<Condition>): Int = conditions.maxOfOrNull { c ->
        maxOf(need(c.left), need(c.right)) + if (c.op == Op.CROSS_ABOVE || c.op == Op.CROSS_BELOW) 1 else 0
    } ?: 1

    private fun need(o: Operand): Int = when (o) {
        is Operand.Const -> 1
        is Operand.Of -> when (o.series) {
            Series.MACD -> 26
            Series.MACD_SIGNAL, Series.MACD_HIST -> 34
            Series.FROM_HIGH, Series.FROM_LOW -> 2
            Series.CHANGE, Series.GAP -> 2
            Series.HIGHEST, Series.LOWEST, Series.VOL_AVG, Series.VOL_RATIO, Series.RETURN, Series.RSI, Series.MFI, Series.ATR, Series.ATR_PCT ->
                (o.period ?: 1) + 1
            else -> o.period ?: 1
        }
    }

    /** Whether every condition holds on bar [i]. */
    fun holds(conditions: List<Condition>, s: ScanInput, i: Int): Boolean =
        conditions.all { holds(it, s, i) }

    fun holds(c: Condition, s: ScanInput, i: Int): Boolean {
        val l = value(c.left, s, i) ?: return false
        val r = value(c.right, s, i) ?: return false
        return when (c.op) {
            Op.GT -> l > r
            Op.LT -> l < r
            Op.GE -> l >= r
            Op.LE -> l <= r
            Op.CROSS_ABOVE, Op.CROSS_BELOW -> {
                if (i < 1) return false
                val pl = value(c.left, s, i - 1) ?: return false
                val pr = value(c.right, s, i - 1) ?: return false
                if (c.op == Op.CROSS_ABOVE) pl <= pr && l > r else pl >= pr && l < r
            }
        }
    }

    fun value(o: Operand, s: ScanInput, i: Int): Double? = when (o) {
        is Operand.Const -> o.value
        is Operand.Of -> s.series(o.series, o.period).getOrNull(i)?.let { it * o.factor }
    }

    /** Computes one series over the whole history; [ScanInput] caches it. */
    internal fun compute(series: Series, period: Int?, s: ScanInput): List<Double?> {
        val c = s.candles
        val n = c.size
        val p = period ?: 1
        fun each(f: (Int) -> Double?): List<Double?> = List(n) { f(it) }
        return when (series) {
            Series.CLOSE -> s.closes
            Series.OPEN -> c.map { it.open }
            Series.HIGH_BAR -> c.map { it.high }
            Series.LOW_BAR -> c.map { it.low }
            Series.VOLUME -> s.volumes
            Series.CHANGE -> each { s.changePercent(it) }
            Series.GAP -> each { i -> if (i < 1 || c[i - 1].close <= 0) null else (c[i].open - c[i - 1].close) / c[i - 1].close * 100 }
            Series.SMA -> Studies.sma(s.closes, p)
            Series.EMA -> Indicators.ema(s.closes, p)
            Series.RSI -> Indicators.rsi(s.closes, p)
            Series.MFI -> Indicators.mfi(c, p)
            Series.MACD -> s.macd.line
            Series.MACD_SIGNAL -> s.macd.signal
            Series.MACD_HIST -> s.macd.histogram
            Series.ATR -> Studies.atr(c, p)
            Series.ATR_PCT -> Studies.atr(c, p).mapIndexed { i, a -> if (a == null || c[i].close <= 0) null else a / c[i].close * 100 }
            Series.VOL_AVG -> each { i -> if (i < p) null else s.averageVolume(i - p, i - 1) }
            Series.VOL_RATIO -> each { i ->
                if (i < p) null else s.averageVolume(i - p, i - 1).takeIf { it > 0 }?.let { c[i].volume / it }
            }
            Series.HIGHEST -> each { i -> if (i < p) null else s.highest(i - p, i - 1) }
            Series.LOWEST -> each { i -> if (i < p) null else s.lowest(i - p, i - 1) }
            Series.RETURN -> each { i -> if (i < p || c[i - p].close <= 0) null else (c[i].close - c[i - p].close) / c[i - p].close * 100 }
            Series.FROM_HIGH -> each { i ->
                val hi = s.highest(maxOf(0, i - YEAR + 1), i)
                if (hi <= 0) null else (c[i].close - hi) / hi * 100
            }
            Series.FROM_LOW -> each { i ->
                val lo = s.lowest(maxOf(0, i - YEAR + 1), i)
                if (lo <= 0) null else (c[i].close - lo) / lo * 100
            }
            Series.BB_UPPER -> Studies.bollinger(s.closes, p).upper
            Series.BB_LOWER -> Studies.bollinger(s.closes, p).lower
            Series.RANGE_PCT -> each { i -> if (c[i].close <= 0) null else (c[i].high - c[i].low) / c[i].close * 100 }
        }
    }

    private const val YEAR = 252

    /** Ready-to-edit examples for the builder. */
    val EXAMPLES: List<Pair<String, String>> = listOf(
        "Oversold in an uptrend" to "rsi(14) < 35 and close > sma(200)",
        "Breakout on volume" to "close crosses above high(20) and volratio(20) > 2",
        "Near the 52-week high" to "from52h > -3 and ret(20) > 5",
        "Golden cross" to "sma(50) crosses above sma(200)",
        "MACD turn" to "macd crosses above signal and rsi(14) < 60",
        "Tight range" to "atrpct(14) < 2 and close > ema(50)",
        "Gap up and held" to "gap > 2 and close > open and volratio(20) > 1.5",
        "Bollinger squeeze break" to "close crosses above bbupper(20) and volratio(20) > 1.5",
    )
}
