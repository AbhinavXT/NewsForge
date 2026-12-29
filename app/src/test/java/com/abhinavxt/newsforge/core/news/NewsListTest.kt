package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsListTest {

    private val hour = 60L * 60 * 1000
    private val start = 1_790_000_000_000L
    private val names = SeedSymbols.LEXICON

    private fun story(
        id: String,
        title: String,
        source: String = "Mint",
        cluster: String? = id,
        at: Long? = start,
        feed: FeedKind = FeedKind.RSS,
        link: String = "https://example.com/$id",
    ) = NewsVersion(
        id = id, clusterId = cluster, title = title, detail = null, source = source, link = link, at = at,
        category = Category.OTHER, tier = SourceTier.AGGREGATOR, feedKind = feed,
        named = emptyList(), tags = emptyList(), read = false, saved = false,
    )

    private val order = "BEL bags Rs 500 crore order from Indian Navy"
    private val stories = listOf(
        story("a", order),
        story("b", "BEL wins ₹502 crore Navy contract", source = "ET", at = start + hour),
        story("c", "BEL appoints new chairman", at = start + 2 * hour),
        story("d", "BEL Q2 net profit rises 11% to Rs 900 crore", cluster = "c", at = start + 3 * hour),
        story("filing", "BEL — Award of Order(s)", source = "NSE", feed = FeedKind.NSE_ANNOUNCEMENT, at = start - hour),
        story("web:1", order, source = "CNBC", cluster = null, at = start + 4 * hour),
        story("web:undated", "BEL shares in focus", source = "Web", cluster = null, at = null),
    )

    private fun ids(events: List<NewsEvent>) = events.flatMap { it.versions }.map { it.id }

    @Test
    fun everyStoredAndWebStoryIsReachableFromAnEntry() {
        val list = NewsList("BEL")
        for (events in listOf(list.ungrouped(stories), list.grouped(stories, names))) {
            assertEquals(stories.map { it.id }.sorted(), ids(events).sorted())
            assertEquals(events.size, events.map { it.key }.distinct().size)
        }
    }

    @Test
    fun aWebCopyOfAStoredStoryIsReachedThroughTheStoredOne() {
        val copy = story("web:copy", order, cluster = null, link = "https://example.com/a")
        val events = NewsList("BEL").grouped(stories + copy, names)
        assertEquals(stories.map { it.id }.sorted(), ids(events).sorted())
    }

    @Test
    fun beforeGroupingThereIsOneEntryPerStoredStory() {
        val events = NewsList("BEL").ungrouped(stories)
        assertEquals(stories.size - 1, events.size)
        assertEquals(listOf("c", "d"), events.first { it.key == "c" }.versions.map { it.id })
    }

    @Test
    fun namesAreReadFromTheHeadlineAndAWebStoryIsTagged() {
        val events = NewsList("BEL").grouped(stories, names)
        val web = events.flatMap { it.versions }.first { it.id == "web:1" }
        assertEquals(listOf("BEL"), web.named)
        assertEquals(listOf("BEL"), web.tags)
        assertEquals(Category.ORDER_WIN, web.category)
        assertTrue(events.any { event -> event.versions.map { it.id }.containsAll(listOf("a", "b", "web:1")) })
    }

    @Test
    fun aRefreshKeepsTheMarksAndTheGroups() {
        val list = NewsList("BEL")
        val first = list.grouped(stories, names)
        val marked = stories.map { if (it.id == "a") it.copy(read = true, saved = true) else it }
        val second = list.grouped(marked, names)
        assertEquals(first.map { it.key }, second.map { it.key })
        val a = second.flatMap { it.versions }.first { it.id == "a" }
        assertTrue(a.read && a.saved)
    }

    @Test
    fun anEditedHeadlineIsReadAgain() {
        val list = NewsList("BEL")
        list.grouped(stories, names)
        val events = list.grouped(stories.map { if (it.id == "b") it.copy(title = "TCS wins a contract") else it }, names)
        assertEquals(listOf("TCS"), events.flatMap { it.versions }.first { it.id == "b" }.named)
    }

    @Test
    fun theVersionsLineCountsFilingsAndSites() {
        fun line(sites: Int, filings: Int, latest: String? = null) =
            versionsLine(NewsList("BEL").ungrouped(stories.take(1)).single().copy(sites = sites, filings = filings), latest)
        assertEquals("4 sites", line(4, 0))
        assertEquals("1 site", line(1, 0))
        assertEquals("NSE filing and 1 site", line(1, 1))
        assertEquals("NSE filing and 4 sites", line(4, 1))
        assertEquals("2 NSE filings", line(0, 2))
        assertEquals("4 sites · latest 2h ago", line(4, 0, "2h ago"))
    }

    @Test
    fun aMinorStoryIsMarkedUntilTheReaderSavesIt() {
        val list = NewsList("BEL")
        val watch = story("w", "Stocks to watch today: BEL, HAL, TCS, Infosys")
        fun minor(versions: List<NewsVersion>) = list.grouped(versions, names).first { it.key == "w" }.minor
        assertTrue(minor(stories + watch))
        // Saved after it was first read, and then not.
        assertEquals(false, minor(stories + watch.copy(saved = true)))
        assertTrue(minor(stories + watch))
    }
}
