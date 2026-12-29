package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class NewsPlaceTest {

    private fun version(id: String, at: Long, cluster: String? = id, saved: Boolean = false) = NewsVersion(
        id = id, clusterId = cluster, title = id, detail = null, source = "Mint", link = id, at = at,
        category = Category.OTHER, tier = SourceTier.WIRE, feedKind = FeedKind.RSS,
        named = emptyList(), tags = emptyList(), read = false, saved = saved,
    )

    private fun entry(id: String, latest: Long) = NewsList("X").ungrouped(listOf(version(id, latest))).single()

    private val before = listOf(entry("a", 50), entry("b", 40), entry("c", 30), entry("d", 20))
    private fun shown(vararg rows: Pair<String, Int>) = rows.map { RowPlace(it.first, it.second) }

    @Test
    fun theFirstEntryInViewStaysWhereItIs() {
        val after = listOf(entry("new", 60)) + before
        assertEquals(RowPlace("b", -12), keepPlace(before, after, shown("h-Today" to -100, "b" to -12, "c" to 300)))
    }

    @Test
    fun anEntryThatMovedUpIsNotFollowed() {
        val after = listOf(entry("b", 60), entry("a", 50), entry("c", 30), entry("d", 20))
        assertEquals(RowPlace("c", 300), keepPlace(before, after, shown("b" to -12, "c" to 300)))
    }

    @Test
    fun anEntryMergedAwayGivesWayToTheNext() {
        val after = listOf(entry("a", 50), entry("c", 30), entry("d", 20))
        assertEquals(RowPlace("c", 300), keepPlace(before, after, shown("b" to -12, "c" to 300)))
    }

    @Test
    fun withAllInViewGoneTheEntryNearestInTimeTakesTheirPlace() {
        val after = listOf(entry("a", 50), entry("d", 20), entry("e", 38))
        assertEquals(RowPlace("e", 0), keepPlace(before, after, shown("b" to -900, "c" to 300)))
        assertEquals(RowPlace("e", 80), keepPlace(before, after, shown("b" to 80)))
    }

    @Test
    fun aPlaceDeepInOpenVersionsIsKeptAsItIs() {
        val after = listOf(entry("new", 60)) + before
        assertEquals(RowPlace("b", -2400), keepPlace(before, after, shown("b" to -2400, "c" to 90)))
    }

    @Test
    fun withNoEntryInViewOrNoneLeftNothingIsDone() {
        assertNull(keepPlace(before, before, shown("coverage" to 0)))
        assertNull(keepPlace(before, emptyList(), shown("b" to 0)))
    }

    @Test
    fun theSavedStoriesOfAnEntryAreCountedByCluster() {
        val event = entry("a", 1).copy(
            versions = listOf(version("a", 1), version("b", 2, "a", saved = true), version("c", 3, "a", saved = true), version("w", 4, null)),
        )
        assertEquals(listOf("a"), event.savedStories())
    }

    @Test
    fun factsAreKeptForTheLastFewStocksOnly() {
        val first = NewsList.of("S0")
        assertSame(first, NewsList.of("S0"))
        repeat(NewsList.KEPT) { NewsList.of("S${it + 1}") }
        assertNotSame(first, NewsList.of("S0"))
    }
}
