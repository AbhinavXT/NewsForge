package com.abhinavxt.newsforge.core.filing

import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Periods
import com.abhinavxt.newsforge.core.research.QuarterFigures
import com.abhinavxt.newsforge.core.research.ResultsCards
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** What the app already holds about a filing that is a company's results. */
object FilingFigures {
    /** A board meeting's outcome may be about anything, so it has to say results. */
    private val RESULTS = Regex("financial.{0,3}result|\\bresults?\\b|integrated.{0,10}financial", RegexOption.IGNORE_CASE)

    /** File names run their words together. */
    private val RESULTS_FILE = Regex("result(?!ing|ed|ant)", RegexOption.IGNORE_CASE)

    /** Filings that speak of results, or come with them, and report no quarter. */
    private val NOT_RESULTS = Regex(
        "voting|scrutini|postal.?ballot|general.?meeting|(?<![a-z])(?:poll|agm|egm)(?![a-z])|trading.?window|to consider",
        RegexOption.IGNORE_CASE,
    )

    /** Notice of a meeting to come, as a title. In a file's name it may be any letter to the exchange. */
    private val NOTICE = Regex("intimation", RegexOption.IGNORE_CASE)

    private val OUTCOME = Regex("outcome|board.?meeting", RegexOption.IGNORE_CASE)

    /** How a letter to the exchange says the board passed a period's results: done, not to be done. */
    private val PASSED = Regex(
        "(?:approved|adopted|(?:took|taken) on record|considered).{0,250}?financial (?:results?|statements?).{0,150}?\\bended\\b",
        RegexOption.IGNORE_CASE,
    )
    private val SPACE = Regex("\\s+")

    /** The pages a letter may run to before what it encloses. */
    const val OPENING_PAGES = 3

    /** NSE names an attachment SYMBOL_ddMMyyyyHHmmss_name.pdf. */
    private val FILED_ON = Regex("_(\\d{2})(\\d{2})(20\\d{2})(?=\\d{0,6}[_.])")

    /** Days either side of the PDF within which the figures' own filing is taken to be the same results. */
    private const val DAYS_APART = 7L

    /** The longest a company has to file a quarter, the year's last one. */
    private const val DAYS_TO_FILE = 62L

    /** Whether the title or the file's name says this is financial results; when neither does, it is taken not to be. */
    fun isResult(url: String, title: String?): Boolean {
        val name = url.substringAfterLast('/')
        val said = title.orEmpty()
        if (isRuledOut(said, name) || NOTICE.containsMatchIn(name)) return false
        return RESULTS.containsMatchIn(said) || RESULTS_FILE.containsMatchIn(name)
    }

    /** Whether only the document can tell: results are often filed as no more than a board meeting's outcome. */
    fun isUnclear(url: String, title: String?): Boolean {
        val name = url.substringAfterLast('/')
        val said = title.orEmpty()
        if (isResult(url, title) || isRuledOut(said, name)) return false
        return listOf(OUTCOME, RESULTS).any { it.containsMatchIn(said) } || listOf(OUTCOME, RESULTS_FILE).any { it.containsMatchIn(name) }
    }

    private fun isRuledOut(title: String, name: String) =
        NOT_RESULTS.containsMatchIn(title) || NOT_RESULTS.containsMatchIn(name) || NOTICE.containsMatchIn(title)

    /** Whether the words of a filing's first pages say that it gives a period's results. */
    fun saysResults(opening: List<String>): Boolean = PASSED.containsMatchIn(opening.joinToString(" ").replace(SPACE, " "))

    fun filedOn(url: String): LocalDate? {
        val (day, month, year) = FILED_ON.find(url.substringAfterLast('/'))?.destructured ?: return null
        return runCatching { LocalDate.of(year.toInt(), month.toInt(), day.toInt()) }.getOrNull()
    }

    /**
     * Sales and profit of the quarter this filing reports, from [quarters] of its company. Null unless the link says
     * when it was filed and figures were filed about then: another quarter's figures would mislead.
     *
     * @param results whether the filing is known to be results, where its own words were read for that.
     */
    fun line(url: String, title: String?, quarters: List<QuarterFigures>, results: Boolean = isResult(url, title)): String? {
        if (!results) return null
        val on = filedOn(url) ?: return null
        val now = quarters
            .filter { abs(ChronoUnit.DAYS.between(on, it.filedAt.toLocalDate())) <= DAYS_APART }
            .maxWithOrNull(compareBy<QuarterFigures> { it.quarterEnd }.thenBy { it.consolidated }) ?: return null
        val upTo = quarters.filter { it.quarterEnd < now.quarterEnd } + now
        val asOf = now.filedAt.atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        val card = ResultsCards.of(upTo, emptyList(), null, asOf) ?: return null
        val said = card.rows.filter { it.label == "Sales" || it.label == "Revenue" || it.label == "Net profit" }.joinToString("  ·  ") {
            val beside = if (card.yearAgo && it.change != "not known") " (${it.change} on a year ago)" else ""
            "${it.label} ${it.now}" + (if (it.now == "not known") "" else " crore") + beside
        }
        return "${card.quarter}, ${card.basis.lowercase()}: $said"
    }

    /**
     * [line] from the company's saved page, which has older quarters than the figures read from the exchange. The
     * quarter is the one that had last ended when this was filed; a page without it, or by half years, gives nothing.
     */
    fun lineFromPage(url: String, title: String?, page: Fundamentals, results: Boolean = isResult(url, title)): String? {
        val on = filedOn(url) ?: return null
        val quarter = page.quarters.lastOrNull { q ->
            val end = Periods.month(q.period)?.atEndOfMonth() ?: return@lastOrNull false
            ChronoUnit.DAYS.between(end, on) in 0..DAYS_TO_FILE
        } ?: return null
        if (Periods.noun(page.quarters, quarter) != "quarter") return null
        val figures = listOfNotNull(Periods.yearBefore(page.quarters, quarter), quarter).mapNotNull { q ->
            val end = Periods.month(q.period)?.atEndOfMonth() ?: return@mapNotNull null
            // The page does not say when a quarter was filed; only this one's day matters, and the link has it.
            val filed = if (q == quarter) on else end
            QuarterFigures(page.symbol, end, page.consolidated, filed.atStartOfDay(), q.sales, null, q.netProfit, null, lender = page.isLender)
        }
        return line(url, title, figures, results)?.let { "$it  ·  from Screener.in" }
    }
}
