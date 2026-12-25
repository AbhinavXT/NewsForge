package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.ta.Indicators
import com.abhinavxt.newsforge.core.ta.Studies
import com.abhinavxt.newsforge.core.ta.Timeframe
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
 * (rsi(2) < 10 or close < bblower(20)) and not pe > 40 sort by rs top 10
 * weekly(rsi(14)) > 55
 * ```
 *
 * Conditions join with `and`, `or`, `not` and brackets. The values are the [Series] and
 * company [Fact]s below; a number may scale a value (`2 * atr(14)`). Parsing never throws: a bad formula comes back as a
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

    /** What is known about the company today. It has no history, so a backtest cannot use it. */
    enum class Fact(val word: String, val help: String) {
        PE("pe", "Price to earnings"),
        PB("pb", "Price to book"),
        ROE("roe", "Return on equity, %"),
        ROCE("roce", "Return on capital employed, %"),
        MARKET_CAP("mcap", "Market value, ₹ crore"),
        YIELD("divyield", "Dividend yield, %"),
        SALES_GROWTH("salesgrowth", "Sales growth a year over 3 years, %"),
        PROFIT_GROWTH("profitgrowth", "Profit growth a year over 3 years, %"),
        SALES_YOY("salesyoy", "Latest quarter's sales against a year earlier, %"),
        PROFIT_YOY("profityoy", "Latest quarter's profit against a year earlier, %"),
        PROMOTER("promoter", "Promoters' holding, %"),
        DEBT_EQUITY("debtequity", "Borrowings against shareholders' money"),
        MARGIN("margin", "Fair value over the price, % of fair value; higher is cheaper"),
        STRENGTH("rs", "Rank by strength against the Nifty among the stocks scanned, 0–100"),
        LEAD("lead", "Lead over the Nifty across 3, 6 and 12 months, % points"),
        ;

        companion object {
            fun of(word: String): Fact? = entries.firstOrNull { it.word == word }
        }
    }

    enum class Op(val text: String) {
        GT(">"), LT("<"), GE(">="), LE("<="), CROSS_ABOVE("crosses above"), CROSS_BELOW("crosses below");
    }

    /** A value: a series (scaled by [factor]) or a constant. */
    sealed interface Operand {
        /** [frame] reads the value on weekly or monthly bars, up to the last finished one. */
        data class Of(val series: Series, val period: Int?, val factor: Double = 1.0, val frame: Timeframe = Timeframe.DAY) : Operand
        data class Known(val fact: Fact, val factor: Double = 1.0) : Operand
        data class Const(val value: Double) : Operand
    }

    data class Condition(val left: Operand, val op: Op, val right: Operand)

    /** Conditions joined by and, or, not. */
    sealed interface Node {
        data class Test(val condition: Condition) : Node
        data class All(val parts: List<Node>) : Node
        data class Either(val parts: List<Node>) : Node
        data class Not(val part: Node) : Node
    }

    /** A whole formula: what must hold, and how to order and cut the stocks that pass. */
    data class Query(val root: Node, val sort: Operand? = null, val ascending: Boolean = false, val top: Int? = null) {
        val conditions: List<Condition> get() = leaves(root)
        val facts: Set<Fact> get() = (conditions.flatMap { listOf(it.left, it.right) } + listOfNotNull(sort)).filterIsInstance<Operand.Known>().map { it.fact }.toSet()

        private fun leaves(n: Node): List<Condition> = when (n) {
            is Node.Test -> listOf(n.condition)
            is Node.All -> n.parts.flatMap(::leaves)
            is Node.Either -> n.parts.flatMap(::leaves)
            is Node.Not -> leaves(n.part)
        }
    }

    sealed interface Parsed {
        data class Ok(val query: Query) : Parsed {
            val conditions: List<Condition> get() = query.conditions
        }
        data class Error(val message: String) : Parsed
    }

    const val MAX_PERIOD = 250

    private class Bad(message: String) : Exception(message)

    private val TOP = Regex("\\s+top\\s+(\\d+)$")
    private val SORT = Regex("\\s+sort\\s+by\\s+(.+?)(?:\\s+(asc|desc))?$")
    private val AND = Regex("\\s+and\\s+|\\s*&&\\s*|\\s*;\\s*")
    private val OR = Regex("\\s+or\\s+|\\s*\\|\\|\\s*")

    fun parse(text: String): Parsed = try {
        var body = text.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
        val top = TOP.find(body)?.also { body = body.removeRange(it.range).trim() }?.groupValues?.get(1)?.toIntOrNull()
        val sort = SORT.find(body)?.also { body = body.removeRange(it.range).trim() }
        val by = sort?.let { m -> operand(m.groupValues[1]).let { it as? Operand ?: throw Bad("Sort: $it") } }
        if (by is Operand.Const) throw Bad("Sort by a value, not a number")
        if (top == 0) throw Bad("“top” needs at least 1")
        Parsed.Ok(Query(node(body, IntArray(1)), by, sort?.groupValues?.get(2) == "asc", top))
    } catch (e: Bad) {
        Parsed.Error(e.message.orEmpty())
    }

    /** [text] cut at [mark], ignoring marks inside brackets. */
    private fun split(text: String, mark: Regex): List<String> {
        val out = ArrayList<String>()
        var from = 0
        for (m in mark.findAll(text)) {
            val before = text.substring(0, m.range.first)
            if (before.count { it == '(' } != before.count { it == ')' }) continue
            out += text.substring(from, m.range.first)
            from = m.range.last + 1
        }
        return (out + text.substring(from)).map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun node(text: String, seen: IntArray): Node {
        if (text.isBlank()) throw Bad("Write at least one condition, like rsi(14) < 30")
        if (text.count { it == '(' } != text.count { it == ')' }) throw Bad("A bracket is missing its pair")
        split(text, OR).let { parts -> if (parts.size > 1) return Node.Either(parts.map { node(it, seen) }) }
        split(text, AND).let { parts ->
            if (parts.isEmpty()) throw Bad("Write at least one condition, like rsi(14) < 30")
            if (parts.size > 1) return Node.All(parts.map { node(it, seen) })
            if (parts.single() != text) return node(parts.single(), seen)
        }
        if (text.startsWith("not ") || text.startsWith("not(")) return Node.Not(node(text.substring(3).trim(), seen))
        if (text.startsWith("(") && closing(text, 0) == text.lastIndex) return node(text.substring(1, text.lastIndex).trim(), seen)
        val n = ++seen[0]
        val c = condition(text) ?: throw Bad("Condition $n (“$text”) isn't one I can read")
        if (c is String) throw Bad("Condition $n: $c")
        return Node.Test(c as Condition)
    }

    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            if (text[i] == '(') depth++ else if (text[i] == ')' && --depth == 0) return i
        }
        return -1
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
            if ((op == Op.CROSS_ABOVE || op == Op.CROSS_BELOW) && left !is Operand.Of && right !is Operand.Of) return "only a price value can cross"
            return Condition(left, op, right)
        }
        return null
    }

    private val FRAMES = mapOf("weekly" to Timeframe.WEEK, "monthly" to Timeframe.MONTH)
    private val SERIES = Regex("^([a-z0-9]+)(?:\\(\\s*(\\d+)\\s*\\))?$")

    /** An operand, or a String saying what is wrong with it. */
    private fun operand(raw: String): Any {
        if (raw.isEmpty()) return "a side is empty"
        raw.toDoubleOrNull()?.let { return Operand.Const(it) }
        // "2 * atr(14)" or "atr(14) * 2"
        val star = raw.indices.firstOrNull { i -> raw[i] == '*' && raw.take(i).count { it == '(' } == raw.take(i).count { it == ')' } } ?: -1
        if (star >= 0) {
            val a = raw.substring(0, star).trim()
            val b = raw.substring(star + 1).trim()
            val (num, rest) = a.toDoubleOrNull()?.let { it to b } ?: (b.toDoubleOrNull() ?: return "“$raw” needs a number on one side of *") to a
            val inner = operand(rest)
            return when (inner) {
                is Operand.Of -> inner.copy(factor = inner.factor * num)
                is Operand.Known -> inner.copy(factor = inner.factor * num)
                is String -> inner
                else -> "“$raw” multiplies two numbers"
            }
        }
        FRAMES.entries.firstOrNull { raw.startsWith(it.key + "(") && raw.endsWith(")") }?.let { (word, frame) ->
            val inner = operand(raw.substring(word.length + 1, raw.length - 1).trim())
            if (inner is String) return inner
            if (inner !is Operand.Of || inner.frame != Timeframe.DAY) return "$word() needs a price value inside, like $word(rsi(14))"
            return inner.copy(frame = frame)
        }
        Fact.of(raw)?.let { return Operand.Known(it) }
        val m = SERIES.matchEntire(raw) ?: return "“$raw” isn't a value I know"
        val series = Series.of(m.groupValues[1]) ?: return "“${m.groupValues[1]}” isn't a value I know"
        val given = m.groupValues[2].toIntOrNull()
        if (given != null && series.defaultPeriod == null) return "${series.word} takes no period"
        val period = given ?: series.defaultPeriod
        if (period != null && (period < 1 || period > MAX_PERIOD)) return "${series.word}'s period must be 1–$MAX_PERIOD"
        return Operand.Of(series, period)
    }

    /** The formula written back in one canonical form, for storage and display. */
    fun format(q: Query): String = format(q.root) +
        q.sort?.let { " sort by ${format(it)}" + if (q.ascending) " asc" else "" }.orEmpty() + q.top?.let { " top $it" }.orEmpty()

    fun format(c: Condition): String = "${format(c.left)} ${c.op.text} ${format(c.right)}"

    private fun format(n: Node): String = when (n) {
        is Node.Test -> format(n.condition)
        is Node.All -> n.parts.joinToString(" and ") { if (it is Node.Either) "(${format(it)})" else format(it) }
        is Node.Either -> n.parts.joinToString(" or ") { format(it) }
        is Node.Not -> if (n.part is Node.Test) "not ${format(n.part)}" else "not (${format(n.part)})"
    }

    fun format(o: Operand): String = when (o) {
        is Operand.Const -> number(o.value)
        is Operand.Of -> {
            val base = if (o.period != null) "${o.series.word}(${o.period})" else o.series.word
            scaled(o.factor, FRAMES.entries.firstOrNull { it.value == o.frame }?.let { "${it.key}($base)" } ?: base)
        }
        is Operand.Known -> scaled(o.factor, o.fact.word)
    }

    private fun scaled(factor: Double, base: String) = if (factor == 1.0) base else "${number(factor)} * $base"

    private fun number(v: Double): String =
        if (v == Math.floor(v) && kotlin.math.abs(v) < 1e9) v.toLong().toString() else v.toString()

    /** Bars needed before the formula can be judged; of two alternatives, the sooner. */
    fun minBars(n: Node): Int = when (n) {
        is Node.Test -> n.condition.let { c -> maxOf(need(c.left), need(c.right)) + if (c.op == Op.CROSS_ABOVE || c.op == Op.CROSS_BELOW) 1 else 0 }
        is Node.All -> n.parts.maxOf(::minBars)
        is Node.Either -> n.parts.minOf(::minBars)
        is Node.Not -> minBars(n.part)
    }

    private fun need(o: Operand): Int = if (o is Operand.Of) daily(o) * when (o.frame) { Timeframe.WEEK -> 5; Timeframe.MONTH -> 21; else -> 1 } else 1

    private fun daily(o: Operand.Of): Int = when (o.series) {
            Series.MACD -> 26
            Series.MACD_SIGNAL, Series.MACD_HIST -> 34
            Series.FROM_HIGH, Series.FROM_LOW -> 2
            Series.CHANGE, Series.GAP -> 2
            Series.HIGHEST, Series.LOWEST, Series.VOL_AVG, Series.VOL_RATIO, Series.RETURN, Series.RSI, Series.MFI, Series.ATR, Series.ATR_PCT ->
                (o.period ?: 1) + 1
            else -> o.period ?: 1
    }

    fun holds(q: Query, s: ScanInput, i: Int): Boolean = holds(q.root, s, i) == true

    /** Null when a value is unknown, so "not pe > 40" does not pass a company whose P/E is missing. */
    private fun holds(n: Node, s: ScanInput, i: Int): Boolean? = when (n) {
        is Node.Test -> holds(n.condition, s, i)
        is Node.Not -> holds(n.part, s, i)?.not()
        is Node.All -> n.parts.map { holds(it, s, i) }.let { if (false in it) false else if (null in it) null else true }
        is Node.Either -> n.parts.map { holds(it, s, i) }.let { if (true in it) true else if (null in it) null else false }
    }

    private fun holds(c: Condition, s: ScanInput, i: Int): Boolean? {
        val l = value(c.left, s, i) ?: return null
        val r = value(c.right, s, i) ?: return null
        return when (c.op) {
            Op.GT -> l > r
            Op.LT -> l < r
            Op.GE -> l >= r
            Op.LE -> l <= r
            Op.CROSS_ABOVE, Op.CROSS_BELOW -> {
                if (i < 1) return null
                val pl = value(c.left, s, i - 1) ?: return null
                val pr = value(c.right, s, i - 1) ?: return null
                if (c.op == Op.CROSS_ABOVE) pl <= pr && l > r else pl >= pr && l < r
            }
        }
    }

    fun value(o: Operand, s: ScanInput, i: Int): Double? = when (o) {
        is Operand.Const -> o.value
        is Operand.Of -> s.series(o.series, o.period, o.frame).getOrNull(i)?.let { it * o.factor }
        is Operand.Known -> s.facts[o.fact]?.let { it * o.factor }
    }

    /** [series] on weekly or monthly bars, laid over the days: each day reads the last period that had already ended. */
    internal fun compute(series: Series, period: Int?, frame: Timeframe, s: ScanInput): List<Double?> {
        val bars = ChartBars.resample(s.candles, frame)
        val values = compute(series, period, ScanInput(bars))
        var at = -1
        return s.candles.map { day ->
            if (at + 1 < bars.size && bars[at + 1].openTimeMillis <= day.openTimeMillis) at++
            values.getOrNull(at - 1)
        }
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
        "Weekly trend, daily dip" to "weekly(rsi(14)) > 55 and rsi(14) < 40",
        "Quality, not dear" to "roe > 18 and debtequity < 0.5 and pe < 30 sort by rs top 10",
        "Cheap and rising" to "margin > 0 and rs > 70 and close > sma(50)",
        "Either kind of dip" to "close > sma(200) and (rsi(2) < 10 or close < bblower(20))",
        "Bollinger squeeze break" to "close crosses above bbupper(20) and volratio(20) > 1.5",
    )
}
