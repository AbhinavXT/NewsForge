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
               <tr><td class="text">Us</td><td>9%</td><td>12.5</td><td data-column-group="key-insights">77</td></tr>
               <tr><td class="text"><a href="/company/500123/">Small</a></td><td></td><td>0.00</td><td data-column-group="key-insights">77</td></tr>""",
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

    @Test fun `growth is the figure printed on the company's page`() {
        val f = company("tcs")
        assertEquals(
            listOf("up 6%, to Mar 2026", "up 10%, to Mar 2026", "up 8%, to Mar 2026", "up 9%, to Mar 2026"),
            listOf(CloserMeasure.SALES_3, CloserMeasure.SALES_5, CloserMeasure.PROFIT_3, CloserMeasure.PROFIT_5).map { it.text(f) },
        )
        assertEquals("Profit growth over 3 years", CloserMeasure.PROFIT_3.title)
        assertEquals("down 13%, to Mar 2026", CloserMeasure.PROFIT_3.text(f.copy(profitGrowth = mapOf("3 Years" to -13.0))))
        assertEquals("not known", CloserMeasure.PROFIT_3.text(f.copy(profitGrowth = emptyMap())))
    }

    @Test fun `a lender is promised only what is shown`() {
        assertEquals("Reads the ticked companies' own pages for growth and return on equity.", closerIntro(lender = true))
        assertEquals("Reads the ticked companies' own pages for growth, margin, debt and return on equity.", closerIntro(lender = false))
    }

    @Test fun `a row that is not as wide as the headings has no figures`() {
        val head = "<tr><th>Group</th><th>P/E</th><th>ROCE</th></tr>"
        fun peer(cells: String) = table("$head<tr><td class=\"text\"><a href=\"/company/X/\">X Ltd</a></td>$cells</tr>")!!.peers.single()
        for (cells in listOf("<td>27%</td>", "<td colspan=\"2\">27%</td>", "<td rowspan=\"2\">9</td><td>27%</td>", "<td>1</td><td>2</td><td>3</td>")) {
            val row = peer(cells)
            assertEquals(cells, emptyMap<PeerMeasure, String>(), row.cells)
            assertEquals("X Ltd" to "X", row.name to row.symbol)
        }
        val short = table("$head<tr><td class=\"text\">Median: 12 Co.</td><td>27%</td></tr>")!!
        assertEquals("not known", short.medianText(PeerMeasure.PE))
    }

    @Test fun `an oversized company count loses neither the table nor the page`() {
        val f = ScreenerParser.parse("TCS", page("tcs").replace("12 Co", "99999999999 Co"), 0)!!
        assertNull(f.peers!!.medianOf)
        assertNotNull(f.pe)
    }

    @Test fun `a heading is matched whole, after its unit`() {
        val t = table("<tr><th>Group</th><th>P/E</th><th>Ind P/E</th><th>Rs.Cr. Mar Cap</th></tr><tr><td class=\"text\">Us</td><td>12</td><td>30</td><td>500</td></tr>")!!
        assertEquals(mapOf(PeerMeasure.PE to "12", PeerMeasure.VALUE to "500"), t.company!!.cells)
    }

    @Test fun `no median row is not known, not a loss`() {
        val t = table("<tr><th>Group</th><th>P/E</th></tr><tr><td class=\"text\">Us</td><td>12</td></tr>")!!
        assertEquals("not known", t.medianText(PeerMeasure.PE))
    }

    @Test fun `this company's yearly change carries its latest quarter`() {
        val f = company("tcs")
        val quarter = f.quarters.last().period
        assertEquals("up 7%, to $quarter", PeerMeasure.PROFIT.ownText("7%", f))
        assertEquals("16.8", PeerMeasure.PE.ownText("16.8", f))
        assertEquals("not known", PeerMeasure.SALES.ownText(null, f))
        assertTrue(CloserMeasure.ROE.text(f).endsWith("%, to Mar 2026"))
    }
}
