package com.abhinavxt.newsforge.core.plan

import org.junit.Assert.assertEquals
import org.junit.Test

class ChartMarksTest {

    @Test
    fun `only this stock's open trades are marked`() {
        val journal = listOf(
            JournalEntry(1, "BEL", "", true, 100.0, 95.0, 10, 0L),
            JournalEntry(2, "BEL", "", true, 80.0, 75.0, 10, 0L, exit = 90.0),
            JournalEntry(3, "GRSE", "", true, 50.0, 45.0, 10, 0L),
        )
        val paper = listOf(PaperTrade(4, "BEL", true, 1, 101.0, null, 120.0, 0L, pending = true))
        assertEquals(
            listOf("Entry" to 100.0, "Stop" to 95.0, "Paper order" to 101.0, "Paper target" to 120.0),
            ChartMark.of("bel", journal, paper).map { it.label to it.price },
        )
    }
}
