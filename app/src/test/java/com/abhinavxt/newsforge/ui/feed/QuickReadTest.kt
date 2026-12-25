package com.abhinavxt.newsforge.ui.feed

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.data.model.ArticleSummary
import com.abhinavxt.newsforge.data.model.ScoredArticle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickReadTest {

    private fun story(id: String, category: Category = Category.RESULTS, vararg symbols: String) = ScoredArticle(
        ArticleSummary(
            id = id, clusterId = id, title = id, summary = null, link = "https://example.com/$id", sourceName = "Mint",
            category = category, tier = SourceTier.WIRE, publishedAt = 0L, symbols = symbols.toList(),
            outletCount = 1, otherSources = emptyList(), read = false, saved = false,
        ),
        score = 1.0,
    )

    private fun ids(lines: List<QuickLine>) = lines.map { it.story.article.id }

    @Test
    fun oneCompanyIsOneLineLedByItsTopStory() {
        val lines = QuickRead.build(listOf(story("a", Category.RESULTS, "TCS"), story("b"), story("c", Category.MERGER, "TCS")), emptySet())
        assertEquals(listOf("a", "b"), ids(lines))
        assertEquals(listOf(1, 0), lines.map { it.more })
    }

    @Test
    fun followedCompaniesComeFirstEvenWhenNamedSecond() {
        val lines = QuickRead.build(listOf(story("a"), story("b", Category.MERGER, "TCS", "INFY")), setOf("INFY"))
        assertEquals(listOf("b", "a"), ids(lines))
        assertEquals("INFY", lines.first().symbol)
    }

    @Test
    fun aBigPileFitsOnePageWithoutOneCategoryFillingIt() {
        val pile = List(200) { story("r$it") } + Category.entries.filter { it != Category.RESULTS }.map { story(it.name, it) }
        val lines = QuickRead.build(pile, emptySet())
        assertEquals(QuickRead.MAX_LINES, lines.size)
        assertEquals(3, lines.count { it.story.article.category == Category.RESULTS })
    }

    @Test
    fun aLongWatchlistLeavesRoomForOtherNews() {
        val mine = List(20) { story("w$it", Category.RESULTS, "S$it") }
        val other = listOf(Category.MACRO, Category.MERGER, Category.POLICY).map { story(it.name, it) }
        assertTrue(ids(QuickRead.build(mine + other, mine.flatMap { it.article.symbols }.toSet())).containsAll(other.map { it.article.id }))
    }

    @Test
    fun capsGiveWayWhenThereIsNothingElse() {
        assertEquals(QuickRead.MAX_LINES, QuickRead.build(List(40) { story("r$it") }, emptySet()).size)
    }
}
