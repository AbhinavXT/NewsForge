package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.tag.Categorizer

/**
 * The kind the News tab shows for a story. A stored kind may come from the feed or the summary, so it stands
 * only when the headline bears it out; else the headline's own kind, else General. A filing keeps its own.
 *
 * For display after grouping: what is stored, notified and scored is untouched.
 */
internal fun displayKind(v: NewsVersion): Category {
    if (v.feedKind.isNse || v.category == Category.OTHER) return v.category
    val title = v.title
    // "RBI fines a bank" is neither the central bank's policy nor whatever the summary made of it.
    if (v.category != Category.RESULTS && FINED.containsMatchIn(title)) return Category.REGULATORY
    val ofTitle = Categorizer.categorize(title)
    if (ofTitle == v.category && bearsOut(title, v.category)) return ofTitle
    val happening = Happening.of(title)
    if (happening != null && v.category in kindsOf(happening) && bearsOut(title, v.category)) return v.category
    return if (bearsOut(title, ofTitle)) ofTitle else Category.OTHER
}

/** A bare "order", "stake" or "bonus" makes no kind: it takes the words that say what was done. */
private fun bearsOut(title: String, kind: Category): Boolean = when (kind) {
    Category.ORDER_WIN -> ORDER_WON.containsMatchIn(title) && !LEGAL_ORDER.containsMatchIn(title)
    Category.MERGER, Category.BLOCK_DEAL -> !STAKE.containsMatchIn(title) || DEALT.containsMatchIn(title)
    Category.DIVIDEND, Category.FUNDRAISE -> !BONUS.containsMatchIn(title) || PAID_OUT.containsMatchIn(title)
    else -> true
}

private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

private val FINED = regex("\\b(?:fined|(?:rbi|sebi|cci|irdai|regulator)\\b.{0,30}?\\b(?:fines|penali[sz]es|(?:imposes|slaps)\\b.{0,40}\\bpenalty))\\b")
private val ORDER_WON = regex(
    "\\b(?:bag(?:s|ged)?|w[io]ns?|secur\\w+|receiv\\w+|award\\w*|clinch\\w*|land(?:s|ed)?|gets?|got)\\b.{0,60}?\\b(?:orders?|contracts?|tender|bid)\\b|" +
        "\\b(?:orders?|contracts?)\\b.{0,30}?\\b(?:from|to supply|placed (?:on|with)|awarded to)\\b|\\b(?:order|contract) worth\\b|" +
        "\\border book\\b|\\bwork order\\b|\\bletter of intent\\b|\\bloi\\b|\\bl1\\b",
)
private val LEGAL_ORDER = regex("\\b(?:tax|gst|demand|penalty|court|tribunal|assessment|customs|attachment|interim|stay)\\s+order\\b")
private val STAKE = regex("\\bstakes?\\b")
private val DEALT = regex(
    "\\b(?:buy\\w*|bought|acqui\\w+|sell\\w*|sold|sale|offload\\w*|divest\\w*|pick\\w*|purchas\\w+|rais\\w+|hik\\w+|increas\\w+|cuts?|trim\\w*|par(?:es|ed|ing)|" +
        "takes?|took|merg\\w+|takeover|buyout)\\b",
)
private val BONUS = regex("\\bbonus\\b")
private val PAID_OUT = regex("\\bbonus (?:issue|shares?)\\b|\\b\\d+:\\d+ bonus\\b|\\bdividend\\b|\\bbuy[\\s-]?back\\b")

private fun kindsOf(happening: Happening): Set<Category> = when (happening) {
    Happening.RATING -> setOf(Category.RATING)
    Happening.PENALTY -> setOf(Category.REGULATORY)
    Happening.RESIGNATION, Happening.APPOINTMENT -> setOf(Category.MANAGEMENT)
    Happening.ORDER -> setOf(Category.ORDER_WIN)
    Happening.STAKE -> setOf(Category.MERGER, Category.BLOCK_DEAL)
    Happening.IPO, Happening.FUNDS -> setOf(Category.FUNDRAISE)
    Happening.PAYOUT -> setOf(Category.DIVIDEND, Category.FUNDRAISE)
    else -> emptySet()
}

internal fun NewsVersion.asShown(): NewsVersion = displayKind(this).let { if (it == category) this else copy(category = it) }
