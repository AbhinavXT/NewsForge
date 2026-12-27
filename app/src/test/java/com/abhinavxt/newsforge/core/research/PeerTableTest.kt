package com.abhinavxt.newsforge.core.research

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerTableTest {

    private fun page(name: String) = javaClass.getResource("/research/screener-$name.html")!!.readText()

    private fun company(name: String) = ScreenerParser.parse(name.uppercase(), page(name), 0)!!

    private fun table(html: String) = PeerTable.parse(Jsoup.parse("<section id=\"peers\"><table><tbody>$html</tbody></table></section>"))

    @Test fun `TCS has six peers and itself, against a median of twelve`() {
        val t = company("tcs").peers!!
        assertEquals("IT services firms", t.group)
        assertEquals("TCS", t.company!!.name)
        assertEquals(listOf("INFY", "HCLTECH", "WIPRO", "TECHM", "LTM", "MPHASIS"), t.peers.map { it.symbol })
        assertEquals("20.0", t.median[PeerMeasure.PE])
        assertEquals(12, t.medianOf)
        assertEquals(
            listOf("16.8", "2.53%", "63%", "7%", "11%", "9,16,462"),
            PeerMeasure.entries.map { t.company.cells[it] },
        )
        assertFalse(company("tcs").isLender)
    }

    @Test fun `SBIN is a lender among twenty`() {
        val f = company("sbin")
        val t = f.peers!!
        assertEquals("SBI", t.company!!.name)
        assertEquals(6, t.peers.size)
        assertEquals("9.1", t.median[PeerMeasure.PE])
        assertEquals(20, t.medianOf)
        assertTrue(f.isLender)
        assertEquals("not shown for a lender", CloserMeasure.MARGIN.text(f))
        assertEquals("not shown for a lender", CloserMeasure.DEBT.text(f))
    }

    @Test fun `columns are found by their heading, wherever they stand`() {
        val t = table(
            """<tr><th>Group</th><th><span>ROCE</span><span class="tooltip">Return</span></th><th>P/E</th><th data-column-group="key-insights">P/E</th></tr>
               <tr><td class="text">Us</td><td>9%</td><td>12.5</td><td>77</td></tr>
               <tr><td class="text"><a href="/company/500123/">Small</a></td><td></td><td>0.00</td><td>77</td></tr>""",
        )!!
        assertEquals(mapOf(PeerMeasure.PE to "12.5", PeerMeasure.ROCE to "9%"), t.company!!.cells)
        val small = t.peers.single()
        assertEquals("Small", small.name)
        assertNull(small.symbol)
        assertEquals("not known", PeerMeasure.ROCE.text(small.cells[PeerMeasure.ROCE]))
        assertEquals("not known or a loss", PeerMeasure.PE.text(small.cells[PeerMeasure.PE]))
    }

    @Test fun `one wide cell for the industry columns does not shift the figures`() {
        val t = table(
            """<tr><th>Group</th><th data-column-group="key-insights">A</th><th data-column-group="key-insights">B</th><th>P/E</th></tr>
               <tr><td class="text"><a href="/company/MAHSEAMLES/">Mah. Seamless</a></td><td colspan="2" data-column-group="key-insights">Other similar company</td><td>10.4</td></tr>""",
        )!!
        assertEquals("10.4", t.peers.single().cells[PeerMeasure.PE])
    }

    @Test fun `direction is said in words`() {
        assertEquals("down 1%", PeerMeasure.PROFIT.text("-1%"))
        assertEquals("up 7%", PeerMeasure.SALES.text("7%"))
        assertEquals("0%", PeerMeasure.SALES.text("0%"))
    }

    @Test fun `a page without the section costs only the peers`() {
        val f = ScreenerParser.parse("TCS", page("tcs").replace("id=\"peers\"", "id=\"gone\""), 0)!!
        assertNull(f.peers)
        assertNotNull(f.pe)
    }

    @Test fun `no growth rate across a loss in between`() {
        val f = company("tcs")
        assertTrue(CloserMeasure.PROFIT_3.text(f).endsWith("a year, to Mar 2026"))
        val profit = f.statements.getValue("Net Profit") + ("Mar 2025" to -1.0)
        val loss = f.copy(statements = f.statements + ("Net Profit" to profit))
        assertEquals("not given: a year in between is zero or below", CloserMeasure.PROFIT_3.text(loss))
        val gap = f.copy(statements = f.statements + ("Net Profit" to (profit - "Mar 2025")))
        assertEquals("not known", CloserMeasure.PROFIT_3.text(gap))
    }
}
