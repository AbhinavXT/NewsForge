package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Test

class ResearchHomeTest {

    @Test
    fun theLastOpenedComesFirstWithoutRepeatsAndOnlyEightStay() {
        var recent = emptyList<String>()
        for (s in listOf("A", "B", "C", "a", "")) recent = ResearchHome.opened(recent, s)
        assertEquals(listOf("A", "C", "B"), recent)
        for (i in 1..9) recent = ResearchHome.opened(recent, "S$i")
        assertEquals((9 downTo 2).map { "S$it" }, recent)
    }

    @Test
    fun clearedStocksComeBackBehindThoseOpenedSince() {
        assertEquals(listOf("C", "A", "B"), ResearchHome.restored(listOf("C", "A"), listOf("A", "B")))
        assertEquals(8, ResearchHome.restored(listOf("X"), (1..8).map { "S$it" }).size)
    }

    @Test
    fun aStocksBandIsFromItsNewestKnownScore() {
        val scores = listOf(
            Triple("TCS", "2026-12-20", Verdict.WEAK),
            Triple("TCS", "2026-12-24", Verdict.STRONG),
            Triple("TCS", "2026-12-24", Verdict.AVOID),
            Triple("INFY", "2026-12-24", Verdict.UNKNOWN),
            Triple("SBIN", "2026-12-24", Verdict.NEUTRAL),
        )
        assertEquals(mapOf("TCS" to Verdict.STRONG), ResearchHome.bands(scores, listOf("TCS", "INFY")))
    }

    @Test
    fun theThreeNewestChangesOfWatchedStocksAreShown() {
        fun change(s: String) = ResearchChange(s, ChangeKind.RESULTS, "text", 1)
        val all = listOf("A", "GONE", "B", "C", "D").map(::change)
        assertEquals(listOf("A", "B", "C"), ResearchHome.changes(all, setOf("A", "B", "C", "D")).map { it.symbol })
    }

    @Test
    fun happenedNotesComeFirstThenUnsavedThenTheNewestThree() {
        val written = mapOf("OLD" to 1L, "MID" to 2L, "NEW" to 3L, "HIT" to 0L)
        val notes = listOf("OLD", "MID", "NEW", "DRAFT", "HIT").map { ResearchNote(it, why = "x", happened = if (it == "HIT") 5L else null) }
        val shown = ResearchHome.notes(notes, setOf("DRAFT")) { written[it] ?: 0 }
        assertEquals(listOf("HIT", "DRAFT", "NEW", "MID"), shown.map { it.symbol })
    }
}
