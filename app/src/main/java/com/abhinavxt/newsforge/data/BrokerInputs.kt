package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import java.time.LocalDate

/** A story searched for on the web as a version like the stored ones; one link is one story wherever it came from. */
fun WebStory.asVersion() = NewsVersion(
    id = "web:" + link.ifBlank { title },
    clusterId = null,
    title = title,
    detail = null,
    source = source ?: "Web",
    link = link,
    at = publishedAtMillis,
    category = Category.OTHER,
    tier = SourceTier.AGGREGATOR,
    feedKind = FeedKind.RSS,
    named = emptyList(),
    tags = emptyList(),
    read = false,
    saved = false,
)

/** The ex-dates after which [symbol]'s older share prices and targets are of other shares. */
fun PriceEvents.restating(symbol: String): List<LocalDate> {
    val key = symbol.trim().uppercase()
    val actions = setOf(PriceAction.SPLIT, PriceAction.BONUS, PriceAction.CONSOLIDATION)
    return all.filter { it.symbol == key && it.action in actions }.map { it.exDate }
}
