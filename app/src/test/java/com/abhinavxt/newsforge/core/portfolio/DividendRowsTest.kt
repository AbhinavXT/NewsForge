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
        for (s in listOf("PFC", "SJVN", "ABB")) {
            assertTrue(s, book.getValue(s).payouts.isEmpty())
            assertEquals(s, 1, book.getValue(s).unpriced.size)
        }
        assertEquals(listOf(day("2027-02-19")), book.getValue("PFC").unpriced)
        // A percentage with no face value to take it of cannot be priced either.
        assertNull(Dividends.dividend("Interim Dividend - 105%", "-")!!.perShare)
        assertNull(Dividends.dividend("Bonus 1:1", "10"))
    }

    @Test fun `a row with one unreadable part counts what it can read, as a floor`() {
        val p = book.getValue("HINDZINC").payouts.single()
        assertEquals(10.0, p.perShare, 0.0)
        assertTrue(p.partial)
        assertTrue(book.getValue("HINDZINC").unpriced.isEmpty())
        assertTrue(book.values.flatMap { it.payouts }.filter { it.symbol != "HINDZINC" && it.symbol != "HCLTECH" }.none { it.partial })
        // What received, due and yearly see is never less than the stated part.
        val events = mapOf("HINDZINC" to book.getValue("HINDZINC"))
        assertEquals(1000.0, Dividends.due(mapOf("HINDZINC" to 100.0), events, day("2026-12-28")).single().rupees, 1e-9)
    }

    @Test fun `an unstated dividend of another kind on a priced one's ex-date is kept and flags it`() {
        val e = book.getValue("HCLTECH")
        assertEquals(listOf(12.0), e.payouts.map { it.perShare })
        assertTrue(e.payouts.single().partial)
        assertEquals(listOf(day("2026-10-16")), e.unpriced)
    }

    @Test fun `and joins two dividends in one row`() {
        assertEquals(listOf(15.5), amounts("SUNPHARMA"))
    }

    @Test fun `a corrected amount and a moved ex-date count once, the newest row winning`() {
        assertEquals(listOf(15.95), amounts("SBIN"))
        val wipro = book.getValue("WIPRO").payouts.single()
        assertEquals(day("2027-01-27"), wipro.exDate)
        assertEquals(day("2027-01-27"), wipro.recordDate)
        // Different kinds on one day are two dividends.
        val two = Dividends.parse(listOf(
            mapOf("symbol" to "X", "subject" to "Interim Dividend - Rs 5 Per Share", "exDate" to "05-Jan-2027"),
            mapOf("symbol" to "X", "subject" to "Special Dividend - Rs 10 Per Share", "exDate" to "05-Jan-2027"),
        ))
        assertEquals(listOf(5.0, 10.0), two.payouts.map { it.perShare }.sorted())
        // A row naming no kind is the regular dividend, never the special beside it.
        val plain = Dividends.parse(listOf(
            mapOf("symbol" to "X", "subject" to "Dividend - Rs 8 Per Share", "exDate" to "05-Jan-2027"),
            mapOf("symbol" to "X", "subject" to "Special Dividend - Rs 10 Per Share", "exDate" to "05-Jan-2027"),
        ))
        assertEquals(listOf(8.0, 10.0), plain.payouts.map { it.perShare }.sorted())
        assertTrue(plain.payouts.none { it.partial })
        // But it is the final it revises.
        val revised = Dividends.parse(listOf(
            mapOf("symbol" to "X", "subject" to "Final Dividend - Rs 8 Per Share", "exDate" to "05-Jan-2027"),
            mapOf("symbol" to "X", "subject" to "Dividend - Rs 8.50 Per Share", "exDate" to "05-Jan-2027"),
        ))
        assertEquals(listOf(8.5), revised.payouts.map { it.perShare })
        // So are equal interims a quarter apart.
        val apart = Dividends.parse(listOf(
            mapOf("symbol" to "X", "subject" to "Interim Dividend - Rs 5 Per Share", "exDate" to "05-Jan-2027"),
            mapOf("symbol" to "X", "subject" to "Interim Dividend - Rs 5 Per Share", "exDate" to "05-Apr-2027"),
        ))
        assertEquals(2, apart.payouts.size)
    }

    @Test fun `a revised row counts once, and a priced row replaces an unpriced one`() {
        assertEquals(listOf(3.6), amounts("TATASTEEL"))
        // The two rows differ only in record date: the later one stands.
        assertEquals(day("2026-06-06"), book.getValue("TATASTEEL").payouts.single().recordDate)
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
