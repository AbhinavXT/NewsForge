package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.Confluence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StrengthAndDeliveryTest {

    private val day = 86_400_000L
    private fun bars(n: Int, close: (Int) -> Double) = List(n) { i -> close(i).let { Candle(i * day, it, it * 1.01, it * 0.99, it, 100.0) } }

    @Test
    fun `strength is measured against the index on the same days`() {
        val nifty = RelativeStrength.closes(List(300) { it * day to 100.0 + it })
        assertEquals(0.0, RelativeStrength.of(bars(300) { 100.0 + it }, nifty)!!.blend, 1e-9)
        assertTrue(RelativeStrength.of(bars(300) { 100.0 + 3 * it }, nifty)!!.blend > 5)
        val short = RelativeStrength.of(bars(100) { 100.0 + 3 * it }, nifty)!!
        assertNull(short.year)
        assertEquals(short.threeMonths!!, short.blend, 1e-9)
        assertNull(RelativeStrength.of(bars(20) { 100.0 }, nifty))
    }

    @Test
    fun `ranks run from 0 to 100 and ties share the middle`() {
        assertEquals(mapOf("A" to 0.0, "B" to 50.0, "C" to 100.0), RelativeStrength.rank(mapOf("A" to -5.0, "B" to 1.0, "C" to 9.0)))
        assertEquals(50.0, RelativeStrength.rank(mapOf("A" to 1.0, "B" to 1.0)).getValue("A"), 0.0)
    }

    @Test
    fun `a delivery spike is judged on shares`() {
        val head = "SYMBOL, SERIES, DATE1, PREV_CLOSE, OPEN_PRICE, HIGH_PRICE, LOW_PRICE, LAST_PRICE, CLOSE_PRICE, AVG_PRICE, TTL_TRD_QNTY, TURNOVER_LACS, NO_OF_TRADES, DELIV_QTY, DELIV_PER\n"
        val d = LocalDate.of(2026, 12, 24)
        val one = DeliveryHistory.parse(head + "20MICRONS, EQ, 24-Dec-2026, 169.98, 169.98, 170.50, 165.68, 167.30, 167.17, 167.79, 24684, 41.42, 1121, 17561, 71.14\nX, GB, 24-Dec-2026, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -, -", d)
        assertEquals(setOf("20MICRONS"), one.keys)
        assertEquals(17561.0, one.getValue("20MICRONS").shares, 0.0)
        val usual = List(6) { DeliveryDay(d, 1000.0, 50.0, 100.0, 100.0) }
        assertEquals("heavy buying to hold", DeliveryHistory.spike("A", usual + DeliveryDay(d, 3000.0, 40.0, 104.0, 100.0))!!.read)
        assertEquals("about usual", DeliveryHistory.spike("A", usual + DeliveryDay(d, 900.0, 90.0, 104.0, 100.0))!!.read)
        assertEquals("mostly day trading; do not read it as buying to hold", DeliveryHistory.spike("A", usual + DeliveryDay(d, 30000.0, 4.0, 104.0, 100.0))!!.read)
        assertNull(DeliveryHistory.spike("A", usual.take(3)))
    }

    @Test
    fun `time frames that agree are called aligned`() {
        val up = Confluence.of(bars(400) { 100.0 + it }.mapIndexed { i, b -> b.copy(openTimeMillis = i * 300_000L) }, bars(200) { 100.0 + it })!!
        assertTrue(up.aligned)
        assertEquals("All pointing up", up.verdict)
        assertFalse(Confluence.of(emptyList(), bars(200) { 100.0 + it })!!.aligned)
        assertNull(Confluence.of(emptyList(), bars(10) { 100.0 }))
    }
}
