package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.links.Filing
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.notify.AlertCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThesisAndCallsTest {
    private fun story(title: String, category: Category, vararg symbols: String) =
        AlertCandidate(title, title, title, "https://x", "X", category, SourceTier.entries.first(), 0L, symbols.toList())

    @Test
    fun `a reason survives storage, and old lines without one still load`() {
        val h = Holding("INFY", 10.0, 1500.0, "Margins | rising\nfast", "Below 15%")
        val back = Holdings.decode(Holdings.encode(listOf(h))).single()
        assertEquals("Margins | rising\nfast", back.thesis)
        assertEquals("Below 15%", back.exitIf)
        assertNull(Holdings.decode("TCS|5|100").single().reasonText)
    }

    @Test
    fun `nudges once a day, only for holdings with a reason and news that matters`() {
        val held = listOf(Holding("A", thesis = "Growth"), Holding("B"))
        val stories = listOf(
            story("A dividend", Category.DIVIDEND, "A"), story("A results", Category.RESULTS, "A"), story("B results", Category.RESULTS, "B"),
            story("Five banks probed", Category.REGULATORY, "A", "C", "D"),
        )
        val n = ThesisCheck.nudges(held, stories, 7L, emptySet()).single()
        assertEquals("A results\nWhy you own it: Growth", n.detail)
        assertTrue(ThesisCheck.nudges(held, stories, 7L, setOf(n.key)).isEmpty())
        // A note on a stock not held, too.
        val noted = ThesisCheck.nudges(emptyList(), stories, 7L, emptySet(), mapOf("B" to "Why it interests you: cheap")).single()
        assertEquals("B results\nWhy it interests you: cheap", noted.detail)
    }

    @Test
    fun `finds transcripts and tells one call from the next`() {
        val day = 86_400_000L
        fun f(at: Long, text: String, link: String?) = Filing(at * day, "Analysts/Institutional Investor Meet/Con. Call Updates", text, link)
        val got = EarningsCalls.candidates(
            listOf(f(1, "Transcript of earnings call", "https://x/a.pdf"), f(100, "Transcript", "https://x/b.PDF"), f(99, "Schedule of meet", "https://x/c.pdf"), f(98, "Transcript", null)),
        )
        assertEquals(listOf(100L, 1L), got.map { it.atMillis / day })
        assertTrue(!EarningsCalls.sameCall(got[0], got[1]))
    }
}
