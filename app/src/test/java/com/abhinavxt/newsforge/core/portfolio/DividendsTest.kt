package com.abhinavxt.newsforge.core.portfolio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DividendsTest {
    private fun row(subject: String, ex: String) = mapOf("symbol" to "X", "subject" to subject, "exDate" to ex)
    private fun day(s: String) = LocalDate.parse(s)
    private fun perShare(subject: String) = Dividends.parse(listOf(row(subject, "12-Sep-2026"))).payouts.singleOrNull()?.perShare
    private fun factors(subject: String) = Dividends.parse(listOf(row(subject, "12-Sep-2026"))).factors.map { it.second }

    @Test
    fun `a bonus paid in preference shares or debentures adds no shares`() {
        for (subject in listOf(
            "Scheme Of Arrangement - Bonus Ncrps 4:1",
            "Scheme Of Arrangement - Bonus Ncrps 46:1",
            "Bonus Preference Shares 4:1",
            "Bonus Non-Convertible Redeemable Preference Shares 3:1",
            "Bonus Debentures 1:1",
            "Bonus NCD 1:1",
        )) assertEquals(subject, emptyList<Double>(), factors(subject))
    }

    @Test
    fun `an ordinary bonus beside other actions still counts`() {
        for (subject in listOf(
            "Bonus 1:1",
            "Bonus 1:1/Dividend - Rs 2 Per Share",
            "Annual General Meeting/Dividend - Rs 10/- Per Share/Bonus 1:1",
            "Bonus 1:1 And Redemption Of Preference Shares",
            "Bonus Ncrps 4:1/Bonus 1:1",
        )) assertEquals(subject, listOf(2.0), factors(subject))
    }

    @Test
    fun `reads the ways NSE words a dividend`() {
        assertEquals(6.25, perShare("Dividend Rs 6.25")!!, 1e-9)
        assertEquals(6.5, perShare("Interim Dividend - Rs 6.50 Per Share")!!, 1e-9)
        assertEquals(1.0, perShare("Annual General Meeting/Dividend - Re 1 Per Share")!!, 1e-9)
        assertEquals(1.5, perShare("Final Dividend Rs.1.50 Per Share")!!, 1e-9)
        assertEquals(18.0, perShare("Interim Dividend - Rs 8 Per Share/Special Dividend - Rs 10 Per Share")!!, 1e-9)
        assertEquals(null, perShare("Bonus 1:1"))
        assertEquals(null, perShare("Annual General Meeting"))
    }

    @Test
    fun `reads bonuses and splits as share factors`() {
        val f = Dividends.parse(
            listOf(row("Bonus 1:2", "01-Jan-2026"), row("Face Value Split (Sub-Division) - From Rs 10/- Per Share To Rs 2/- Per Share", "01-Feb-2026")),
        ).factors
        assertEquals(listOf(1.5, 5.0), f.map { it.second })
    }

    @Test
    fun `a bonus and a split of one size on one day both count`() {
        val split = row("Face Value Split - From Rs 10/- Per Share To Rs 5/- Per Share", "01-Jan-2026")
        val bonus = row("Bonus 1:1", "01-Jan-2026")
        assertEquals(listOf(2.0, 2.0), Dividends.parse(listOf(bonus, split, bonus)).factors.map { it.second })
    }

    @Test
    fun `pays the shares held before the ex-date, counted as they stood`() {
        val events = mapOf(
            "X" to Dividends.parse(
                listOf(row("Dividend - Rs 10 Per Share", "10-Jan-2026"), row("Bonus 1:1", "01-Mar-2026"), row("Dividend - Rs 4 Per Share", "10-Apr-2026"), row("Dividend - Rs 5 Per Share", "10-Jan-2027")),
            ),
        )
        val trades = listOf(
            Trade("X", day("2026-01-05"), true, 10.0, 100.0),
            // Bought on the ex-date: too late for the first dividend.
            Trade("X", day("2026-01-10"), true, 5.0, 100.0),
            Trade("X", day("2026-04-01"), false, 10.0, 60.0),
        )
        val today = day("2026-12-25")
        val got = Dividends.received(trades, events, today)
        assertEquals(listOf(20.0 * 4, 10.0 * 10), got.map { it.rupees })
        val now = mapOf("X" to 20.0)
        assertEquals(listOf(100.0), Dividends.due(now, events, today).map { it.rupees })
        // Rs 10 on an old share is Rs 5 on each of today's two.
        assertEquals(20.0 * (5 + 4), Dividends.yearly(now, events, today), 1e-9)
        assertTrue(Dividends.received(emptyList(), events, today).isEmpty())
    }
}
