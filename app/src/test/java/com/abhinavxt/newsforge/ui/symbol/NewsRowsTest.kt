package com.abhinavxt.newsforge.ui.symbol

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.news.NewsEvent
import com.abhinavxt.newsforge.core.news.NewsFilter
import com.abhinavxt.newsforge.core.news.NewsVersion
import org.junit.Assert.assertEquals
import org.junit.Test

class NewsRowsTest {

    private val now = 1_790_000_000_000L

    private fun entry(id: String, category: Category, minor: Boolean = false, filings: Int = 0): NewsEvent {
        val v = NewsVersion(
            id = id, clusterId = id, title = "Story $id", detail = null, source = "Mint", link = "l/$id", at = now,
            category = category, tier = SourceTier.AGGREGATOR, feedKind = FeedKind.RSS,
            named = emptyList(), tags = emptyList(), read = false, saved = false,
        )
        return NewsEvent(listOf(v), v, category, now, now, 1, filings, minor)
    }

    private val events = listOf(
        entry("order", Category.ORDER_WIN, filings = 1),
        entry("results", Category.RESULTS),
        entry("watch", Category.OTHER, minor = true),
        entry("page", Category.OTHER, minor = true),
    )

    private fun state(filter: NewsFilter, picks: List<NewsEvent> = events.take(2)) = NewsState.of(events, filter, picks, now)

    @Test
    fun `all has what matters, the dates and one line for the minor stories`() {
        val rows = newsRows(state(NewsFilter.ALL), minorOpen = false)
        assertEquals(
            listOf("filters", "wm-title", "wm-order", "wm-results", "wm-note", "h-Today", "order", "results", "minor"),
            rows.map { it.key },
        )
    }

    @Test
    fun `showing the minor stories reaches every entry, each once`() {
        val rows = newsRows(state(NewsFilter.ALL), minorOpen = true)
        assertEquals(events, listedEntries(rows))
        assertEquals(rows.size, rows.map { it.key }.distinct().size)
        assertEquals(listOf("minor", "minor-note", "watch", "page"), rows.takeLast(4).map { it.key })
    }

    @Test
    fun `the count on each chip is what the chip shows`() {
        for (filter in NewsFilter.entries) {
            val news = state(filter)
            assertEquals(filter.name, news.shown.counts.getValue(filter), listedEntries(newsRows(news, minorOpen = true)).size)
        }
    }

    @Test
    fun `a filter has no what matters and no minor line`() {
        assertEquals(listOf("filters", "h-Today", "order"), newsRows(state(NewsFilter.FILINGS), true).map { it.key })
    }

    @Test
    fun `an empty filter says so under the chips`() {
        assertEquals(listOf("filters", "no-match"), newsRows(state(NewsFilter.BROKERS), false).map { it.key })
    }

    @Test
    fun `a stock of only minor stories has its line and no message`() {
        val news = NewsState.of(events.filter { it.minor }, NewsFilter.ALL, emptyList(), now)
        assertEquals(listOf("filters", "minor"), newsRows(news, false).map { it.key })
    }

    @Test
    fun `no stories, and nothing before they are read`() {
        assertEquals(listOf("no-news"), newsRows(NewsState.of(emptyList(), NewsFilter.RESULTS, emptyList(), now), false).map { it.key })
        assertEquals(emptyList<NewsRow>(), newsRows(NewsState(), false))
    }
}
