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
    val ofTitle = Categorizer.categorize(v.title)
    if (ofTitle == v.category) return ofTitle
    val happening = Happening.of(v.title)
    return if (happening != null && v.category in kindsOf(happening)) v.category else ofTitle
}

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
