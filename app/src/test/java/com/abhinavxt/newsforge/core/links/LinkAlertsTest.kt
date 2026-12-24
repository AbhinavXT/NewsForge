package com.abhinavxt.newsforge.core.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LinkAlertsTest {
    private val today = LocalDate.of(2026, 12, 24)
    private val links = listOf(
        StockLinks("ASIANPAINT", 5L, listOf(MaterialTie(Material.CRUDE, Role.COST, -2.5)), mapOf("BEL" to DealKind.ORDER)),
        StockLinks("ONGC", 6L, listOf(MaterialTie(Material.CRUDE, Role.EARNS, null)), emptyMap()),
    )

    private fun closes(last: Double, until: LocalDate = today) =
        (0 until 200).associate { until.minusDays((199 - it).toLong()) to if (it == 199) last else 100.0 + it % 2 }

    @Test
    fun onlyAnUnusualFreshMoveCounts() {
        assertNull(LinkAlerts.move(Material.CRUDE, closes(100.5), today))
        assertTrue(LinkAlerts.move(Material.CRUDE, closes(108.0), today)!!.percent > 6)
        assertNull(LinkAlerts.move(Material.CRUDE, closes(108.0, today.minusDays(20)), today))
    }

    @Test
    fun saysWhoAMoveHurtsAndHelps() {
        val (title, detail, symbol) = LinkAlerts.material(MaterialMove(Material.CRUDE, 6.0), links)!!
        assertTrue(title, title.endsWith("up 6.0% in a week"))
        assertTrue(detail, "Costs more for ASIANPAINT" in detail && "Helps ONGC" in detail && "-2.5%" in detail)
        assertEquals("ASIANPAINT", symbol)
        assertNull(LinkAlerts.material(MaterialMove(Material.COCOA, 6.0), links))
    }

    @Test
    fun partnerNewsNamesTheFollowedStock() {
        assertEquals("BEL has given orders to ASIANPAINT, which you follow.", LinkAlerts.partner("BEL", links))
        assertNull(LinkAlerts.partner("TCS", links))
    }

    @Test
    fun linksSurviveStorage() {
        assertEquals(links, LinkAlerts.decode(LinkAlerts.encode(links)))
        assertEquals(emptyList<StockLinks>(), LinkAlerts.decode(null))
    }

    @Test
    fun readsScreenersIndustryPages() {
        val list = Industries.parse("""<a href="/market/">All</a><a href="/market/IN01/">Paints</a><a href="/market/IN02/">Trading - Chemicals</a>""")
        assertEquals(listOf("Paints", "Trading - Chemicals"), list.map { it.name })
        assertEquals(listOf("Paints"), Industries.using(Material.CRUDE, list).map { it.first.name })
        // "Management" contains "gem".
        assertTrue(Materials.usedBy("", "Asset Management Company").isEmpty())
        assertTrue(Materials.usedBy("", "Shipping").isEmpty())
        val rows = Industries.companies(
            """<table><tr><td>1</td><td><a href="/company/ASIANPAINT/consolidated/">Asian Paints</a></td><td>2</td><td>3</td><td>2,38,394.0</td></tr>
            <tr><td>2</td><td><a href="/company/500123/">Bombay Only</a></td></tr></table>""",
        )
        assertEquals(listOf(Listed("ASIANPAINT", "Asian Paints", 238394.0)), rows)
    }

    @Test
    fun readsTheDealOutOfAFiling() {
        val none = { _: String -> false }
        assertEquals(1035.0, Deals.croreInDocument("The order book is Rs. 74,000 crore. BEL receives orders worth Rs.1035 Crore since the last disclosure.")!!, 0.0)
        assertEquals(2534.0, Deals.croreInDocument("Has secured new orders aggregating ~ ₹2,534 crores.")!!, 0.0)
        assertEquals(49.75, Deals.croreInDocument("Cost of acquisition INR 49,75,00,000/- (Rupees Forty Nine Crores and Seventy Five Lakhs Only)")!!, 0.001)
        assertNull(Deals.croreInDocument("Revenue was Rs 32,250 crores."))
        assertEquals(listOf("HATSOFF Helicopter Training"), Deals.partnersInDocument("Name of the target entity, HATSOFF Helicopter Training Pvt Ltd (HATSOFF)", none))
        assertTrue(Deals.isDispute("Order passed raising a demand of tax and penalty by the GST Authority"))
        assertNotNull(StockWeb.worthReading(listOf(Filing(1, "Bagging/Receiving of orders/contracts", "Company has received an order", "https://x/y.pdf"))).singleOrNull())
    }
}
