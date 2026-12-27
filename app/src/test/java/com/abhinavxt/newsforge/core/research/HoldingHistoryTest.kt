package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The figures are read by hand from the shareholding table of each saved page. */
class HoldingHistoryTest {

    private fun page(symbol: String): Fundamentals {
        val html = requireNotNull(javaClass.getResourceAsStream("/research/screener-${symbol.lowercase()}.html"))
            .use { it.readBytes().decodeToString() }
        return requireNotNull(ScreenerParser.parse(symbol, html, 1L))
    }

    private fun history(symbol: String) = requireNotNull(HoldingHistories.of(page(symbol)))

    private fun HoldingHistory.row(label: String) = rows.single { it.label == label }.values

    private val quarters = listOf(
        "Sep 2026", "Jun 2026", "Mar 2026", "Dec 2025", "Sep 2025", "Jun 2025",
        "Mar 2025", "Dec 2024", "Sep 2024", "Jun 2024", "Mar 2024", "Dec 2023",
    )

    @Test
    fun tcsTwelveQuartersNewestFirst() {
        val h = history("TCS")
        assertEquals(quarters, h.periods)
        assertEquals(
            listOf("Promoters", "Foreign institutions", "Domestic institutions", "Government", "Public"),
            h.rows.map { it.label },
        )
        assertEquals(listOf(71.77, 71.77, 71.77, 71.77, 71.77, 71.77, 71.77, 71.77, 71.77, 71.77, 71.77, 72.41), h.row("Promoters"))
        assertEquals(listOf(9.01, 9.07, 9.66, 10.37, 10.33, 11.48, 12.04, 12.68, 12.66, 12.35, 12.70, 12.46), h.row("Foreign institutions"))
        assertEquals(13.57, h.row("Domestic institutions").first()!!, 0.0001)
        assertEquals(10.03, h.row("Domestic institutions").last()!!, 0.0001)
        // A printed nought is a figure, not a gap.
        assertEquals(0.0, h.row("Government").first()!!, 0.0001)
        assertEquals(5.66, h.row("Public").first()!!, 0.0001)
        assertEquals(2_579_099L, h.shareholders.first())
        assertEquals(2_336_016L, h.shareholders.last())
        // 25,79,099 against 23,88,232 in Sep 2025.
        val c = h.shareholderChange!!
        assertEquals("Sep 2025" to "Sep 2026", c.from to c.to)
        assertEquals(190_867L, c.change)
        assertEquals(7.99, c.percent!!, 0.005)
    }

    @Test
    fun sbinTwelveQuarters() {
        val h = history("SBIN")
        assertEquals(quarters, h.periods)
        assertEquals(listOf(55.45, 55.47, 55.52, 55.50, 55.50, 57.42, 57.43, 57.43, 57.51, 57.54, 57.54, 57.49), h.row("Promoters"))
        assertEquals(11.07, h.row("Foreign institutions").first()!!, 0.0001)
        assertEquals(26.21, h.row("Domestic institutions").first()!!, 0.0001)
        assertEquals(0.14, h.row("Government").first()!!, 0.0001)
        assertEquals(7.12, h.row("Public").first()!!, 0.0001)
        assertEquals(3_858_780L, h.shareholders.first())
        // 38,58,780 against 36,18,554 in Sep 2025.
        assertEquals(240_226L, h.shareholderChange!!.change)
        assertEquals(6.64, h.shareholderChange!!.percent!!, 0.005)
    }

    private fun with(table: Map<String, Map<String, Double>>, columns: List<String>) =
        page("TCS").copy(quarterlyHoldings = table, holdingColumns = columns)

    @Test
    fun aNewListingHasNoYearBefore() {
        val h = HoldingHistories.of(
            with(
                mapOf("Promoters" to mapOf("Jun 2026" to 60.0, "Sep 2026" to 59.0), "No. of Shareholders" to mapOf("Jun 2026" to 100.0, "Sep 2026" to 120.0)),
                listOf("Jun 2026", "Sep 2026"),
            ),
        )!!
        assertEquals(listOf("Sep 2026", "Jun 2026"), h.periods)
        assertNull(h.shareholderChange)
    }

    @Test
    fun theYearBeforeIsFoundByItsMonthNotItsPlace() {
        // Sep 2025 is one column back here, not four; four back would be a different quarter.
        val columns = listOf("Mar 2025", "Sep 2025", "Sep 2026")
        val counts = mapOf("Mar 2025" to 10.0, "Sep 2025" to 100.0, "Sep 2026" to 90.0)
        val c = HoldingHistories.of(with(mapOf("No. of Shareholders" to counts), columns))!!.shareholderChange!!
        assertEquals("Sep 2025", c.from)
        assertEquals(-10L, c.change)
        assertEquals(-10.0, c.percent!!, 0.0001)
    }

    @Test
    fun aMissingGroupOrCellIsNotKnownRatherThanNought() {
        val h = HoldingHistories.of(
            with(
                mapOf("FIIs" to mapOf("Sep 2025" to 5.0), "Public" to mapOf("Sep 2025" to 95.0, "Sep 2026" to 94.0), "Others" to mapOf("Sep 2026" to 1.0)),
                listOf("Sep 2025", "Sep 2026"),
            ),
        )!!
        assertEquals(listOf(null, null), h.row("Promoters"))
        assertEquals(listOf(null, 5.0), h.row("Foreign institutions"))
        assertEquals(listOf(1.0, null), h.row("Others"))
        assertEquals(listOf(null, null), h.shareholders)
        assertNull(h.shareholderChange)
    }

    @Test
    fun aPageWithoutTheTableHasNoHistory() {
        assertNull(HoldingHistories.of(with(emptyMap(), emptyList())))
    }
}
