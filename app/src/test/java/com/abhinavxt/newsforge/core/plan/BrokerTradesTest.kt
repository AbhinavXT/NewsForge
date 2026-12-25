package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.kite.KiteFill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrokerTradesTest {
    private val day = 86_400_000L
    private val monday = java.time.ZonedDateTime.of(2026, 1, 5, 10, 0, 0, 0, java.time.ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    private fun fill(order: String, buy: Boolean, shares: Int, price: Double, at: Long, product: String = "CNC", id: String = order) = KiteFill(id, order, "SBIN", "NSE", buy, shares, price, product, at)

    @Test
    fun `an order in pieces is one trade, and selling half splits it and its charges`() {
        val bought = BrokerTrades.apply(emptyList(), listOf(fill("1", true, 4, 100.0, monday, id = "a"), fill("1", true, 6, 110.0, monday + 1, id = "b")), mapOf("1" to 20.0))
        val held = bought.entries.single()
        assertEquals(10, held.quantity)
        assertEquals(106.0, held.entry, 1e-9)
        assertFalse(held.hasStop)

        val r = BrokerTrades.apply(bought.entries, listOf(fill("2", false, 5, 120.0, monday + day)), mapOf("2" to 7.0))
        val (closed, open) = r.entries.partition { !it.open }
        assertEquals(5, open.single().quantity)
        assertEquals(10.0, open.single().charges!!, 1e-9)
        assertEquals(17.0, closed.single().charges!!, 1e-9)
        assertEquals(5 * 14.0 - 17.0, closed.single().profitRupees!!, 1e-9)
        assertEquals(2, r.entries.map { it.id }.toSet().size)
        assertNull("no stop, so no R", closed.single().rMultiple)
        assertEquals(r.entries, Journal.decode(Journal.encode(r.entries)))
    }

    @Test
    fun `a plan logged by hand that day becomes the real trade`() {
        val plan = JournalEntry(1, "SBIN", "Breakout", true, 99.0, 95.0, 8, monday)
        val e = BrokerTrades.apply(listOf(plan), listOf(fill("1", true, 10, 100.0, monday + 60_000)), emptyMap()).entries.single()
        assertEquals(plan.copy(entry = 100.0, quantity = 10, product = "CNC"), e)
        // The next day's buy is a trade of its own, and the older one is sold first.
        val more = BrokerTrades.apply(listOf(e), listOf(fill("2", true, 5, 101.0, monday + day), fill("3", false, 12, 105.0, monday + 2 * day)), emptyMap())
        assertEquals(listOf(10, 2), more.entries.filter { !it.open }.sortedBy { it.entry }.map { it.quantity })
        assertEquals(3, more.entries.single { it.open }.quantity)
        assertNull(more.entries.first { !it.open }.charges)
    }

    @Test
    fun `intraday can go short, delivery cannot, and neither touches the other`() {
        val old = BrokerTrades.apply(emptyList(), listOf(fill("9", false, 5, 100.0, monday)), emptyMap())
        assertTrue(old.entries.isEmpty())
        assertEquals(1, old.skipped)
        val held = BrokerTrades.apply(emptyList(), listOf(fill("1", true, 5, 100.0, monday)), emptyMap()).entries
        val r = BrokerTrades.apply(held, listOf(fill("2", false, 5, 100.0, monday + day, "MIS"), fill("3", true, 5, 98.0, monday + day + 1, "MIS")), mapOf("2" to 1.0, "3" to 1.0))
        assertTrue(r.entries.single { it.product == "CNC" }.open)
        assertEquals(8.0, r.entries.single { it.product == "MIS" }.profitRupees!!, 1e-9)
    }

    @Test
    fun `old journals still read`() {
        val e = Journal.decode("1|SBIN|Gap|L|100.0|95.0|10|5|||note||").single()
        assertEquals("", e.product)
        assertNull(e.charges)
        assertTrue(e.hasStop)
    }
}
