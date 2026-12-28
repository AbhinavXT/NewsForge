package com.abhinavxt.newsforge.core.portfolio

import com.abhinavxt.newsforge.data.net.ExtraJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Against the ways NSE's corporate actions word a dividend, saved in nse/corporate-actions-dividends.json. */
class DividendRowsTest {
    private fun load(name: String) = ExtraJson.nseList(javaClass.getResourceAsStream(name)!!.readBytes())
    private val book = Dividends.dividendRows(load("/nse/corporate-actions-dividends.json"))
    private fun day(s: String) = LocalDate.parse(s)
    private fun amounts(symbol: String) = book.getValue(symbol).payouts.map { it.perShare }

    @Test fun `stated amounts, commas and two dividends in one row`() {
        assertEquals(listOf(22.0), amounts("HDFCBANK"))
        assertEquals(listOf(22.0, 23.0), amounts("INFY"))
        assertEquals(listOf(0.9), amounts("BEL"))
        assertEquals(listOf(57.0), amounts("TCS"))
        assertEquals(listOf(229.0), amounts("MRF"))
        assertEquals(listOf(1000.0), amounts("BOSCHLTD"))
    }

    @Test fun `a percentage is of the face value`() {
        assertEquals(10.5, amounts("COALINDIA").single(), 1e-9)
        assertEquals(2.3, amounts("NMDC").single(), 1e-9)
    }

    @Test fun `a dividend with no readable amount is unpriced, never 0`() {
        for (s in listOf("PFC", "SJVN", "ABB", "HINDZINC")) {
            assertTrue(s, book.getValue(s).payouts.isEmpty())
            assertEquals(s, 1, book.getValue(s).unpriced.size)
        }
        assertEquals(listOf(day("2027-02-19")), book.getValue("PFC").unpriced)
        // A percentage with no face value to take it of cannot be priced either.
        assertEquals(0.0, Dividends.dividend("Interim Dividend - 105%", "-")!!, 0.0)
        assertNull(Dividends.dividend("Bonus 1:1", "10"))
    }

    @Test fun `a revised row counts once, and a priced row replaces an unpriced one`() {
        assertEquals(listOf(3.6), amounts("TATASTEEL"))
        assertEquals(listOf(4.6), amounts("RECLTD"))
        assertTrue(book.getValue("RECLTD").unpriced.isEmpty())
    }

    @Test fun `a dividend on preference shares is not the ordinary holder's`() {
        assertEquals(listOf(6.0), amounts("TATAMOTORS"))
    }

    @Test fun `record dates are read when given`() {
        assertEquals(day("2026-05-16"), book.getValue("HDFCBANK").payouts.single().recordDate)
        assertNull(book.getValue("ITC").payouts.single().recordDate)
        assertEquals(day("2026-05-27"), book.getValue("ITC").payouts.single().exDate)
    }

    @Test fun `only share series are kept`() {
        assertTrue("KSOLVES" in book)
        assertTrue("MINDSPACE" !in book)
        assertEquals(listOf(2.0), book.getValue("RAMRAT").factors.map { it.second })
        assertTrue(book.getValue("SIYSIL").factors.isEmpty())
    }

    @Test fun `the whole-market and per-company fixtures read alike`() {
        val itc = Dividends.dividendRows(load("/nse/corporate-actions-itc.json")).getValue("ITC")
        assertEquals(listOf(6.5, 7.85, 6.5, 8.0), itc.payouts.map { it.perShare })
        assertEquals(day("2026-02-04"), itc.payouts[2].recordDate)
        assertEquals(listOf(day("2025-01-06")), itc.demergers)
        val market = Dividends.dividendRows(load("/nse/corporate_actions.json"))
        assertEquals(listOf(57.0), market.getValue("TCS").payouts.map { it.perShare })
        // Bonds and REIT units are not shares.
        assertTrue("668GS2040" !in market && "MINDSPACE" !in market && "BIRET" !in market)
        assertTrue(market.getValue("CIEINDIA").unpriced.isEmpty())
    }
}
