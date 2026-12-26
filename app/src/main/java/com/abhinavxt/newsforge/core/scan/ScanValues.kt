package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.scan.Formula.Fact
import com.abhinavxt.newsforge.core.scan.Formula.Operand
import com.abhinavxt.newsforge.core.scan.Formula.Series
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.util.Locale

/** What a value is measured in; [suffix] goes after a number field. */
enum class ScanUnit(val suffix: String) {
    RUPEES("₹"), CRORE("₹ crore"), PERCENT("%"), TIMES("times"), DAYS("days"), POINTS("points"), NONE(""),
    ;

    /** [number] as it reads in a sentence. A score in points is said bare. */
    fun said(number: String): String {
        val minus = if (number.startsWith("-")) "-" else ""
        val digits = number.removePrefix("-")
        return when (this) {
            RUPEES -> "$minus₹$digits"
            CRORE -> "$minus₹$digits crore"
            PERCENT -> "$number%"
            TIMES -> "$number ${if (digits == "1") "time" else "times"}"
            DAYS -> "$number ${if (digits == "1") "day" else "days"}"
            POINTS, NONE -> number
        }
    }
}

/** The headings of the value picker, in the order shown. */
enum class ValueGroup(val title: String) {
    PRICE("Price and volume"),
    TREND("Trend and momentum"),
    MARKET("Against the market"),
    VALUATION("Valuation"),
    GROWTH("Growth and returns"),
    ACCOUNTS("Accounts"),
    CASH("Cash and debt"),
    HOLDING("Shareholding"),
    RESULTS_DATES("Results dates"),
}

/** What a figure, or a count, steps in. */
enum class ValueStep(val word: String) { DAY("day"), WEEK("week"), MONTH("month"), YEAR("year"), QUARTER("quarter") }

/**
 * One answer to "which figure". [counts] is empty when there is no number to pick, and
 * [countStep] is what it counts: days for a price value even on weekly bars, as ago() does.
 */
data class ValueVariant(
    val step: ValueStep,
    val function: LineFunction,
    val unit: ScanUnit,
    val countStep: ValueStep = step,
    val defaultCount: Int? = null,
    val counts: List<Int> = emptyList(),
)

/**
 * One word of the formula language as a reader picks it. [variants] starts with the plain
 * figure; [periods] is the look-back inside the value, as in rsi(14), and empty without one.
 */
class ScanValue internal constructor(
    val word: String,
    val label: String,
    val group: ValueGroup,
    val unit: ScanUnit,
    val help: String,
    val series: Series?,
    val fact: Fact?,
    val line: CompanyLine?,
    val variants: List<ValueVariant>,
) {
    val periods: List<Int> = series?.let(Formula::periods).orEmpty()
    val defaultPeriod: Int? = series?.defaultPeriod.takeIf { periods.isNotEmpty() }

    /** A count or period outside what is offered, from a saved scan, is kept as it is. */
    fun operand(variant: ValueVariant = variants.first(), count: Int? = variant.defaultCount, period: Int? = defaultPeriod): Operand {
        if (series != null) {
            val frame = when (variant.step) {
                ValueStep.WEEK -> Timeframe.WEEK
                ValueStep.MONTH -> Timeframe.MONTH
                else -> Timeframe.DAY
            }
            val of = Operand.Of(series, period, frame = frame)
            return when (variant.function) {
                LineFunction.AGO -> of.copy(back = count!!)
                LineFunction.AVERAGE -> Operand.Average(of, count!!)
                else -> of
            }
        }
        // The plain word reads as the company fact wherever there is one.
        if (fact != null && variant.function == LineFunction.VALUE && variant.step != ValueStep.QUARTER) return Operand.Known(fact)
        return Operand.Line(line!!, variant.step == ValueStep.QUARTER, variant.function, count ?: 0)
    }
}

/** A value with a figure chosen: what a tap or a search result stands for. */
data class ValueChoice(val value: ScanValue, val variant: ValueVariant, val count: Int? = variant.defaultCount, val period: Int? = value.defaultPeriod) {
    val operand: Operand get() = value.operand(variant, count, period)
    val name: String get() = ScanValues.name(operand)
}

/** Every value a scan can be built from by tapping. */
object ScanValues {

    /** Words that can only be typed: avwap needs a date, and agree works in alerts alone. */
    val TEXT_ONLY = setOf(Series.AVWAP.word, Fact.AGREE.word)

    /** How far back the company page goes, so what is worth offering; the parser takes more. */
    private const val YEARS_SHOWN = 12
    private const val QUARTERS_SHOWN = 13

