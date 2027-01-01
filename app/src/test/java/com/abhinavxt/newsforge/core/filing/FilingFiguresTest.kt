package com.abhinavxt.newsforge.core.filing

import com.abhinavxt.newsforge.core.research.QuarterFigures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class FilingFiguresTest {
    private val url = "https://nsearchives.nseindia.com/corporate/INFY_14102026173000_SEOutcome.pdf"

    private fun quarter(end: String, filed: String, sales: Double, net: Double, consolidated: Boolean = true) =
        QuarterFigures("INFY", LocalDate.parse(end), consolidated, LocalDateTime.parse(filed), sales, null, net, null)

    private val held = listOf(
        quarter("2025-09-30", "2025-10-16T18:00", 1000.0, 100.0),
        quarter("2026-09-30", "2026-10-14T18:00", 1100.0, 90.0),
        quarter("2026-09-30", "2026-10-14T18:00", 900.0, 80.0, consolidated = false),
    )

    @Test
    fun aResultSaysSalesAndProfitAgainstAYearAgo() {
        assertEquals(
            "Q2 FY27, consolidated: Sales ₹1,100 crore (+10% on a year ago)  ·  Net profit ₹90.00 crore (-10% on a year ago)",
            FilingFigures.line(url, "Outcome of Board Meeting", held),
        )
    }

    @Test
    fun nothingForAnotherQuartersFilingOrWhatIsNoResult() {
        assertNull(FilingFigures.line(url.replace("14102026", "14072026"), "Financial results", held))
        assertNull(FilingFigures.line("https://x.com/results.pdf", "Financial results", held))
        assertNull(FilingFigures.line(url.replace("SEOutcome", "Allotment"), "Allotment of shares", held))
        assertNull(FilingFigures.line(url, "Outcome of Board Meeting", emptyList()))
    }

    @Test
    fun theDayIsReadFromTheExchangesName() {
        assertEquals(LocalDate.of(2026, 10, 14), FilingFigures.filedOn(url))
        assertEquals(LocalDate.of(2026, 10, 14), FilingFigures.filedOn("https://x.com/A_14102026_r.pdf"))
        assertNull(FilingFigures.filedOn("https://x.com/A_99992026_r.pdf"))
    }
}
