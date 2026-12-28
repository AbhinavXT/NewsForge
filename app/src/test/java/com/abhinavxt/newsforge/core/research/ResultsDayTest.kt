package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class ResultsDayTest {
    private fun quarter(year: Int, sales: Double?, net: Double?, eps: Double? = null, consolidated: Boolean = true) = QuarterFigures(
        "ITC", LocalDate.of(year, 9, 30), consolidated, LocalDateTime.of(year, 10, 30, 18, 0), sales, null, net, eps,
    )

    private fun field(value: Double?, yours: Boolean) = ForecastField(value?.toString().orEmpty(), value, yours, null, null, -50, 100)

    private fun forecast(growth: ForecastField, margin: ForecastField?, lender: Boolean = false) =
        Forecast(lender, null, null, 5, growth, margin, field(null, false), null, null, null)

    @Test
    fun `sets each figure beside last year's`() {
        val day = ResultFigures.compare(quarter(2026, 108.0, 20.6), quarter(2025, 100.0, 20.0))
        assertEquals(listOf("Sales", "Operating profit", "Net profit", "EPS"), day.lines.map { it.label })
        assertEquals(8.0, day.lines[0].growthPct!!, 0.001)
        assertNull(day.lines[1].now)
        assertNull(day.lines[1].growthPct)
        assertEquals("ITC Q2: sales +8%, net profit +3% on a year ago", ResultFigures.notificationLine(day))
    }

    @Test
    fun `gives words and no percentage across a loss`() {
        fun net(now: Double, then: Double) = ResultFigures.compare(quarter(2026, null, now), quarter(2025, null, then)).lines[2]
        assertEquals("from a loss", net(5.0, -5.0).note)
        assertEquals("to a loss", net(-5.0, 5.0).note)
        assertEquals("a smaller loss", net(-2.0, -5.0).note)
        assertEquals("a bigger loss", net(-8.0, -5.0).note)
        assertEquals("the same loss", net(-5.0, -5.0).note)
        assertEquals("from nothing", net(5.0, 0.0).note)
        assertNull(net(-5.0, 5.0).growthPct)
        assertNull(net(5.0, -5.0).growthPct)
    }

    @Test
    fun `compares only the same quarter a year before on the same basis`() {
        assertNull(ResultFigures.compare(quarter(2026, 1.0, 1.0), quarter(2025, 1.0, 1.0, consolidated = false)).yearAgo)
        assertNull(ResultFigures.compare(quarter(2026, 1.0, 1.0), quarter(2024, 1.0, 1.0)).yearAgo)
        val alone = ResultFigures.compare(quarter(2026, 1.0, 1.0), null)
        assertNull(alone.lines[0].then)
        assertEquals("ITC Q2: results filed", ResultFigures.notificationLine(alone))
    }

    @Test
    fun `restates last year's earnings a share for a bonus between the filings`() {
        val bonus = PriceEvent("ITC", LocalDate.of(2026, 6, 1), PriceAction.BONUS, 0.5)
        val old = bonus.copy(exDate = LocalDate.of(2025, 6, 1))
        val eps = ResultFigures.compare(quarter(2026, null, null, 6.0), quarter(2025, null, null, 10.0), events = listOf(bonus, old)).lines[3]
        assertEquals(5.0, eps.then!!, 0.001)
        assertEquals(20.0, eps.growthPct!!, 0.001)
        assertEquals("year ago adjusted for a split or bonus", eps.note)
    }

    @Test
    fun `does not restate a year ago that came from elsewhere, already restated`() {
        val bonus = PriceEvent("ITC", LocalDate.of(2026, 6, 1), PriceAction.BONUS, 0.5)
        val then = quarter(2025, null, null, 5.0).copy(source = "Screener")
        val eps = ResultFigures.compare(quarter(2026, null, null, 6.0), then, events = listOf(bonus)).lines[3]
        assertEquals(5.0, eps.then!!, 0.001)
        assertNull(eps.note)
    }

    @Test
    fun `calls a lender's first line revenue`() {
        val day = ResultFigures.compare(quarter(2026, 108.0, 20.0).copy(lender = true), quarter(2025, 100.0, 20.0))
        assertEquals("Revenue", day.lines[0].label)
        assertEquals("ITC Q2: revenue +8%, net profit 0% on a year ago", ResultFigures.notificationLine(day))
        val typed = ResultFigures.vsForecast(day, forecast(field(10.0, true), null))
        assertEquals(8.0, typed.single().actual!!, 0.001)
    }

    @Test
    fun `says why a lender's profit growth has no percentage`() {
        val lender = forecast(field(10.0, true), null, lender = true)
        val check = ResultFigures.compare(quarter(2026, null, 5.0), quarter(2025, null, -5.0), lender).vsForecast.single()
        assertNull(check.actual)
        assertTrue(check.text.startsWith("From a loss this quarter on a year ago; you assumed 10% a year."))
    }

    @Test
    fun `checks only what the reader typed`() {
        val now = quarter(2026, 200.0, 30.0)
        val then = quarter(2025, 160.0, 20.0)
        assertTrue(ResultFigures.compare(now, then, forecast(field(12.0, false), field(18.0, false))).vsForecast.isEmpty())
        val both = ResultFigures.compare(now, then, forecast(field(12.0, true), field(18.0, true))).vsForecast
        assertEquals(listOf("Sales growth", "Net margin"), both.map { it.label })
        assertEquals(25.0, both[0].actual!!, 0.001)
        assertEquals(15.0, both[1].actual!!, 0.001)
        assertTrue(both[1].text.startsWith("15% this quarter; you assumed 18%."))
    }

    @Test
    fun `a lender's growth is profit growth, and unknown stays unknown`() {
        val lender = forecast(field(10.0, true), null, lender = true)
        val check = ResultFigures.compare(quarter(2026, 200.0, 30.0), quarter(2025, 100.0, 20.0), lender).vsForecast.single()
        assertEquals("Profit growth", check.label)
        assertEquals(50.0, check.actual!!, 0.001)
        assertNull(ResultFigures.compare(quarter(2026, 200.0, 30.0), null, lender).vsForecast.single().actual)
    }
}
