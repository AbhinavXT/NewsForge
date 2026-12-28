package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class ResultFiguresTest {
    private fun file(name: String) = javaClass.getResourceAsStream("/nse/$name")!!.readBytes()

    private val september = LocalDate.of(2026, 9, 30)
    private fun filing(symbol: String, quarter: LocalDate = september, consolidated: Boolean = true) =
        ResultFiling(symbol, quarter, consolidated, LocalDateTime.of(2026, 10, 8, 22, 7), "https://x/y.xml")

    private fun xml(vararg lines: Pair<String, String>, start: String = "2026-07-01") = (
        "<x:xbrl xmlns:x=\"x\"><x:context id=\"OneD\"><x:period><x:startDate>$start</x:startDate>" +
            "<x:endDate>2026-09-30</x:endDate></x:period></x:context>" +
            lines.joinToString("") { (tag, value) -> "<c:$tag xmlns:c=\"c\" contextRef=\"OneD\">$value</c:$tag>" } + "</x:xbrl>"
        ).toByteArray()

    @Test
    fun `reads a company's quarter and leaves other income out of operating profit`() {
        val q = ResultFigures.parse(file("results-tcs-full.xml"), filing("TCS"))!!
        assertEquals(73188.0, q.sales!!, 0.01)
        assertEquals(73188.0 - (55887.0 - 252.0 - 1262.0), q.operatingProfit!!, 0.01)
        assertEquals("the owners' share", 13884.0, q.netProfit!!, 0.01)
        assertEquals(38.37, q.eps!!, 0.001)
        assertFalse(q.lender)
        assertEquals(september, q.quarterEnd)
    }

    @Test
    fun `reads the same quarter a year before`() {
        val q = ResultFigures.parse(file("results-tcs-full-year-before.xml"), filing("TCS", LocalDate.of(2025, 9, 30)))!!
        assertEquals(65799.0, q.sales!!, 0.01)
        assertEquals(12075.0, q.netProfit!!, 0.01)
        assertEquals(33.37, q.eps!!, 0.001)
    }

    @Test
    fun `a bank's interest earned is its revenue and it has no operating profit`() {
        val q = ResultFigures.parse(file("results-hdfcbank-full.xml"), filing("HDFCBANK"))!!
        assertEquals(95131.63, q.sales!!, 0.01)
        assertNull(q.operatingProfit)
        assertTrue(q.lender)
        assertEquals(20700.03, q.netProfit!!, 0.01)
        assertEquals(13.43, q.eps!!, 0.001)
    }

    @Test
    fun `an NBFC files the company's lines but has no operating profit`() {
        val q = ResultFigures.parse(file("results-bajfinance-full.xml"), filing("BAJFINANCE"))!!
        assertTrue(q.lender)
        assertEquals(24546.37, q.sales!!, 0.01)
        assertNull(q.operatingProfit)
        assertEquals("the owners' share", 6266.2, q.netProfit!!, 0.01)
        assertEquals(10.07, q.eps!!, 0.001)
    }

    @Test
    fun `knows a lender by its lines when the form is not named`() {
        val q = ResultFigures.parse(
            xml(
                "RevenueFromOperations" to "1000000000", "Expenses" to "900000000", "FinanceCosts" to "400000000",
                "DepreciationDepletionAndAmortisationExpense" to "10000000", "ImpairmentOnFinancialInstruments" to "5000000",
            ),
            filing("A"),
        )!!
        assertTrue(q.lender)
        assertNull(q.operatingProfit)
    }

    /** Synthetic: the bank's filing with its profit after minority interest made to differ from the whole. */
    @Test
    fun `a group bank's profit is the one after minority interest`() {
        val tag = "ProfitLossAfterTaxesMinorityInterestAndShareOfProfitLossOfAssociates"
        val real = String(file("results-hdfcbank-full.xml"))
        val line = Regex("(<in-capmkt:$tag [^>]*contextRef=\"OneD\"[^>]*>)207000300000<")
        assertTrue(line.containsMatchIn(real))
        val edited = line.replace(real) { it.groupValues[1] + "198000000000<" }.toByteArray()
        assertEquals(19800.0, ResultFigures.parse(edited, filing("HDFCBANK"))!!.netProfit!!, 0.01)
        assertEquals(20700.03, ResultFigures.parse(edited, filing("HDFCBANK", consolidated = false))!!.netProfit!!, 0.01)
    }

    @Test
    fun `a standalone filing takes the whole profit, not the owners' line`() {
        val xml = xml("ProfitLossForPeriod" to "500000000", "ProfitOrLossAttributableToOwnersOfParent" to "400000000")
        assertEquals(50.0, ResultFigures.parse(xml, filing("A", consolidated = false))!!.netProfit!!, 0.0)
        assertEquals(40.0, ResultFigures.parse(xml, filing("A"))!!.netProfit!!, 0.0)
    }

    @Test
    fun `a missing line is not known, never nothing`() {
        val q = ResultFigures.parse(xml("RevenueFromOperations" to "1000000000", "Expenses" to "900000000"), filing("A"))!!
        assertEquals(100.0, q.sales!!, 0.0)
        assertNull(q.operatingProfit)
        assertNull(q.netProfit)
        assertNull(q.eps)
    }

    @Test
    fun `a loss keeps its sign and a blank owners' share gives way to the whole`() {
        val q = ResultFigures.parse(
            xml(
                "ProfitLossForPeriod" to "-500000000",
                "ProfitOrLossAttributableToOwnersOfParent" to "0",
                "BasicEarningsLossPerShareFromContinuingAndDiscontinuedOperations" to "0",
                "BasicEarningsLossPerShareFromContinuingOperations" to "-1.5",
            ),
            filing("A"),
        )!!
        assertEquals(-50.0, q.netProfit!!, 0.0)
        assertEquals(-1.5, q.eps!!, 0.0)
        assertNull(q.sales)
    }

    @Test
    fun `refuses another quarter, a half year and what is not a filing`() {
        assertNull(ResultFigures.parse(file("results-tcs-full.xml"), filing("TCS", LocalDate.of(2026, 6, 30))))
        assertNull(ResultFigures.parse(xml("RevenueFromOperations" to "1", start = "2026-04-01"), filing("A")))
        assertNull(ResultFigures.parse("<html>".toByteArray(), filing("A")))
        assertNull(ResultFigures.parse(xml(), filing("A")))
    }

    @Test
    fun `survives being written down`() {
        val q = ResultFigures.parse(file("results-hdfcbank-full.xml"), filing("HDFCBANK"))!!
        assertEquals(q, ResultFigures.decode(ResultFigures.encode(q)))
        assertEquals("https://x/y.xml", ResultFigures.decode(ResultFigures.encode(q))!!.url)
        assertNull("kept before addresses were", ResultFigures.decode(ResultFigures.encode(q.copy(url = null)))!!.url)
        assertNull(ResultFigures.decode(ResultFigures.encode(q).dropLast(5)))
    }
}
