package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.desk.deskNumber
import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.ta.ChartStudies
import com.abhinavxt.newsforge.core.ta.Indicators
import com.abhinavxt.newsforge.core.ta.Studies
import com.abhinavxt.newsforge.core.ta.StudyContext
import com.abhinavxt.newsforge.core.ta.Timeframe
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import com.abhinavxt.newsforge.core.ta.Series as TaSeries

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
 * within(5, rsi(14) crosses above 30) and close > 1.1 * ago(close, 20)
 * 40 < rsi(14) < 60 and streak(close > open) >= 3
 * (dayhigh - daylow) / close * 100 > 3 and volume > 2 * avg(volume, 50)
 * ```
 *
 * Conditions join with `and`, `or`, `not` and brackets. The values are the [Series] and
 * company [Fact]s below, which `+ - * /` and brackets combine; `avg(value, n)` is a price
 * value's mean over n sessions. `sector(banks)` and `industry(…)` are conditions of their own. Parsing never throws: a bad formula comes back as a
 * [Parsed.Error] naming what went wrong and where.
 */
object Formula {

    /** A value per bar. [period] is the look-back where the value has one. */
    enum class Series(val word: String, val label: String, val group: ValueGroup, val unit: ScanUnit, val help: String, val defaultPeriod: Int?) {
        CLOSE("close", "Price", ValueGroup.PRICE, ScanUnit.RUPEES, "Closing price; “price” means the same", null),
        OPEN("open", "Opening price", ValueGroup.PRICE, ScanUnit.RUPEES, "Opening price", null),
        HIGH_BAR("dayhigh", "Day's high", ValueGroup.PRICE, ScanUnit.RUPEES, "The bar's high", null),
        LOW_BAR("daylow", "Day's low", ValueGroup.PRICE, ScanUnit.RUPEES, "The bar's low", null),
        VOLUME("volume", "Volume", ValueGroup.PRICE, ScanUnit.NONE, "Shares traded", null),
        CHANGE("change", "Day's change", ValueGroup.PRICE, ScanUnit.PERCENT, "Change from the previous close, %", null),
        GAP("gap", "Opening gap", ValueGroup.PRICE, ScanUnit.PERCENT, "Open against the previous close, %", null),
        SMA("sma", "Moving average", ValueGroup.TREND, ScanUnit.RUPEES, "Simple moving average of closes", 20),
        EMA("ema", "Exponential average", ValueGroup.TREND, ScanUnit.RUPEES, "Exponential moving average of closes", 20),
        RSI("rsi", "RSI", ValueGroup.TREND, ScanUnit.POINTS, "Relative strength index, 0–100", 14),
        MFI("mfi", "Money flow index", ValueGroup.TREND, ScanUnit.POINTS, "Money flow index, 0–100", 14),
        MACD("macd", "MACD", ValueGroup.TREND, ScanUnit.RUPEES, "MACD line (12, 26)", null),
        MACD_SIGNAL("signal", "MACD signal", ValueGroup.TREND, ScanUnit.RUPEES, "MACD signal line (9)", null),
        MACD_HIST("hist", "MACD histogram", ValueGroup.TREND, ScanUnit.RUPEES, "MACD histogram", null),
        ATR("atr", "ATR daily range", ValueGroup.TREND, ScanUnit.RUPEES, "Average true range, in rupees", 14),
        ATR_PCT("atrpct", "ATR as % of price", ValueGroup.TREND, ScanUnit.PERCENT, "Average true range as % of the close", 14),
        VOL_AVG("volavg", "Usual volume", ValueGroup.PRICE, ScanUnit.NONE, "Average volume of the previous n sessions", 20),
        VOL_RATIO("volratio", "Volume against usual", ValueGroup.PRICE, ScanUnit.TIMES, "Volume against the previous n sessions' average", 20),
        HIGHEST("high", "Highest high", ValueGroup.PRICE, ScanUnit.RUPEES, "Highest high of the previous n sessions, today excluded", 20),
        LOWEST("low", "Lowest low", ValueGroup.PRICE, ScanUnit.RUPEES, "Lowest low of the previous n sessions, today excluded", 20),
        RETURN("ret", "Price change", ValueGroup.PRICE, ScanUnit.PERCENT, "Change over the last n sessions, %", 5),
        FROM_HIGH("from52h", "From the 52-week high", ValueGroup.PRICE, ScanUnit.PERCENT, "Distance from the 52-week high, % (0 at the high, negative below)", null),
        FROM_LOW("from52l", "Above the 52-week low", ValueGroup.PRICE, ScanUnit.PERCENT, "Distance above the 52-week low, %", null),
        BB_UPPER("bbupper", "Upper Bollinger band", ValueGroup.TREND, ScanUnit.RUPEES, "Upper Bollinger band (n, 2σ)", 20),
        BB_LOWER("bblower", "Lower Bollinger band", ValueGroup.TREND, ScanUnit.RUPEES, "Lower Bollinger band (n, 2σ)", 20),
        SUPERTREND("supertrend", "Supertrend", ValueGroup.TREND, ScanUnit.RUPEES, "Supertrend line (n, 3 ATRs): under the price in an uptrend, over it in a downtrend", 10),
        ADX("adx", "ADX trend strength", ValueGroup.TREND, ScanUnit.POINTS, "Trend strength, 0–100, whichever way it points; over 25 is a trend", 14),
        TRAIL("trail", "Trailing stop", ValueGroup.TREND, ScanUnit.RUPEES, "Trailing stop: 3 ATRs under the highest price of the last n bars", 22),
        STOCH("stoch", "Stochastic", ValueGroup.TREND, ScanUnit.POINTS, "Stochastic %K, 0–100: where the close sits in the last n bars' range", 14),
        CCI("cci", "CCI", ValueGroup.TREND, ScanUnit.POINTS, "Commodity channel index: distance from the usual price, ±100 is stretched", 20),
        KELT_UPPER("kcupper", "Upper Keltner channel", ValueGroup.TREND, ScanUnit.RUPEES, "Upper Keltner channel (n-bar EMA plus 2 ATRs)", 20),
        KELT_LOWER("kclower", "Lower Keltner channel", ValueGroup.TREND, ScanUnit.RUPEES, "Lower Keltner channel (n-bar EMA less 2 ATRs)", 20),
        /** Its number is a date, so the anchor cannot move once written. */
        AVWAP("avwap", "Average price since a date", ValueGroup.TREND, ScanUnit.RUPEES, "Average price paid since a date, written avwap(20260115)", null),
        RANGE_PCT("rangepct", "Day's range", ValueGroup.PRICE, ScanUnit.PERCENT, "The bar's high–low range as % of the close", null),
        UNUSUAL("unusual", "Unusual move", ValueGroup.PRICE, ScanUnit.TIMES, "Today's change ÷ the average size of the daily change in the n sessions before today; 3 is three times the usual rise, −3 the same fall", 20),
        FROM_SMA("fromsma", "Distance from average", ValueGroup.TREND, ScanUnit.PERCENT, "Close against its n-day simple average, % (negative below)", 50),
        TURNOVER("turnover", "Value traded", ValueGroup.PRICE, ScanUnit.CRORE, "Value traded, ₹ crore, approximate: avg(turnover, 21) > 50", null),
        DELIVERY("delivery", "Delivery share", ValueGroup.PRICE, ScanUnit.PERCENT, "Mean share of traded shares taken home over n sessions, %: delivery(5) > 50", 20),
        VOLATILITY("volatility", "Volatility", ValueGroup.MARKET, ScanUnit.PERCENT, "Yearly volatility from n daily changes, %: volatility(240) < 30", 240),
        BETA("beta", "Beta", ValueGroup.MARKET, ScanUnit.NONE, "Moves against the Nifty's over n sessions: beta(240) < 1", 240),
        CAGR("cagr", "Price growth a year", ValueGroup.GROWTH, ScanUnit.PERCENT, "Price growth a year over 1, 3, 5 or 10 years, %, Screener.in's rounded figure: cagr(5) > 15", 3),
        ;

        companion object {
            /** `price` is read as [CLOSE], and written back as `close`. */
            fun of(word: String): Series? = if (word == "price") CLOSE else entries.firstOrNull { it.word == word }
        }
    }

    /** What is known about the company today. It has no history, so a backtest cannot use it. */
    enum class Fact(val word: String, val label: String, val group: ValueGroup, val unit: ScanUnit, val help: String) {
        PE("pe", "P/E ratio", ValueGroup.VALUATION, ScanUnit.TIMES, "Price to earnings"),
        PB("pb", "Price to book", ValueGroup.VALUATION, ScanUnit.TIMES, "Price to book"),
        ROE("roe", "ROE", ValueGroup.GROWTH, ScanUnit.PERCENT, "Return on equity, %"),
        ROCE("roce", "ROCE", ValueGroup.GROWTH, ScanUnit.PERCENT, "Return on capital employed, %"),
        MARKET_CAP("mcap", "Market value", ValueGroup.VALUATION, ScanUnit.CRORE, "Market value, ₹ crore"),
        YIELD("divyield", "Dividend yield", ValueGroup.VALUATION, ScanUnit.PERCENT, "Dividend yield, %"),
        SALES_GROWTH("salesgrowth", "Sales growth (3 years)", ValueGroup.GROWTH, ScanUnit.PERCENT, "Sales growth a year over 3 years, %"),
        PROFIT_GROWTH("profitgrowth", "Profit growth (3 years)", ValueGroup.GROWTH, ScanUnit.PERCENT, "Profit growth a year over 3 years, %"),
        SALES_YOY("salesyoy", "Quarter's sales against a year ago", ValueGroup.GROWTH, ScanUnit.PERCENT, "Latest quarter's (or half year's) sales against a year earlier, %"),
        PROFIT_YOY("profityoy", "Quarter's profit against a year ago", ValueGroup.GROWTH, ScanUnit.PERCENT, "Latest quarter's (or half year's) profit against a year earlier, %"),
        PROMOTER("promoter", "Promoter holding", ValueGroup.HOLDING, ScanUnit.PERCENT, "Promoters' holding, %"),
        DEBT_EQUITY("debtequity", "Debt to equity", ValueGroup.CASH, ScanUnit.TIMES, "Borrowings against shareholders' money"),
        MARGIN("margin", "Margin of safety", ValueGroup.VALUATION, ScanUnit.PERCENT, "Fair value over the price, % of fair value; higher is cheaper"),
        SECTOR_PE("sectorpe", "Sector P/E", ValueGroup.VALUATION, ScanUnit.TIMES, "Middle P/E of the scanned companies in its sector"),
        INDUSTRY_PE("industrype", "Industry P/E", ValueGroup.VALUATION, ScanUnit.TIMES, "Middle P/E of the scanned companies in its industry"),
        OPERATING_CASH("ocf", "Cash from operations", ValueGroup.CASH, ScanUnit.CRORE, "Cash from operations last year, ₹ crore"),
        FREE_CASH("fcf", "Free cash flow", ValueGroup.CASH, ScanUnit.CRORE, "Free cash flow last year, ₹ crore"),
        CASH_SHARE("cashprofit", "Cash against profit", ValueGroup.CASH, ScanUnit.PERCENT, "Cash from operations against net profit last year, %"),
        OPERATING_MARGIN("opm", "Operating margin", ValueGroup.GROWTH, ScanUnit.PERCENT, "Operating margin last year, %"),
        DEBTOR_DAYS("debtordays", "Debtor days", ValueGroup.CASH, ScanUnit.DAYS, "Days customers take to pay"),
        CASH_CYCLE("cashcycle", "Cash cycle", ValueGroup.CASH, ScanUnit.DAYS, "Days from paying suppliers to being paid"),
        INTEREST_COVER("intcover", "Interest cover", ValueGroup.CASH, ScanUnit.TIMES, "Times profit before interest covers the interest bill"),
        PAYOUT("payout", "Dividend payout", ValueGroup.CASH, ScanUnit.PERCENT, "Share of profit paid as dividends last year, %"),
        AGREE("agree", "Timeframe agreement", ValueGroup.TREND, ScanUnit.POINTS, "How far the 5m, 15m, 1h and daily trends agree, −100 to 100; alerts only"),
        RESULTS_IN("resultsin", "Days to results", ValueGroup.RESULTS_DATES, ScanUnit.DAYS, "Calendar days to the next announced results meeting, 0 on the day: resultsin <= 7"),
        RESULTS_AGO("resultsago", "Days since the results meeting", ValueGroup.RESULTS_DATES, ScanUnit.DAYS, "Calendar days since the last results meeting, 0 on the day. Only meetings this phone has seen announced count, so a new installation knows few"),
        STRENGTH("rs", "Strength rank", ValueGroup.MARKET, ScanUnit.POINTS, "Rank by strength against the Nifty among the stocks scanned, 0–100"),
        LEAD("lead", "Lead over the Nifty", ValueGroup.MARKET, ScanUnit.POINTS, "Lead over the Nifty across 3, 6 and 12 months (those the history covers), % points"),
        ;

        companion object {
            fun of(word: String): Fact? = entries.firstOrNull { it.word == word }
        }
    }

    enum class Op(val text: String) {
        GT(">"), LT("<"), GE(">="), LE("<="), CROSS_ABOVE("crosses above"), CROSS_BELOW("crosses below");
    }

    /** A value: a series (scaled by [factor]), a constant, or maths on values. */
    sealed interface Operand {
        /** [frame] reads the value on weekly or monthly bars, up to the last finished one; [back] reads it that many bars ago. */
        data class Of(val series: Series, val period: Int?, val factor: Double = 1.0, val frame: Timeframe = Timeframe.DAY, val back: Int = 0) : Operand

        /** Bars since [node] last held (0 when it holds now), or with [streak], bars in a row it has held. */
        data class Count(val node: Node, val streak: Boolean, val factor: Double = 1.0) : Operand
        data class Known(val fact: Fact, val factor: Double = 1.0) : Operand
        data class Const(val value: Double) : Operand

        /** Two values joined by + - * or /. A number times a single value is not one: that is its factor. */
        data class Maths(val op: Char, val left: Operand, val right: Operand) : Operand

        /** Mean of [value] over the last [bars] bars, this one included. */
        data class Average(val value: Of, val bars: Int) : Operand

        /** A line of the company's accounts; [n] counts years, or quarters when [quarterly]. */
        data class Line(val line: CompanyLine, val quarterly: Boolean, val function: LineFunction = LineFunction.VALUE, val n: Int = 0, val factor: Double = 1.0) : Operand
    }

    data class Condition(val left: Operand, val op: Op, val right: Operand)

    /** Conditions joined by and, or, not. */
    sealed interface Node {
        data class Test(val condition: Condition) : Node
        data class All(val parts: List<Node>) : Node
        data class Either(val parts: List<Node>) : Node
        data class Not(val part: Node) : Node
        /** Held on any of the last [bars] bars, today included. */
        data class Within(val bars: Int, val part: Node) : Node
        /**
         * The company page's sector (its broad industry, as [Fact.SECTOR_PE] has it) or industry is one of
         * [names], each as [groupName] writes it.
         */
        data class Member(val industry: Boolean, val names: List<String>) : Node {
            val word: String get() = if (industry) "industry" else "sector"
        }
    }

    /** A sector's or industry's name as compared and written: no upper case, no extra spaces. */
    fun groupName(name: String): String = name.lowercase(Locale.ROOT).replace(SPACES, " ").trim()

    // Not \s alone: pages have non-breaking spaces.
    private val SPACES = Regex("[\\s\u00a0]+")

    /** A whole formula: what must hold, and how to order and cut the stocks that pass. */
    data class Query(val root: Node, val sort: Operand? = null, val ascending: Boolean = false, val top: Int? = null) {
        val conditions: List<Condition> get() = leaves(root)

        /** Every value the formula reads, those inside maths, avg(), bars_since() and streak() included. */
        val operands: List<Operand> get() = (conditions.flatMap { listOf(it.left, it.right) } + listOfNotNull(sort)).flatMap(::inside)
        /** [operands] without what "sort by" reads. */
        val conditionOperands: List<Operand> get() = conditions.flatMap { listOf(it.left, it.right) }.flatMap(::inside)
        val members: List<Node.Member> get() = members(root)
        val facts: Set<Fact> get() = operands.filterIsInstance<Operand.Known>().map { it.fact }.toSet()

        /** Whether it reads the accounts, delivery, beta or cagr: known for today only, with no past. */
        val todayOnly: Boolean get() = members.isNotEmpty() || operands.any(::todayOnly)

        /** Whether it reads figures off the company page, other than through a [Fact]. */
        val readsPage: Boolean get() = members.isNotEmpty() || uses(Series.CAGR) || operands.any { it is Operand.Line }

        fun uses(series: Series): Boolean = operands.any { it is Operand.Of && it.series == series }

        private fun inside(o: Operand): List<Operand> = when (o) {
            is Operand.Count -> leaves(o.node).flatMap { inside(it.left) + inside(it.right) }
            is Operand.Maths -> inside(o.left) + inside(o.right)
            is Operand.Average -> listOf(o.value)
            else -> listOf(o)
        }

        private fun leaves(n: Node): List<Condition> = when (n) {
            is Node.Test -> listOf(n.condition)
            is Node.All -> n.parts.flatMap(::leaves)
            is Node.Either -> n.parts.flatMap(::leaves)
            is Node.Not -> leaves(n.part)
            is Node.Within -> leaves(n.part)
            is Node.Member -> emptyList()
        }

        private fun members(n: Node): List<Node.Member> = when (n) {
            is Node.Test -> emptyList()
            is Node.All -> n.parts.flatMap(::members)
            is Node.Either -> n.parts.flatMap(::members)
            is Node.Not -> members(n.part)
            is Node.Within -> members(n.part)
            is Node.Member -> listOf(n)
        }
    }

    sealed interface Parsed {
        data class Ok(val query: Query) : Parsed {
            val conditions: List<Condition> get() = query.conditions
        }
        data class Error(val message: String) : Parsed
    }

    const val MAX_PERIOD = 250

    /** The periods [series] can be written with; none for a value without one, or one whose number is a date. */
    internal fun periods(series: Series): List<Int> = when {
        series.defaultPeriod == null || series == Series.AVWAP -> emptyList()
        series == Series.CAGR -> CAGR_YEARS.toList()
        else -> {
            val min = if (series == Series.VOLATILITY || series == Series.BETA) 2 else 1
            (min..if (series == Series.DELIVERY) MAX_DELIVERY else MAX_PERIOD).toList()
        }
    }

    /** The files hold 22 sessions. */
    private const val MAX_DELIVERY = 20
    private val CAGR_YEARS = setOf(1, 3, 5, 10)

    /** Series with a figure for today and none for earlier bars. */
    internal val TODAY_ONLY = setOf(Series.DELIVERY, Series.BETA, Series.CAGR)

    /** From the meetings announced, not the company page; they move by the day. */
    val DATE_FACTS = setOf(Fact.RESULTS_IN, Fact.RESULTS_AGO)

    private fun todayOnly(o: Operand): Boolean =
        o is Operand.Line || o is Operand.Of && o.series in TODAY_ONLY || o is Operand.Known && o.fact in DATE_FACTS

    /** Brackets, nots and terms in a row; each is a level of recursion here and when the formula is read. */
    private const val MAX_DEPTH = 64

    private class Bad(message: String) : Exception(message)

    private val TOP = Regex("\\s+top\\s+(\\d+)$")
    private val SORT = Regex("\\s+sort\\s+by\\s+(.+?)(?:\\s+(asc|desc))?$")
    private val AND = Regex("\\s+and\\s+|\\s*&&\\s*|\\s*;\\s*")
    private val OR = Regex("\\s+or\\s+|\\s*\\|\\|\\s*")

    fun parse(text: String): Parsed = try {
        var body = text.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
        val top = TOP.find(body)?.also { body = body.removeRange(it.range).trim() }?.groupValues?.get(1)?.toIntOrNull()
        val sort = SORT.find(body)?.also { body = body.removeRange(it.range).trim() }
        val by = sort?.let { m -> operand(m.groupValues[1], 0).let { it as? Operand ?: throw Bad("Sort: $it") } }
        if (by != null && constant(by)) throw Bad("Sort by a value, not a number")
        if (top == 0) throw Bad("“top” needs at least 1")
        Parsed.Ok(Query(node(body, IntArray(1), 0), by, sort?.groupValues?.get(2) == "asc", top))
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

    private fun deeper(depth: Int) {
        if (depth > MAX_DEPTH) throw Bad("This formula is nested too deeply; make it shorter or use fewer brackets")
    }

    private fun node(text: String, seen: IntArray, depth: Int): Node {
        deeper(depth)
        if (text.isBlank()) throw Bad("Write at least one condition, like rsi(14) < 30")
        if (text.count { it == '(' } != text.count { it == ')' }) throw Bad("A bracket is missing its pair")
        split(text, OR).let { parts -> if (parts.size > 1) return Node.Either(parts.map { node(it, seen, depth + 1) }) }
        split(text, AND).let { parts ->
            if (parts.isEmpty()) throw Bad("Write at least one condition, like rsi(14) < 30")
            if (parts.size > 1) return Node.All(parts.map { node(it, seen, depth + 1) })
            if (parts.single() != text) return node(parts.single(), seen, depth + 1)
        }
        if (text.startsWith("not ") || text.startsWith("not(")) return Node.Not(node(text.substring(3).trim(), seen, depth + 1))
        if (text.startsWith("(") && closing(text, 0) == text.lastIndex) return node(text.substring(1, text.lastIndex).trim(), seen, depth + 1)
        if (text.startsWith("within(") && closing(text, 6) == text.lastIndex) {
            val inner = text.substring(7, text.lastIndex)
            val bars = inner.substringBefore(',').trim().toIntOrNull()?.takeIf { it in 1..MAX_PERIOD }
            if (bars == null || ',' !in inner) throw Bad("within() needs a number of bars from 1 to $MAX_PERIOD and a condition, like within(5, rsi(14) > 70)")
            val held = node(inner.substringAfter(',').trim(), seen, depth + 1)
            if (Query(held).todayOnly) throw Bad("Company figures, results dates, delivery, beta and cagr are known for today only, so within() cannot look back at them")
            return Node.Within(bars, held)
        }
        member(text)?.let { return it }
        val n = ++seen[0]
        val parts = conditions(text, depth)
        if (parts is String) throw Bad("Condition $n: $parts")
        val tests = (parts as List<*>).map { Node.Test(it as Condition) }
        return when (tests.size) {
            0 -> throw Bad(
                if (text.last() in "+-*/") "Condition $n: something is missing after ${text.last()} in “$text”"
                else "Condition $n (“$text”) isn't one I can read",
            )
            1 -> tests.single()
            else -> Node.All(tests)
        }
    }

    /** `sector(…)` or `industry(…)` alone, or null. Several names are split by ";", which no name has: commas they do. */
    private fun member(text: String): Node.Member? {
        val open = text.indexOf('(')
        val word = if (open < 0) "" else text.substring(0, open)
        if (word != "sector" && word != "industry" || closing(text, open) != text.lastIndex) return null
        val names = text.substring(open + 1, text.lastIndex).split(';').map(::groupName).filter { it.isNotEmpty() }.distinct()
        if (names.isEmpty()) throw Bad("$word() needs a name, like ${if (word == "sector") "sector(banks)" else "industry(private sector bank)"}")
        // "|" divides the fields a saved scan is stored in.
        if (names.any { '|' in it }) throw Bad("Separate two names with “;”, like $word(a; b)")
        return Node.Member(word == "industry", names)
    }

    /** Whether position [at] of [text] is outside every bracket. */
    private fun outside(text: String, at: Int): Boolean = text.take(at).let { head -> head.count { it == '(' } == head.count { it == ')' } }

    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            if (text[i] == '(') depth++ else if (text[i] == ')' && --depth == 0) return i
        }
        return -1
    }

    private val COMPARE = Regex("crosses above|crosses below|>=|<=|>|<")

    /** The conditions in one clause (two for a range, `20 < rsi(14) < 30`), or a String saying what is wrong. */
    private fun conditions(clause: String, depth: Int): Any {
        val marks = COMPARE.findAll(clause).filter { outside(clause, it.range.first) }.toList()
        if (marks.isEmpty()) return emptyList<Condition>()
        val ops = marks.map { m -> Op.entries.first { it.text == m.value } }
        if (marks.size > 2 || marks.size == 2 && ops.any { it == Op.CROSS_ABOVE || it == Op.CROSS_BELOW }) return "too many comparisons; join them with “and”"
        val edges = listOf(-1) + marks.map { it.range.last } + clause.length
        val sides = (0..marks.size).map { i ->
            val raw = clause.substring(edges[i] + 1, marks.getOrNull(i)?.range?.first ?: clause.length).trim()
            operand(raw, depth + 1).let { it as? Operand ?: return it }
        }
        return ops.mapIndexed { i, op ->
            val (left, right) = sides[i] to sides[i + 1]
            if (constant(left) && constant(right)) return "one side needs a value such as price or rsi(14)"
            if ((op == Op.CROSS_ABOVE || op == Op.CROSS_BELOW)) {
                if (!priced(left) && !priced(right)) return "only a price value can cross"
                if ((inside(left) + inside(right)).any(::todayOnly)) return "company figures, results dates, delivery, beta and cagr are known for today only, so nothing can cross them"
            }
            Condition(left, op, right)
        }
    }

    private val FRAMES = mapOf("weekly" to Timeframe.WEEK, "monthly" to Timeframe.MONTH)
    private val COUNTS = listOf("bars_since", "streak")
    private val SERIES = Regex("^([a-z0-9]+)(?:\\(\\s*(\\d+)\\s*\\))?$")

    private fun constant(o: Operand): Boolean = o is Operand.Const || o is Operand.Maths && constant(o.left) && constant(o.right)

    /** Whether [o] reads a price value, so it has a yesterday to cross from. */
    private fun priced(o: Operand): Boolean =
        o is Operand.Of && o.series !in TODAY_ONLY || o is Operand.Average || o is Operand.Maths && (priced(o.left) || priced(o.right))

    private fun inside(o: Operand): List<Operand> = Query(Node.All(emptyList()), sort = o).operands

    /** Where the last of [ops] outside every bracket joins two values, so that a chain reads from the left. */
    private fun operator(text: String, ops: String): Int? {
        var depth = 0
        for (i in text.lastIndex downTo 0) {
            val c = text[i]
            if (c == ')') depth++ else if (c == '(') depth-- else if (depth == 0 && c in ops && (c == '*' || c == '/' || joins(text, i))) return i
        }
        return null
    }

    /** Whether the + or - at [at] joins two values, rather than signing a number or an exponent (1.0e-4). */
    private fun joins(text: String, at: Int): Boolean {
        if (at >= 2 && text[at - 1] == 'e' && (text[at - 2].isDigit() || text[at - 2] == '.')) return false
        val before = text.substring(0, at).trimEnd().lastOrNull()
        return before != null && before !in "+-*/("
    }

    /** A number times a single value stays that value's factor, the form saved formulas are in. */
    private fun times(a: Operand, b: Operand): Operand {
        val (number, other) = when {
            a is Operand.Const -> a.value to b
            b is Operand.Const -> b.value to a
            else -> return Operand.Maths('*', a, b)
        }
        fun scale(factor: Double) = (factor * number).takeIf { it.isFinite() }
        return when (other) {
            is Operand.Of -> scale(other.factor)?.let { other.copy(factor = it) }
            is Operand.Known -> scale(other.factor)?.let { other.copy(factor = it) }
            is Operand.Count -> scale(other.factor)?.let { other.copy(factor = it) }
            is Operand.Line -> scale(other.factor)?.let { other.copy(factor = it) }
            is Operand.Const -> scale(other.value)?.let { Operand.Const(it) }
            else -> null
        } ?: Operand.Maths('*', a, b)
    }

    /** An operand, or a String saying what is wrong with it. */
    private fun operand(raw: String, depth: Int): Any {
        deeper(depth)
        if (raw.isEmpty()) return "a side is empty"
        // Also "₹699" and "1,699".
        deskNumber(raw)?.let { return Operand.Const(it) }
        if (raw.count { it == '(' } != raw.count { it == ')' }) return "a bracket is missing its pair"
        (operator(raw, "+-") ?: operator(raw, "*/"))?.let { at ->
            val a = raw.substring(0, at).trim()
            val b = raw.substring(at + 1).trim()
            if (b.isEmpty()) return "something is missing after ${raw[at]} in “$raw”"
            if (a.isEmpty()) return "something is missing before ${raw[at]} in “$raw”"
            val left = operand(a, depth + 1).let { it as? Operand ?: return it }
            val right = operand(b, depth + 1).let { it as? Operand ?: return it }
            return if (raw[at] == '*') times(left, right) else Operand.Maths(raw[at], left, right)
        }
        if (raw.startsWith("+")) return "“$raw” needs a value on both sides of +"
        if (raw.startsWith("-")) {
            val rest = raw.substring(1).trim()
            if (rest.isEmpty()) return "“-” needs a value after it"
            val inner = operand(rest, depth + 1).let { it as? Operand ?: return it }
            return if (inner is Operand.Const) Operand.Const(-inner.value) else times(Operand.Const(-1.0), inner)
        }
        if (raw.startsWith("(") && closing(raw, 0) == raw.lastIndex) return operand(raw.substring(1, raw.lastIndex).trim(), depth + 1)
        FRAMES.entries.firstOrNull { raw.startsWith(it.key + "(") && closing(raw, it.key.length) == raw.lastIndex }?.let { (word, frame) ->
            val inner = operand(raw.substring(word.length + 1, raw.length - 1).trim(), depth + 1)
            if (inner is String) return inner
            if (inner is Operand.Maths || inner is Operand.Average) return "$word() can't hold maths or avg(); use it on each value, like $word(dayhigh) - $word(daylow)"
            if (inner is Operand.Of && (inner.series in TODAY_ONLY || inner.series == Series.VOLATILITY)) return "$word() can't hold ${inner.series.word}(), which is worked out on days only"
            if (inner !is Operand.Of || inner.frame != Timeframe.DAY || inner.back > 0 || inner.series == Series.AVWAP) return "$word() needs a price value inside, like $word(rsi(14))"
            return inner.copy(frame = frame)
        }
        if (raw.startsWith("sector(") || raw.startsWith("industry(")) return "${raw.substringBefore('(')}() is a condition of its own, not a value to compare"
        company(raw)?.let { return it }
        if (raw.startsWith("ago(") && closing(raw, 3) == raw.lastIndex) {
            val inner = raw.substring(4, raw.lastIndex)
            val back = inner.substringAfterLast(',', "").trim().toIntOrNull()?.takeIf { it in 1..MAX_PERIOD }
            val value = operand(inner.substringBeforeLast(',').trim(), depth + 1)
            if (value is String) return value
            if (value is Operand.Maths || value is Operand.Average) return "ago() can't hold maths or avg(); use it on each value, like ago(dayhigh, 1) - ago(daylow, 1)"
            if (value is Operand.Line) return "ago() takes the name of a company figure, not another function, like ago(debt, 3)"
            if (value is Operand.Of && value.series in TODAY_ONLY) return "${value.series.word}() is known for today only, so ago() cannot read it back"
            if (back == null || value !is Operand.Of) return "ago() needs a price value and a number of bars up to $MAX_PERIOD, like ago(close, 20)"
            return value.copy(back = value.back + back)
        }
        if (raw.startsWith("avg(") && closing(raw, 3) == raw.lastIndex) {
            val inner = raw.substring(4, raw.lastIndex)
            val bars = inner.substringAfterLast(',', "").trim().toIntOrNull()?.takeIf { it in 1..MAX_PERIOD }
            val value = operand(inner.substringBeforeLast(',').trim(), depth + 1)
            if (value is String) return value
            if (value is Operand.Maths || value is Operand.Average) return "avg() takes one price value, not maths or another avg()"
            if (value is Operand.Known) return "${value.fact.word} is known for today only, so avg() cannot average it; average a price value, like avg(close, 20), or a yearly figure from the accounts, like avg(roce, 5) or avg(sales, 3)"
            if (value is Operand.Line) return "avg() takes the name of a company figure, not another function, like avg(roce, 5)"
            if (value is Operand.Of && value.series in TODAY_ONLY) return "${value.series.word}() is known for today only, so avg() cannot average it"
            if (bars == null || value !is Operand.Of || value.frame != Timeframe.DAY) return "avg() needs a daily price value and a number of sessions up to $MAX_PERIOD, like avg(close, 20)"
            return Operand.Average(value, bars)
        }
        COUNTS.firstOrNull { raw.startsWith("$it(") && closing(raw, it.length) == raw.lastIndex }?.let { word ->
            val held = node(raw.substring(word.length + 1, raw.lastIndex).trim(), IntArray(1), depth + 1)
            if (Query(held).todayOnly) return "company figures, results dates, delivery, beta and cagr are known for today only, so $word() cannot look back at them"
            return Operand.Count(held, streak = word == "streak")
        }
        Fact.of(raw)?.let { return Operand.Known(it) }
        CompanyLine.of(raw)?.let { return line(it, false, LineFunction.VALUE, 0) }
        if (raw == "quarterly") return QUARTERLY_NEEDS
        val m = SERIES.matchEntire(raw) ?: return "“$raw” isn't a value I know"
        val series = Series.of(m.groupValues[1]) ?: return "“${m.groupValues[1]}” isn't a value I know"
        // Digits too many for an Int are still a period, and one to refuse.
        val given = m.groupValues[2].takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: Int.MAX_VALUE }
        if (series == Series.AVWAP) return if (given != null && dateOf(given) != null) Operand.Of(series, given) else "avwap() needs a date, like avwap(20260115)"
        if (given != null && series.defaultPeriod == null) return "${series.word} takes no period"
        val period = given ?: series.defaultPeriod
        if (series == Series.CAGR && period !in CAGR_YEARS) return "cagr() is on the company page for 1, 3, 5 and 10 years only, like cagr(5)"
        if (period != null && period !in periods(series)) return "${series.word}'s period must be ${periods(series).first()}–${periods(series).last()}"
        return Operand.Of(series, period)
    }

    private const val QUARTERLY_NEEDS = "quarterly() takes the name of a company figure, like quarterly(profit) or growth(quarterly(sales), 4)"
    private val LINE_FUNCTIONS = mapOf("growth" to LineFunction.GROWTH, "median" to LineFunction.MEDIAN, "avg" to LineFunction.AVERAGE, "ago" to LineFunction.AGO, "change" to LineFunction.CHANGE)

    /**
     * quarterly(x), or growth(), change(), median(), avg() or ago() of a company figure: the operand, or a String saying
     * what is wrong. Null when [raw] is none of these, avg() and ago() of a price among them.
     */
    private fun company(raw: String): Any? {
        val open = raw.indexOf('(')
        if (open < 0 || closing(raw, open) != raw.lastIndex) return null
        val word = raw.substring(0, open)
        val inner = raw.substring(open + 1, raw.lastIndex).trim()
        if (word == "quarterly") return CompanyLine.of(inner)?.let { line(it, true, LineFunction.VALUE, 0) } ?: QUARTERLY_NEEDS
        val function = LINE_FUNCTIONS[word] ?: return null
        val name = inner.substringBeforeLast(',').trim()
        val quarterly = name.startsWith("quarterly(") && closing(name, 9) == name.lastIndex
        val line = CompanyLine.of(if (quarterly) name.substring(10, name.lastIndex).trim() else name)
        // "change" alone is the day's change, so change(14) is refused as that.
        if (function == LineFunction.CHANGE && ',' !in inner && inner.toIntOrNull() != null) return null
        if (line == null) {
            if (function == LineFunction.AVERAGE || function == LineFunction.AGO) {
                return if (quarterly) QUARTERLY_NEEDS else null
            }
            Fact.of(name)?.let { return "only today's $name is known, so $word() has nothing to work on" }
            val like = if (function == LineFunction.CHANGE) "$word(quarterly(fii), 4)" else "$word(sales, 3)"
            return "$word() takes the name of a company figure, like $like" +
                if (function == LineFunction.GROWTH || function == LineFunction.CHANGE) "; for a price use ret(n)" else ""
        }
        val step = if (quarterly) "quarters" else "years"
        val n = inner.substringAfterLast(',', "").trim().toIntOrNull()?.takeIf { it in 1..MAX_PERIOD }
            ?: return "$word() needs a number of $step, like $word($name, ${if (quarterly) 4 else 3})"
        return line(line, quarterly, function, n)
    }

    /** The operand, or why [line] cannot be used so. */
    private fun line(line: CompanyLine, quarterly: Boolean, function: LineFunction, n: Int): Any {
        if (line.allows(quarterly, function, n)) return Operand.Line(line, quarterly, function, n)
        val word = line.word
        return when {
            line == CompanyLine.ROE -> "roe over years is only the page's own 3, 5 and 10 year averages: avg(roe, 3), avg(roe, 5) or avg(roe, 10)"
            quarterly && !line.hasQuarters -> "the quarterly results have no $word; use it by year"
            !quarterly && line.isHolding -> "$word is known by quarter only here, like ago(quarterly($word), 1)"
            function == LineFunction.GROWTH && !line.isAmount -> {
                val of = if (quarterly) "quarterly($word)" else word
                val unit = if (line.unit == ScanUnit.PERCENT) "a percentage" else "a number of days"
                "growth() is for amounts and $word is $unit; take the difference, like $of - ago($of, 1)"
            }
            function == LineFunction.CHANGE && line.unit != ScanUnit.PERCENT -> {
                val of = if (quarterly) "quarterly($word)" else word
                if (line.isAmount) "change() is a difference in points and $word is an amount; use growth($of, $n)"
                else "change() is for percentages and $word is a number of days; take the difference, like $of - ago($of, $n)"
            }
            else -> "$word cannot be used that way"
        }
    }

    private fun dateOf(number: Int): LocalDate? = try { LocalDate.of(number / 10_000, number / 100 % 100, number % 100) } catch (_: DateTimeException) { null }

    /** The formula written back in one canonical form, for storage and display. */
    fun format(q: Query): String = format(q.root) +
        q.sort?.let { " sort by ${format(it)}" + if (q.ascending) " asc" else "" }.orEmpty() + q.top?.let { " top $it" }.orEmpty()

    fun format(c: Condition): String = "${format(c.left)} ${c.op.text} ${format(c.right)}"

    private fun format(n: Node): String = when (n) {
        is Node.Test -> format(n.condition)
        is Node.All -> n.parts.joinToString(" and ") { if (it is Node.Either) "(${format(it)})" else format(it) }
        is Node.Either -> n.parts.joinToString(" or ") { format(it) }
        is Node.Member -> "${n.word}(${n.names.joinToString("; ")})"
        is Node.Not -> if (n.part is Node.Test || n.part is Node.Within || n.part is Node.Member) "not ${format(n.part)}" else "not (${format(n.part)})"
        is Node.Within -> "within(${n.bars}, ${format(n.part)})"
    }

    fun format(o: Operand): String = when (o) {
        is Operand.Const -> number(o.value)
        is Operand.Of -> {
            val base = if (o.period != null) "${o.series.word}(${o.period})" else o.series.word
            val framed = FRAMES.entries.firstOrNull { it.value == o.frame }?.let { "${it.key}($base)" } ?: base
            scaled(o.factor, if (o.back > 0) "ago($framed, ${o.back})" else framed)
        }
        is Operand.Count -> scaled(o.factor, "${if (o.streak) "streak" else "bars_since"}(${format(o.node)})")
        is Operand.Known -> scaled(o.factor, o.fact.word)
        is Operand.Average -> "avg(${format(o.value)}, ${o.bars})"
        is Operand.Line -> {
            val name = if (o.quarterly) "quarterly(${o.line.word})" else o.line.word
            val function = LINE_FUNCTIONS.entries.firstOrNull { it.value == o.function }?.key
            scaled(o.factor, if (function == null) name else "$function($name, ${o.n})")
        }
        is Operand.Maths -> {
            // On the right, an equal rank needs brackets too: a - (b - c), a / (2 * b).
            fun side(x: Operand, right: Boolean) = format(x).let { if (rank(x) < rank(o) || right && rank(x) == rank(o)) "($it)" else it }
            "${side(o.left, false)} ${o.op} ${side(o.right, true)}"
        }
    }

    /** How tightly the written form of [o] holds together: + and -, then * and /, then a single word. */
    private fun rank(o: Operand): Int = when {
        o is Operand.Maths -> if (o.op == '+' || o.op == '-') 1 else 2
        o is Operand.Of && o.factor != 1.0 || o is Operand.Known && o.factor != 1.0 || o is Operand.Count && o.factor != 1.0 || o is Operand.Line && o.factor != 1.0 -> 2
        else -> 3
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
        is Node.Within -> minBars(n.part)
        is Node.Member -> 1
    }

    private fun need(o: Operand): Int = when (o) {
        is Operand.Of -> o.back + daily(o) * when (o.frame) {
            Timeframe.WEEK -> 5
            Timeframe.MONTH -> 21
            else -> 1
        }
        is Operand.Count -> minBars(o.node)
        is Operand.Maths -> maxOf(need(o.left), need(o.right))
        is Operand.Average -> need(o.value) + o.bars - 1
        is Operand.Known, is Operand.Const, is Operand.Line -> 1
    }

    private fun daily(o: Operand.Of): Int = when (o.series) {
            Series.MACD -> 26
            Series.MACD_SIGNAL, Series.MACD_HIST -> 34
            Series.FROM_HIGH, Series.FROM_LOW -> 2
            Series.CHANGE, Series.GAP -> 2
            Series.HIGHEST, Series.LOWEST, Series.VOL_AVG, Series.VOL_RATIO, Series.RETURN, Series.RSI, Series.MFI, Series.ATR, Series.ATR_PCT ->
                (o.period ?: 1) + 1
            Series.AVWAP, Series.TURNOVER, Series.DELIVERY, Series.BETA, Series.CAGR -> 1
            Series.VOLATILITY -> (o.period ?: 1) + 1
            Series.UNUSUAL -> (o.period ?: 1) + 2
            Series.SUPERTREND, Series.ADX, Series.TRAIL -> (o.period ?: 1) * 2 + 1
            else -> o.period ?: 1
    }

    fun holds(q: Query, s: ScanInput, i: Int): Boolean = judge(q, s, i) == true

    fun judge(q: Query, s: ScanInput, i: Int): Boolean? = holds(q.root, s, i)

    /** Null when a value is unknown, so "not pe > 40" does not pass a company whose P/E is missing. */
    private fun holds(n: Node, s: ScanInput, i: Int): Boolean? = when (n) {
        is Node.Test -> holds(n.condition, s, i)
        is Node.Not -> holds(n.part, s, i)?.not()
        is Node.All -> n.parts.map { holds(it, s, i) }.let { if (false in it) false else if (null in it) null else true }
        is Node.Either -> n.parts.map { holds(it, s, i) }.let { if (true in it) true else if (null in it) null else false }
        is Node.Within -> (i downTo maxOf(minBars(n.part) - 1, i - n.bars + 1)).let { bars ->
            val said = bars.map { holds(n.part, s, it) }
            if (true in said) true else if (said.isEmpty() || said.first() == null || bars.any { hidden(n.part, s, it) }) null else false
        }
        // Today's page on every bar, as a company figure is.
        is Node.Member -> s.group(n.industry)?.let { it in n.names }
    }

    /** Whether [n] is unknown on bar [i] only because a bonus or the like lies in its window. */
    private fun hidden(n: Node, s: ScanInput, i: Int): Boolean =
        s.breaks.isNotEmpty() && holds(n, s, i) == null && holds(n, s.unguarded, i) != null

    /** One part of a formula as it stands on a bar: null when a value it needs is missing. */
    data class Reading(val text: String, val holds: Boolean?, val values: String)

    /** Each part that must hold, with its values, so a reader can see which one kept a stock out. */
    fun explain(q: Query, s: ScanInput, i: Int): List<Reading> = ((q.root as? Node.All)?.parts ?: listOf(q.root)).map { part ->
        val values = Query(part).conditions.flatMap { listOf(it.left, it.right) }.filter { !constant(it) }.distinct()
        val groups = Query(part).members.map { it.industry to it.word }.distinct().map { (industry, word) -> "$word is ${s.group(industry) ?: "not known"}" }
        Reading(format(part), if (i < minBars(part) - 1) null else holds(part, s, i), (groups + values.map { o ->
            val value = value(o, s, i)
            "${format(o)} is ${value?.let { "%,.2f".format(Locale.US, it) } ?: "not known"}" + inside(o).mapNotNull { s.asOf(it) }.distinct().joinToString().let { if (it.isEmpty()) "" else " ($it)" }
        }).joinToString(", "))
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

    /** Null when unknown, which covers dividing by zero and any result too large to be a number. */
    fun value(o: Operand, s: ScanInput, i: Int): Double? = when (o) {
        is Operand.Const -> o.value
        is Operand.Of -> if (s.breaks.isNotEmpty() && crossed(o, s, i)) null else s.series(o.series, o.period, o.frame).getOrNull(i - o.back)?.let { it * o.factor }
        is Operand.Count -> count(o, s, i)?.let { it * o.factor }
        is Operand.Known -> s.fact(o.fact, i)?.let { it * o.factor }
        is Operand.Maths -> value(o.left, s, i)?.let { l -> value(o.right, s, i)?.let { r -> calculate(o.op, l, r) } }
        is Operand.Average -> average(o, s, i)
        is Operand.Line -> s.company(o)?.let { it * o.factor }
    }?.takeIf { it.isFinite() }

    private fun calculate(op: Char, l: Double, r: Double): Double? = when (op) {
        '+' -> l + r
        '-' -> l - r
        '*' -> l * r
        else -> if (r == 0.0) null else l / r
    }

    /** A break anywhere in the window hides it: the mean would mix prices from both sides. */
    private fun average(o: Operand.Average, s: ScanInput, i: Int): Double? {
        val from = i - o.bars + 1
        if (from < 0 || s.breaks.isNotEmpty() && crossed(o.value, s, i, o.bars - 1)) return null
        var sum = 0.0
        for (j in from..i) sum += value(o.value, s, j) ?: return null
        return sum / o.bars
    }

    /** Values that are a price, set beside bar i's whatever bar they are from. */
    private val PRICES = setOf(Series.CLOSE, Series.OPEN, Series.HIGH_BAR, Series.LOW_BAR, Series.HIGHEST, Series.LOWEST)

    /** Those that take only the close of the oldest bar they read, not its range. */
    private val FROM_CLOSE = setOf(Series.CLOSE, Series.CHANGE, Series.GAP, Series.RETURN, Series.FROM_SMA, Series.UNUSUAL)

    /**
     * Whether [o] on bar [i] compares prices from both sides of a break. Averages and oscillators are left as they are.
     * [extra] is how many bars further back an avg() around [o] reads.
     */
    private fun crossed(o: Operand.Of, s: ScanInput, i: Int, extra: Int = 0): Boolean {
        val p = o.period ?: 1
        val reach = when (o.series) {
            Series.CLOSE, Series.OPEN, Series.HIGH_BAR, Series.LOW_BAR -> 0
            Series.CHANGE, Series.GAP -> 1
            Series.RETURN, Series.HIGHEST, Series.LOWEST -> p
            Series.FROM_HIGH, Series.FROM_LOW -> YEAR - 1
            Series.FROM_SMA -> p - 1
            Series.UNUSUAL -> p + 1
            else -> return false
        } + extra
        val at = i - o.back
        if (o.frame == Timeframe.DAY) return s.crosses(at - reach, if (o.series in PRICES) i else at)
        // A weekly or monthly value is that of the last period to have ended, as in [compute].
        val starts = s.starts(o.frame)
        val period = starts.indexOfLast { it <= at } - 1
        if (period < 0) return false
        val oldest = maxOf(period - reach, 0)
        val from = if (o.series in FROM_CLOSE) starts[oldest + 1] - 1 else starts[oldest]
        return s.crosses(from, if (o.series in PRICES) i else starts[period + 1] - 1)
    }

    /** Null when the condition has not held in [MAX_PERIOD] bars, so "bars_since(x) < 5" does not pass a stock where it never did. */
    private fun count(o: Operand.Count, s: ScanInput, i: Int): Int? {
        val oldest = maxOf(minBars(o.node) - 1, i - MAX_PERIOD)
        if (i < oldest) return null
        val now = holds(o.node, s, i)
        if (!o.streak) return (i downTo oldest).firstOrNull { holds(o.node, s, it) == true || hidden(o.node, s, it) }?.takeIf { holds(o.node, s, it) == true }?.let { i - it }
        if (now == null) return null
        val held = (i downTo oldest).takeWhile { holds(o.node, s, it) == true }.size
        // Ended by a bonus, how long it really ran is not known.
        return held.takeUnless { i - held >= oldest && hidden(o.node, s, i - held) }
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

    /** A series worked out only on the bars asked about: a scan reads the newest and a streak's worth, not years. */
    private fun asAsked(n: Int, f: (Int) -> Double?): List<Double?> = object : AbstractList<Double?>() {
        private val known = HashMap<Int, Double?>()
        override val size = n
        override fun get(index: Int) = known.getOrPut(index) { f(index) }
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
            Series.SUPERTREND -> TaSeries.toList(ChartStudies.superTrend(StudyContext(c, intraday = false), p, 3.0).first)
            Series.ADX -> TaSeries.toList(ChartStudies.dmi(StudyContext(c, intraday = false), p, p).third)
            Series.TRAIL -> TaSeries.toList(ChartStudies.trailingStop(StudyContext(c, intraday = false), p))
            Series.STOCH -> TaSeries.toList(ChartStudies.stoch(DoubleArray(n) { c[it].close }, DoubleArray(n) { c[it].high }, DoubleArray(n) { c[it].low }, p))
            Series.CCI -> TaSeries.toList(ChartStudies.cci(StudyContext(c, intraday = false), p))
            Series.KELT_UPPER, Series.KELT_LOWER -> {
                val mid = Indicators.ema(s.closes, p)
                val atr = Studies.atr(c, 10)
                val side = if (series == Series.KELT_UPPER) 2 else -2
                each { i -> mid[i]?.let { m -> atr[i]?.let { m + side * it } } }
            }
            Series.AVWAP -> {
                val from = dateOf(p)?.atStartOfDay(MarketClock.ZONE)?.toInstant()?.toEpochMilli()
                // Bars that start after the date would silently begin the average late.
                if (from == null || c.isEmpty() || c.first().openTimeMillis > from + ANCHOR_SLACK_MS) return List(n) { null }
                var money = 0.0
                var shares = 0.0
                c.map { bar ->
                    if (bar.openTimeMillis >= from) { money += bar.typicalPrice * bar.volume; shares += bar.volume }
                    if (shares > 0) money / shares else null
                }
            }
            Series.RANGE_PCT -> each { i -> if (c[i].close <= 0) null else (c[i].high - c[i].low) / c[i].close * 100 }
            Series.UNUSUAL -> each { i ->
                val today = s.changePercent(i)
                if (i <= p || today == null) return@each null
                val before = (i - p until i).mapNotNull { s.changePercent(it)?.let(::abs) }
                // A stock that has not moved has no usual move to be measured against.
                before.average().takeIf { before.size == p && it > 0 }?.let { today / it }
            }
            Series.FROM_SMA -> Studies.sma(s.closes, p).mapIndexed { i, a -> if (a == null || a <= 0) null else (c[i].close - a) / a * 100 }
            Series.TURNOVER -> c.map(PriceMeasures::turnover)
            Series.VOLATILITY -> asAsked(n) { s.volatility(it, p) }
            // Today's figure on every bar, as a company fact is.
            Series.DELIVERY -> s.delivery(p)?.percent.let { v -> each { v } }
            Series.BETA -> s.beta(p).let { v -> each { v } }
            Series.CAGR -> s.cagr(p).let { v -> each { v } }
        }
    }

    private const val YEAR = 252

    /** A long weekend between the date written and the first bar is not a gap in the history. */
    private const val ANCHOR_SLACK_MS = 4L * 24 * 60 * 60 * 1000

    /** A company word for the builder's help: what it is and a condition using it. */
    data class Word(val word: String, val help: String, val example: String)

    private fun word(line: CompanyLine, example: String) = Word(line.word, line.help, example)

    val COMPANY_HELP: List<Pair<String, List<Word>>> = listOf(
        "Accounts, newest full year, ₹ crore" to listOf(
            word(CompanyLine.SALES, "sales > 1000"),
            word(CompanyLine.OPERATING_PROFIT, "opprofit > 500"),
            word(CompanyLine.OTHER_INCOME, "otherincome < 0.2 * pbt"),
            word(CompanyLine.INTEREST, "pbt > 3 * interest"),
            word(CompanyLine.DEPRECIATION, "depreciation < 0.1 * sales"),
            word(CompanyLine.PBT, "pbt > 100"),
            word(CompanyLine.PROFIT, "mcap < 15 * profit"),
            word(CompanyLine.EPS, "eps > 20"),
            word(CompanyLine.DEBT, "debt < 0.5 * networth"),
            word(CompanyLine.NET_WORTH, "networth > 500"),
            word(CompanyLine.ASSETS, "sales > assets"),
            word(CompanyLine.FIXED_ASSETS, "sales > 2 * fixedassets"),
            word(CompanyLine.CWIP, "cwip > 0.2 * fixedassets"),
            word(CompanyLine.INVESTMENTS, "investments > debt"),
            word(CompanyLine.WORKING_DAYS, "workingdays < 60"),
        ),
        "Over full years; also roce, opm, ocf, fcf, payout, debtordays, cashcycle" to listOf(
            Word("growth(x, n)", "Compounded growth a year, %, of an amount. Worked out from reported yearly figures, so growth(profit, 3) can differ from Screener.in's profitgrowth", "growth(sales, 10) > 10"),
            Word("avg(x, n)", "Mean of n years; avg(roe, 3), 5 or 10 are the page's own", "avg(roce, 7) > 20"),
            Word("median(x, n)", "Middle of n years", "median(roce, 10) > 15"),
            Word("ago(x, n)", "The figure n years earlier", "debt < ago(debt, 3)"),
            Word("change(x, n)", "Difference in points from n years earlier, for percentages", "change(roce, 3) > 5"),
        ),
        "By quarter" to listOf(
            Word("quarterly(x)", "The newest quarter; the functions above then count quarters", "growth(quarterly(sales), 4) > 15"),
            Word("quarterly(fii)", "Also promoter and dii: holding, %", "quarterly(fii) > ago(quarterly(fii), 1)"),
            Word("change(quarterly(x), n)", "Difference in points from n quarters earlier; 4 is a year", "change(quarterly(promoter), 4) > 0"),
        ),
        "Sector and industry, as the company pages name them" to listOf(
            Word("sector(name)", "The company is in this sector; several names, split by “;”, mean any of them", "sector(banks) and pb < 1.5 and roe > 12"),
            Word("industry(name)", "The narrower group within a sector", "industry(private sector bank; public sector bank)"),
        ),
    )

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
        "Oversold this week, turning" to "within(5, rsi(14) < 30) and close > ago(close, 1)",
        "Four up days" to "streak(close > ago(close, 1)) >= 4 and rsi(14) < 70",
        "Banks, not dear" to "sector(banks) and pb < 1.5 and roe > 12",
        "Cheaper than its sector" to "pe < 0.8 * sectorpe and roe > 15 and fcf > 0",
        "Bollinger squeeze break" to "close crosses above bbupper(20) and volratio(20) > 1.5",
        "Results within a week" to "resultsin <= 7",
        "FII holding up in a year" to "change(quarterly(fii), 4) > 1",
    )
}
