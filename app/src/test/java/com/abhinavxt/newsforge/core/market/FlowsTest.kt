package com.abhinavxt.newsforge.core.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import kotlin.math.sin

class FlowsTest {
    @Test
    fun readsNseRowsIntoADay() {
        // As fiidiiTradeReact sent it on 23 Dec 2026.
        val flows = listOf(InstitutionalFlow("DII", 160.5, "23-Dec-2026"), InstitutionalFlow("FII/FPI", 14.33, "23-Dec-2026"))
        val d = FlowHistory.day(flows)!!
        assertEquals(LocalDate.of(2026, 12, 23), d.date)
        assertEquals(14.33, d.fii, 1e-9)
        assertEquals(160.5, d.dii, 1e-9)
        assertNull(FlowHistory.day(flows.take(1)))
    }

    @Test
    fun streaksAndSums() {
        val start = LocalDate.of(2026, 12, 1)
        val days = listOf(-100.0, 50.0, 60.0, 70.0, 80.0, 90.0).mapIndexed { i, f -> FlowDay(start.plusDays(i.toLong()), f, -f) }
        val s = FlowHistory.summary(days)
        assertEquals(5, s.fiiStreak)
        assertEquals(-5, s.diiStreak)
        assertEquals(350.0, s.fii5!!, 1e-9)
        assertNull(s.fii20)
    }

    @Test
    fun mergeReplacesTheSameDayAndRoundTrips() {
        val d = LocalDate.of(2026, 12, 23)
        val merged = FlowHistory.merge(listOf(FlowDay(d, 1.0, 2.0)), FlowDay(d, 3.0, 4.0))
        assertEquals(listOf(FlowDay(d, 3.0, 4.0)), merged)
        assertEquals(merged, FlowHistory.decode(FlowHistory.encode(merged)))
    }

    @Test
    fun aSectorPullingAheadIsStrongerThanTheMarket() {
        val day = 86_400_000L
        val bench = (0 until 250).map { it * day to 100.0 + sin(it / 10.0) }
        // Steady 0.3% a day better than the market over the last month.
        val sector = bench.mapIndexed { i, (t, c) -> t to c * if (i > 220) 1.003.let { r -> Math.pow(r, (i - 220).toDouble()) } else 1.0 }
        val r = Rotation.of("NIFTY IT", "IT", sector, bench)
        assertNotNull(r)
        assertEquals(true, r!!.now.ratio > 100)
        assertEquals(true, r.quadrant == Quadrant.LEADING || r.quadrant == Quadrant.WEAKENING)
        // And one falling behind sits left of centre.
        val laggard = Rotation.of("NIFTY X", "X", bench.mapIndexed { i, (t, c) -> t to c * if (i > 220) Math.pow(0.997, (i - 220).toDouble()) else 1.0 }, bench)!!
        assertEquals(true, laggard.now.ratio < 100)
        assertEquals(Rotation.TRAIL, r.trail.size)
    }
}
