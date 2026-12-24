package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.scan.DaySwings
import com.abhinavxt.newsforge.core.scan.FallStory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MorningBriefTest {

    private fun story(title: String, category: Category, outlets: Int = 3, filing: Boolean = false) =
        BriefStory(title, title, null, "X", "https://x/$title", 0L, category, outlets, filing)

    private fun focus(
        stories: Map<String, List<BriefStory>> = emptyMap(), moves: Map<String, Double> = emptyMap(),
        events: Map<String, UpcomingEvent> = emptyMap(), followed: Set<String> = emptySet(), held: Set<String> = emptySet(),
    ) = MorningBriefs.focus(setOf("A", "B", "C", "D"), followed, held, stories, moves, events, emptyMap())

    @Test
    fun `news and moves lead, quiet stocks and lone routine filings stay out`() {
        val picked = focus(
            stories = mapOf(
                "A" to listOf(story("A wins large order", Category.ORDER_WIN, outlets = 6)),
                "B" to listOf(story("Action(s) taken or orders passed", Category.REGULATORY, outlets = 1, filing = true)),
            ),
            moves = mapOf("C" to -7.0, "D" to 0.4),
        ).map { it.symbol }
        assertEquals(setOf("A", "C"), picked.toSet())
    }

    @Test
    fun `the reader's own stock outranks a stranger with the same news, but not on nothing`() {
        val results = { s: String -> UpcomingEvent(s, s, EventType.RESULTS, "Results", 0L, "f") }
        val picked = focus(events = mapOf("A" to results("A"), "B" to results("B")), held = setOf("B", "Z"))
        assertEquals(listOf("B", "A"), picked.map { it.symbol })
    }

    @Test
    fun `effects say what the news and the move could lead to`() {
        val up = focus(stories = mapOf("A" to listOf(story("A profit jumps 40%", Category.RESULTS))), moves = mapOf("A" to 6.0)).single()
        val lines = MorningBriefs.effects(up, bounce = null, links = "A supplies B, which you follow.")
        assertTrue(lines[0].contains("raise their estimates"))
        assertTrue(lines.any { it.contains("22% ran 3% higher") })
        assertTrue(lines.any { it.contains("which you follow") })
        assertFalse(lines.any { it.contains("%%") })
    }

    @Test
    fun `with no overnight story the reason found says what could follow`() {
        val fell = focus(moves = mapOf("A" to -11.0)).single()
            .copy(why = listOf(FallStory("A crashes 12% a day after split, bonus issue", null, "u", 0L)))
        val lines = MorningBriefs.effects(fell, bounce = 0.27, links = null)
        assertTrue(lines[0].contains("number of shares"))
        assertTrue(lines[1].contains("27%"))
    }

    @Test
    fun `a rise is explained by good news, a fall by bad`() {
        val stories = listOf(
            FallStory("Acme shares surge 8% after record order win", null, "u", 0L),
            FallStory("Acme shares fall 5% after weak results", null, "d", 0L),
        )
        assertEquals("u", DaySwings.explain(stories, 1L, rising = true).first().link)
        assertEquals("d", DaySwings.explain(stories, 1L).first().link)
    }
}
