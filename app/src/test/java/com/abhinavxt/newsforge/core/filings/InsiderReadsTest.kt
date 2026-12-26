package com.abhinavxt.newsforge.core.filings

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class InsiderReadsTest {
    @Test
    fun readsBackTheSameDayOnlyAndSurvivesDamage() {
        val reads = mapOf(
            "A" to InsiderRead(
                listOf(InsiderTrade("A", "A Ltd", "P", "Promoter", null, "Pledge", null, 2.5, null, "Off", LocalDate.of(2026, 12, 1), 5L, null)),
                listOf(SastDeal("A", "A Ltd", "F", true, 10L, null, 2.0, "Open Market", false, null, "https://x")),
                PledgeReading("A Ltd", 50.0, null, "Sep"),
                true,
            ),
            "B" to InsiderRead(emptyList(), emptyList(), null, true),
        )
        val text = InsiderReads.encode("2026-12-26", reads)
        assertEquals(reads, InsiderReads.decode(text, "2026-12-26"))
        val none = emptyMap<String, InsiderRead>()
        assertEquals(none, InsiderReads.decode(text, "2026-12-27"))
        assertEquals(none, InsiderReads.decode(text.dropLast(9), "2026-12-26"))
        assertEquals(none, InsiderReads.decode(null, "2026-12-26"))
    }
}
