package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import org.junit.Assert.assertEquals
import org.junit.Test

class NewsFilterTest {

    private fun entry(v: NewsVersion, minor: Boolean = false) = NewsEvent(
        versions = listOf(v), headline = v, kind = v.category, firstAt = START, latestAt = START,
        sites = if (v.feedKind.isNse) 0 else 1, filings = if (v.feedKind.isNse) 1 else 0, minor = minor,
    )

    private fun under(e: NewsEvent) = NewsFilter.entries.filter { it.shows(e) }.toSet()

    private val events = setOf(
        Category.ORDER_WIN, Category.MERGER, Category.DIVIDEND, Category.BLOCK_DEAL,
        Category.REGULATORY, Category.RATING, Category.MANAGEMENT, Category.FUNDRAISE,
    )

    @Test
    fun `each category is under All and its own chip`() {
        for (category in Category.entries) {
            val expected = setOf(NewsFilter.ALL) + when {
                category in events -> setOf(NewsFilter.EVENTS)
                category == Category.RESULTS -> setOf(NewsFilter.RESULTS)
                category == Category.PRICE_TARGET -> setOf(NewsFilter.BROKERS)
                else -> emptySet()
            }
            assertEquals(category.name, expected, under(entry(story("Plain words", category = category))))
        }
    }

    @Test
    fun `a minor entry of any category is under All alone`() {
        for (category in Category.entries) {
            assertEquals(category.name, setOf(NewsFilter.ALL), under(entry(story("Plain words", category = category), minor = true)))
        }
    }

    @Test
    fun `a filing of any category is under Filings as well`() {
        for (category in Category.entries) {
            val shown = under(entry(story("BEL — Updates", category = category, kind = FeedKind.NSE_ANNOUNCEMENT)))
            assertEquals(category.name, true, NewsFilter.FILINGS in shown)
            assertEquals(category.name, category == Category.RESULTS, NewsFilter.RESULTS in shown)
        }
    }

    @Test
    fun `calendar notices are under Filings`() {
        for (kind in listOf(FeedKind.NSE_BOARD_MEETING, FeedKind.NSE_CORP_ACTION)) {
            assertEquals(true, NewsFilter.FILINGS.shows(entry(story("BEL — Meeting", kind = kind))))
        }
    }

    @Test
    fun `a call filed under results is under Broker calls too`() {
        val v = story("Jefferies says buy BEL after Q2", category = Category.RESULTS)
        assertEquals(setOf(NewsFilter.ALL, NewsFilter.RESULTS, NewsFilter.BROKERS), under(entry(v)))
    }

    @Test
    fun `an unknown stored choice is All`() {
        assertEquals(NewsFilter.ALL, NewsFilter.of(null))
        assertEquals(NewsFilter.ALL, NewsFilter.of("GONE"))
        assertEquals(NewsFilter.FILINGS, NewsFilter.of("FILINGS"))
    }
}
