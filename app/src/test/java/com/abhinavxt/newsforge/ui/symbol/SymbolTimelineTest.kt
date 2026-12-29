package com.abhinavxt.newsforge.ui.symbol

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.news.NewsEvent
import com.abhinavxt.newsforge.core.news.NewsList
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.data.ingest.Retention
import com.abhinavxt.newsforge.data.model.ArticleSummary
import com.abhinavxt.newsforge.data.model.ScoredArticle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

class SymbolTimelineTest {

    private fun ist(text: String): Long =
        OffsetDateTime.parse("${text}+05:30").toInstant().toEpochMilli()

    private val now = ist("2026-09-09T10:30:00")

    private fun story(id: String, category: Category, day: String) = ScoredArticle(
        ArticleSummary(
            id = id,
            clusterId = id,
            title = id,
            summary = null,
            link = "https://example.com/$id",
            sourceName = "Wire",
            category = category,
            tier = SourceTier.WIRE,
            publishedAt = ist("${day}T09:00:00"),
            symbols = listOf("TATASTEEL"),
            outletCount = 1,
            otherSources = emptyList(),
            read = false,
            saved = false,
        ),
        1.0,
    )

    private fun event(day: String) = UpcomingEvent(
        id = day,
        symbol = "TATASTEEL",
        type = EventType.RESULTS,
        title = "Quarterly results",
        dateMillis = ist("${day}T00:00:00"),
        sourceFeedId = "nse",
    )

    @Test
    fun countsCategoriesByFrequency() {
        val summary = SymbolTimeline.summarize(
            "TATASTEEL",
            listOf(
                story("a", Category.REGULATORY, "2026-09-09"),
                story("b", Category.REGULATORY, "2026-09-05"),
                story("c", Category.REGULATORY, "2026-08-20"),
                story("d", Category.RESULTS, "2026-09-01"),
            ),
            emptyList(),
            now,
        )
        assertEquals(4, summary.storyCount)
        assertEquals(Category.REGULATORY to 3, summary.byCategory.first())
    }

    @Test
    fun equalCountsOrderByCategoryWeight() {
        val summary = SymbolTimeline.summarize(
            "TATASTEEL",
            listOf(
                story("a", Category.OTHER, "2026-09-09"),
                story("b", Category.REGULATORY, "2026-09-09"),
            ),
            emptyList(),
            now,
        )
        // One each, so the taxonomy's own weighting breaks the tie.
        assertEquals(Category.REGULATORY, summary.byCategory.first().first)
    }

    @Test
    fun onlyPresentCategoriesAreListed() {
        val summary = SymbolTimeline.summarize(
            "TATASTEEL",
            listOf(story("a", Category.RESULTS, "2026-09-09")),
            emptyList(),
            now,
        )
        assertEquals(1, summary.byCategory.size)
    }

    @Test
    fun theNextEventIsTheSoonestFutureOne() {
        val summary = SymbolTimeline.summarize(
            "TATASTEEL",
            emptyList(),
            listOf(event("2026-09-25"), event("2026-09-14"), event("2026-09-01")),
            now,
        )
        assertEquals("2026-09-14", summary.nextEvent?.id)
    }

    @Test
    fun noScheduledEventIsNull() {
        assertNull(SymbolTimeline.summarize("TATASTEEL", emptyList(), emptyList(), now).nextEvent)
    }

    private fun entry(id: String, day: String?) = NewsVersion(
        id = id,
        clusterId = id,
        title = id,
        detail = null,
        source = "Wire",
        link = "https://example.com/$id",
        at = day?.let { ist("${it}T09:00:00") },
        category = Category.RESULTS,
        tier = SourceTier.WIRE,
        feedKind = FeedKind.RSS,
        named = emptyList(),
        tags = emptyList(),
        read = false,
        saved = false,
    ).let { NewsList("TATASTEEL").ungrouped(listOf(it)).single() }

    private fun labels(vararg events: NewsEvent) = SymbolTimeline.sections(events.toList(), now)

    @Test
    fun sectionsAreCoarseAndNewestFirst() {
        val sections = labels(entry("old", "2026-06-01"), entry("today", "2026-09-09"), entry("week", "2026-09-05"), entry("month", "2026-08-25"))
        assertEquals(listOf("Today", "This week", "This month", "Earlier"), sections.map { it.label })
    }

    @Test
    fun emptySectionsAreDropped() {
        assertEquals(listOf("Today"), labels(entry("today", "2026-09-09")).map { it.label })
    }

    @Test
    fun withinASectionStoriesAreNewestFirst() {
        val sections = labels(entry("older", "2026-09-04"), entry("newer", "2026-09-07"))
        assertEquals(listOf("newer", "older"), sections.single().events.map { it.key })
    }

    @Test
    fun anUndatedStoryComesLast() {
        val sections = labels(entry("undated", null), entry("old", "2026-06-01"))
        assertEquals(listOf("old", "undated"), sections.single().events.map { it.key })
    }

    @Test
    fun emptyInputProducesNothing() {
        assertTrue(SymbolTimeline.sections(emptyList(), now).isEmpty())
        assertEquals(0, SymbolTimeline.summarize("X", emptyList(), emptyList(), now).storyCount)
    }

    @Test
    fun followedCompaniesOutliveTheGeneralRetentionWindow() {
        // Without this the timeline would only ever be a week deep, which is no timeline.
        assertTrue(Retention.HISTORY_KEEP_DAYS > Retention.KEEP_DAYS)
        assertTrue(Retention.historyCutoffMillis(now) < Retention.cutoffMillis(now))
    }
}
