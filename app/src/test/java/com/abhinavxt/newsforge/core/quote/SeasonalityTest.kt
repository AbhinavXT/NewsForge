package com.abhinavxt.newsforge.core.quote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SeasonalityTest {
    private val ist = ZoneId.of("Asia/Kolkata")

    private fun bars(days: Int, ret: (LocalDate) -> Double): List<Candle> {
        var d = LocalDate.of(2024, 1, 1)
        var close = 100.0
        val out = ArrayList<Candle>()
        while (out.size < days) {
            if (d.dayOfWeek.value <= 5) {
                close *= 1 + ret(d) / 100
                out += Candle(d.atTime(9, 15).atZone(ist).toInstant().toEpochMilli(), close, close, close, close, 1.0)
            }
            d = d.plusDays(1)
        }
        return out
    }

    @Test
    fun findsAMondayHabit() {
        val r = Seasonality.of(bars(400) { if (it.dayOfWeek.value == 1) 1.0 else if (it.dayOfMonth % 2 == 0) 0.2 else -0.2 })!!
        val mon = r.weekdays.first { it.label == "Mon" }
        assertEquals(1.0, mon.mean, 1e-6)
        assertEquals(1.0, mon.upShare, 1e-9)
        assertTrue(r.weekdays.size == 5)
    }

    @Test
    fun expiryRuleChangesToTuesdayInSeptember2025() {
        assertEquals(LocalDate.of(2025, 8, 28), Seasonality.monthlyExpiry(LocalDate.of(2025, 8, 1)))
        assertEquals(LocalDate.of(2025, 9, 30), Seasonality.monthlyExpiry(LocalDate.of(2025, 9, 1)))
    }

    @Test
    fun followThroughAfterBigDays() {
        // Every 20th session jumps 6% and the next five drift up 0.5% each.
        var i = 0
        val r = Seasonality.of(bars(400) { i++; when { i % 20 == 0 -> 6.0; i % 20 in 1..5 -> 0.5; i % 2 == 0 -> 0.3; else -> -0.3 } })!!
        val up = r.afterBigUp
        assertNotNull(up)
        assertTrue(up!!.next5 > 2.0)
        assertEquals(1.0, up.continued, 1e-9)
    }

    @Test
    fun tooLittleHistoryIsNull() {
        assertNull(Seasonality.of(bars(30) { 0.1 }))
    }
}