    val all: List<ScanValue> = (Series.entries.map { it.word } + Fact.entries.map { it.word } + CompanyLine.entries.map { it.word })
        .distinct().filter { it !in TEXT_ONLY }.map(::value).sortedBy { it.group }

    fun of(word: String): ScanValue? = all.firstOrNull { it.word == word }

    /**
     * The pick that stands for [o], its "times" aside, so that editing opens on it. Null when the picker
     * cannot show it: maths, a count of days, a number, or a word that can only be typed.
     */
    fun choice(o: Operand): ValueChoice? {
        val plain = ScanDraft.Side(o).value
        val choice = when (plain) {
            is Operand.Of -> {
                val step = when (plain.frame) {
                    Timeframe.WEEK -> ValueStep.WEEK
                    Timeframe.MONTH -> ValueStep.MONTH
                    else -> ValueStep.DAY
                }
                val function = if (plain.back > 0) LineFunction.AGO else LineFunction.VALUE
                pick(plain.series.word, function, step, plain.back.takeIf { it > 0 }, plain.period)
            }
            is Operand.Average -> pick(plain.value.series.word, LineFunction.AVERAGE, ValueStep.DAY, plain.bars, plain.value.period)
            is Operand.Known -> pick(plain.fact.word, LineFunction.VALUE, null, null, null)
            is Operand.Line -> {
                val step = if (plain.quarterly) ValueStep.QUARTER else ValueStep.YEAR
                pick(plain.line.word, plain.function, step, plain.n.takeIf { plain.function != LineFunction.VALUE }, null)
            }
            else -> null
        }
        return choice?.takeIf { it.operand == plain }
    }

    /** A null [step] is the plain figure, whatever it steps in. */
    private fun pick(word: String, function: LineFunction, step: ValueStep?, count: Int?, period: Int?): ValueChoice? {
        val value = of(word) ?: return null
        val variant = value.variants.firstOrNull { it.function == function && (if (step == null) it.step != ValueStep.QUARTER else it.step == step) }
        return variant?.let { ValueChoice(value, it, count, period) }
    }

    private fun value(word: String): ScanValue {
        val series = Series.entries.firstOrNull { it.word == word }
        val fact = Fact.of(word)
        val line = CompanyLine.of(word)
        return when {
            series != null -> ScanValue(word, series.label, series.group, series.unit, series.help, series, null, null, variants(series))
            fact != null -> ScanValue(word, fact.label, fact.group, fact.unit, fact.help, null, fact, line, variants(fact, line))
            else -> line!!.let { ScanValue(word, it.label, it.group, it.unit, it.help, null, null, it, variants(null, it)) }
        }
    }

    private fun variants(series: Series): List<ValueVariant> {
        val now = ValueVariant(ValueStep.DAY, LineFunction.VALUE, series.unit)
        if (series in Formula.TODAY_ONLY) return listOf(now)
        val bars = (1..Formula.MAX_PERIOD).toList()
        // weekly() and monthly() refuse volatility, and avg() takes daily values only.
        val steps = if (series == Series.VOLATILITY) listOf(ValueStep.DAY) else listOf(ValueStep.DAY, ValueStep.WEEK, ValueStep.MONTH)
        return steps.flatMap { step ->
            listOfNotNull(
                now.copy(step = step, countStep = step),
                ValueVariant(step, LineFunction.AGO, series.unit, ValueStep.DAY, 1, bars),
                ValueVariant(step, LineFunction.AVERAGE, series.unit, ValueStep.DAY, 20, bars).takeIf { step == ValueStep.DAY },
            )
        }
    }

    private fun variants(fact: Fact?, line: CompanyLine?): List<ValueVariant> {
        val plain = fact?.let {
            ValueVariant(if (line == null || line.isHolding) ValueStep.DAY else ValueStep.YEAR, LineFunction.VALUE, it.unit)
        }
        if (line == null) return listOf(plain!!)
        val accounts = listOf(ValueStep.YEAR, ValueStep.QUARTER).flatMap { step ->
            val quarterly = step == ValueStep.QUARTER
            val shown = if (quarterly) QUARTERS_SHOWN else YEARS_SHOWN
            listOf(LineFunction.VALUE, LineFunction.AGO, LineFunction.AVERAGE, LineFunction.MEDIAN, LineFunction.GROWTH, LineFunction.CHANGE).mapNotNull { function ->
                val unit = when (function) {
                    LineFunction.GROWTH -> ScanUnit.PERCENT
                    LineFunction.CHANGE -> ScanUnit.POINTS
                    else -> line.unit
                }
                if (function == LineFunction.VALUE) {
                    return@mapNotNull ValueVariant(step, function, unit).takeIf { line.allows(quarterly, function) && (quarterly || plain == null) }
                }
                // Looking back n steps needs one more column than a mean of n.
                val most = if (function == LineFunction.AVERAGE || function == LineFunction.MEDIAN) shown else shown - 1
                val counts = (1..most).filter { line.allows(quarterly, function, it) }
                val usual = when (function) {
                    LineFunction.AGO -> 1
                    LineFunction.GROWTH -> if (quarterly) 4 else 3
                    LineFunction.CHANGE -> if (quarterly) 4 else 1
                    else -> 5
                }
                if (counts.isEmpty()) null else ValueVariant(step, function, unit, step, if (usual in counts) usual else counts.first(), counts)
            }
        }
        return listOfNotNull(plain) + accounts
    }

