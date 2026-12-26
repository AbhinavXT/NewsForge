package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.ListAnswers
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class NewIndicatorAlertTest {

    private val daily = (1..5).map { Candle(it * 86_400_000L, 100.0, 101.0, 99.0, 100.0 + it, 1_000.0) }

    private fun make(formula: String, frame: Timeframe = Timeframe.DAY, label: String = "") =
        newIndicatorAlert("BEL", label, formula, false, frame, daily, emptyList(), emptyList(), 1_000_000_000L)

    @Test
    fun `it starts from today's state`() {
        val alert = make("CLOSE > 103").getOrThrow()
        assertEquals("ind-1000000000", alert.id)
        assertEquals("close > 103", alert.formula)
        assertEquals("close > 103", alert.label)
        assertEquals(true, alert.lastHeld)
        // Too few bars: a daily alert starts from "no", a shorter one from unknown.
        assertEquals(false, make("rsi(14) > 70").getOrThrow().lastHeld)
        assertNull(make("rsi(14) > 70", Timeframe.M15).getOrThrow().lastHeld)
    }

    @Test
    fun `an unnamed alert reads back as typed`() {
        val alert = make("price < 699").getOrThrow()
        assertEquals("close < 699", alert.formula)
        assertEquals("price < 699", alert.label)
    }

    @Test
    fun `an unnamed alert too long to keep as typed is still not named`() {
        val alert = make("price < 699 and rsi(14) < 30 and volratio(20) > 1.5 and price > sma(50)").getOrThrow()
        assertEquals(alert.formula.take(60), alert.label)
        assertFalse(ListAnswers.listedIndicator(alert).named)
    }

    @Test
    fun `a formula that cannot be an alert gives its reason`() {
        assertEquals("Company facts work in scans, not in price alerts", make("pe < 20").exceptionOrNull()?.message)
        assertEquals(true, make("nonsense > 1").isFailure)
    }
}
