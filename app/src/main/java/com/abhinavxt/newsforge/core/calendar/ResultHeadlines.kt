package com.abhinavxt.newsforge.core.calendar

import com.abhinavxt.newsforge.core.model.Category

/** Tells a company's actual results from everything else filed under the word: dates announced, previews and price pages. */
object ResultHeadlines {
    private val NOTICE = Regex(
        "board meeting (intimation|to be held)|intimation of board meeting|to (inter-alia )?consider|" +
            "(to|will) (announce|declare|report|release)|results?( 20\\d\\d)?:? (date|time|schedule|calendar)\\b|" +
            "preview|expectations?|what to expect|ahead of|share price today|stock price|share price,|stock/share|stock analysis|\\bipo\\b",
        RegexOption.IGNORE_CASE,
    )
    private val RESULT = Regex(
        "\\bresults?\\b|net (profit|loss)|\\bpat\\b|\\bebitda\\b|" +
            "profit (up|down|rises?|falls?|jumps?|surges?|drops?|climbs?|declines?|grows?|slips?|zooms?|soars?|doubles?|widens?|narrows?)|" +
            "\\bq[1-4]\\b.{0,25}\\b(profit|revenue|sales|loss|income|earnings)",
        RegexOption.IGNORE_CASE,
    )

    /** What a story counts as: one filed under results that reports none is ordinary news. */
    fun category(category: Category, title: String, summary: String?): Category =
        if (category == Category.RESULTS && !isReport(title, summary)) Category.OTHER else category

    /** [summary] matters for exchange notices, whose title is only "Financial Results". */
    fun isReport(title: String, summary: String? = null): Boolean =
        RESULT.containsMatchIn(title) && !NOTICE.containsMatchIn(title) && (summary == null || !NOTICE.containsMatchIn(summary.take(200)) || !title.trimEnd().endsWith("Financial Results"))
}
