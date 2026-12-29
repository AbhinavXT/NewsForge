package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayKindTest {

    private fun shown(title: String, stored: Category) = displayKind(story(title, category = stored))

    @Test
    fun `a kind the headline bears out stands`() {
        assertEquals(Category.ORDER_WIN, shown("BEL bags radar order", Category.ORDER_WIN))
        assertEquals(Category.BLOCK_DEAL, shown("BEL promoter to sell a stake", Category.BLOCK_DEAL))
        assertEquals(Category.MANAGEMENT, shown("BEL director resigns", Category.MANAGEMENT))
    }

    @Test
    fun `a kind it does not bear out gives way to the headline's own`() {
        assertEquals(Category.OTHER, shown("BEL hit by a cyber attack", Category.ORDER_WIN))
        assertEquals(Category.OTHER, shown("BEL app glitch annoys users", Category.FUNDRAISE))
        assertEquals(Category.FUNDRAISE, shown("Acme IPO opens today", Category.RESULTS))
    }

    @Test
    fun `a story filed as General stays so, and a filing keeps its kind`() {
        assertEquals(Category.OTHER, shown("BEL bags radar order", Category.OTHER))
        assertEquals(
            Category.ORDER_WIN,
            displayKind(story("BEL — Updates", category = Category.ORDER_WIN, kind = FeedKind.NSE_ANNOUNCEMENT)),
        )
    }

    @Test
    fun `grouping is as before and the entry takes the kinds shown`() {
        val a = story("BEL hit by a cyber attack", id = "a", category = Category.ORDER_WIN)
        val b = story("BEL hit by a cyber attack", id = "b", category = Category.ORDER_WIN, source = "Other")
        val entry = group(a, b).single()
        assertEquals(Category.OTHER, entry.kind)
        assertEquals(listOf(Category.OTHER), entry.versions.map { it.category }.distinct())
        assertEquals(entry.headline, entry.versions.first { it.id == entry.headline.id })
        assertEquals(false, NewsFilter.EVENTS.shows(entry))
    }
}
