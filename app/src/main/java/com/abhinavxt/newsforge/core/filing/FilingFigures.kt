package com.abhinavxt.newsforge.core.filing

import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.QuarterFigures
import com.abhinavxt.newsforge.core.research.ResultsCards
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** What the app already holds about a filing that is a company's results. */
object FilingFigures {
    private val RESULTS = Regex("result|outcome.{0,5}(of.{0,5})?board|outcome", RegexOption.IGNORE_CASE)

    /** NSE names an attachment SYMBOL_ddMMyyyyHHmmss_name.pdf. */
    private val FILED_ON = Regex("_(\\d{2})(\\d{2})(20\\d{2})(?=\\d{0,6}[_.])")

    /** Days either side of the PDF within which the figures' own filing is taken to be the same results. */
    private const val DAYS_APART = 7L

    fun isResult(url: String, title: String?): Boolean =
        RESULTS.containsMatchIn(title.orEmpty()) || RESULTS.containsMatchIn(url.substringAfterLast('/'))

    fun filedOn(url: String): LocalDate? {
        val (day, month, year) = FILED_ON.find(url.substringAfterLast('/'))?.destructured ?: return null
        return runCatching { LocalDate.of(year.toInt(), month.toInt(), day.toInt()) }.getOrNull()
    }

    /**
     * Sales and profit of the quarter this filing reports, from [quarters] of its company. Null unless the link says
     * when it was filed and figures were filed about then: another quarter's figures would mislead.
     */
    fun line(url: String, title: String?, quarters: List<QuarterFigures>): String? {
        if (!isResult(url, title)) return null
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
}