    /** What [o] is called; maths is its own formula text. */
    fun name(o: Operand): String = when (o) {
        is Operand.Const, is Operand.Maths -> Formula.format(o)
        is Operand.Of -> times(o.factor, of(o))
        is Operand.Known -> times(o.factor, o.fact.label)
        is Operand.Count -> {
            val held = Formula.format(Formula.Query(o.node))
            times(o.factor, if (o.streak) "Days in a row of $held" else "Days since $held")
        }
        is Operand.Average -> "Average ${lower(name(o.value))} over ${counted(o.bars, ValueStep.DAY)}"
        is Operand.Line -> times(o.factor, account(o))
    }

    private fun times(factor: Double, name: String) =
        if (factor == 1.0) name else "${Formula.format(Operand.Const(factor))} × $name"

    private fun counted(n: Int, step: ValueStep) = "$n ${step.word}" + if (n == 1) "" else "s"

    private fun of(o: Operand.Of): String {
        val frame = when (o.frame) {
            Timeframe.WEEK -> ValueStep.WEEK
            Timeframe.MONTH -> ValueStep.MONTH
            else -> ValueStep.DAY
        }
        val label = label(o.series.label, frame)
        val period = o.period
        val base = when {
            period == null -> label
            // avwap's number is the date it starts from.
            o.series == Series.AVWAP -> "Average price since ${period / 10_000}-%02d-%02d".format(Locale.US, period / 100 % 100, period % 100)
            else -> "$label (${counted(period, if (o.series == Series.CAGR) ValueStep.YEAR else frame)})"
        }
        return if (o.back > 0) "$base ${counted(o.back, ValueStep.DAY)} ago" else base
    }

    /** A value on weekly or monthly bars: the "day's change" of a week is the week's change. */
    fun label(label: String, step: ValueStep): String = when {
        step != ValueStep.WEEK && step != ValueStep.MONTH -> label
        label.startsWith("Day's") -> label.replaceFirst("Day", step.word.replaceFirstChar(Char::uppercase))
        else -> "${step.word.replaceFirstChar(Char::uppercase)}ly ${lower(label)}"
    }

    private fun account(o: Operand.Line): String {
        val step = if (o.quarterly) ValueStep.QUARTER else ValueStep.YEAR
        // A holding is only ever by quarter, so saying so adds nothing, unless a plain word has the same name.
        val plainToo = o.function == LineFunction.VALUE && Fact.of(o.line.word) != null
        val label = if (o.quarterly && (!o.line.isHolding || plainToo)) "Quarterly ${lower(o.line.label)}" else o.line.label
        return when (o.function) {
            LineFunction.VALUE -> label
            LineFunction.AGO -> "$label ${counted(o.n, step)} ago"
            LineFunction.AVERAGE -> "Average ${lower(label)} over ${counted(o.n, step)}"
            LineFunction.MEDIAN -> "Median ${lower(label)} over ${counted(o.n, step)}"
            LineFunction.GROWTH -> "$label growth over ${counted(o.n, step)}"
            LineFunction.CHANGE -> "Change in ${lower(label)} over ${counted(o.n, step)}"
        }
    }

    /** "Debt" inside a sentence is "debt"; "ROCE" and "P/E" stay. */
    private fun lower(label: String) =
        if (label.getOrNull(1)?.isLowerCase() == true) label.replaceFirstChar { it.lowercase(Locale.ROOT) } else label

    /** Other names people know a value by. */
    private val ALIASES = mapOf(
        "close" to listOf("price", "share price", "ltp", "cmp"),
        "volume" to listOf("shares traded"),
        "sma" to listOf("sma", "dma", "simple moving average"),
        "ret" to listOf("return", "returns"),
        "from52h" to listOf("52 week high"),
        "from52l" to listOf("52 week low"),
        "mcap" to listOf("market cap", "m-cap", "market capitalisation", "market capitalization"),
        "pe" to listOf("p/e", "price to earnings"),
        "pb" to listOf("p/b", "price to book value"),
        "roe" to listOf("return on equity"),
        "roce" to listOf("return on capital employed"),
        "debtequity" to listOf("d/e", "debt equity ratio"),
        "divyield" to listOf("yield"),
        "sales" to listOf("revenue", "turnover of the company"),
        "profit" to listOf("earnings", "pat"),
        "debt" to listOf("borrowings", "loans"),
        "promoter" to listOf("promoters"),
        "fii" to listOf("fiis", "foreign investors"),
        "dii" to listOf("diis", "domestic institutions"),
        "resultsin" to listOf("results next week", "results date", "upcoming results"),
        "resultsago" to listOf("last results", "results last week"),
    )

    private val FUNCTION_WORDS = mapOf(
        "average" to LineFunction.AVERAGE, "avg" to LineFunction.AVERAGE, "mean" to LineFunction.AVERAGE,
        "median" to LineFunction.MEDIAN, "growth" to LineFunction.GROWTH, "ago" to LineFunction.AGO,
        "change" to LineFunction.CHANGE,
    )
    private val STEP_WORDS = mapOf(
        "weekly" to ValueStep.WEEK, "monthly" to ValueStep.MONTH,
        "quarterly" to ValueStep.QUARTER, "quarter" to ValueStep.QUARTER, "quarters" to ValueStep.QUARTER,
    )
    private val FILLER = setOf("year", "years", "yr", "yrs", "day", "days", "over", "of", "the", "for", "in", "a", "last")

    private fun normal(text: String): String = text.lowercase(Locale.ROOT)
        .replace(Regex("\\b([pd])/([eb])\\b"), "$1$2")
        .replace(Regex("\\bm[- ]cap\\b"), "mcap")
        // 52 is part of the name here, not a count.
        .replace(Regex("\\b52[- ]?(weeks?|wk|w)\\b"), "52week")
        .replace(Regex("['’]"), "")
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()

    /**
     * Values matching [query], best first, each with the figure its words and number ask for:
     * "average roce 7" is avg(roce, 7). A blank query is every value.
     */
    fun search(query: String): List<ValueChoice> {
        val tokens = normal(query).split(" ").filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return all.map { ValueChoice(it, it.variants.first()) }
        val number = tokens.firstNotNullOfOrNull { it.toIntOrNull() }
        val words = tokens.filter { it.toIntOrNull() == null }
        return all.mapNotNull { match(it, words, number) }.sortedByDescending { it.second }.map { it.first }
    }

    private fun match(value: ScanValue, words: List<String>, number: Int?): Pair<ValueChoice, Int>? {
        val names = (listOf(value.label.substringBefore(" ("), value.label, value.word) + ALIASES[value.word].orEmpty()).map(::normal)
        val named = names.flatMap { it.split(" ") }.toSet()
        val helped = normal(value.help).split(" ")
        // A word in the value's own name ("moving average") asks for no other figure.
        val cues = words.filter { it !in named }
        val core = words.filter { it !in FILLER && it !in FUNCTION_WORDS && it !in STEP_WORDS }.ifEmpty { words }
        var score = 0
        for (word in core) {
            score += when {
                word in named -> 100
                named.any { it.startsWith(word) } -> 60
                helped.any { it.startsWith(word) } -> 20
                else -> return null
            }
        }
        score += 10 * words.count { it !in core && it in named }
        val phrase = words.joinToString(" ")
        score += when {
            // Said in full, it outranks another value's variant unless a number asks for one.
            phrase in names || phrase == normal(value.help) -> if (number == null) 1500 else 1000
            core.joinToString(" ") in names -> 800
            else -> 0
        }

        val function = cues.firstNotNullOfOrNull { FUNCTION_WORDS[it] }
        val step = cues.firstNotNullOfOrNull { STEP_WORDS[it] }
        val wanted = value.variants.firstOrNull { (step == null || it.step == step) && it.function == (function ?: LineFunction.VALUE) }
        val variant = wanted ?: value.variants.first()
        var count = variant.defaultCount
        var period = value.defaultPeriod
        var fits = wanted != null
        if (number != null) {
            when {
                number in variant.counts -> count = number
                variant.counts.isEmpty() && number in value.periods -> period = number
                else -> fits = false
            }
        }
        // A value that can give what was asked for comes before one that only shares the words.
        if (fits && (number != null || function != null || step != null)) score += 500
        return ValueChoice(value, variant, count, period) to score - value.label.length
    }
}
