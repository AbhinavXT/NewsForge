package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.strategy.Flip
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** Where an alert or a strategy stood, worked out again on repaired bars. */
class RebaseTest {
    private val today = LocalDate.of(2026, 3, 11)

    private fun bars(vararg closes: Double) = closes.mapIndexed { i, c ->
        val day = today.minusDays((closes.size - 1 - i).toLong())
        Candle(day.atTime(9, 15).atZone(MarketClock.ZONE).toInstant().toEpochMilli(), c, c, c, c, 1.0)
    }

    private fun alert(held: Boolean?) = IndicatorAlert("1", "AAA", "", "close > 105", lastHeld = held)

    @Test fun `an alert's side is that of the session before`() {
        // Held before today on the right bars: today's "yes" is no news.
        assertEquals(true, IndicatorAlerts.rebased(alert(false), bars(100.0, 110.0, 120.0), null, today).lastHeld)
        // It did not: today's "yes" rings.
        assertEquals(false, IndicatorAlerts.rebased(alert(true), bars(100.0, 100.0, 120.0), null, today).lastHeld)
        // Never judged stays so, and one that fired today keeps its answer.
        assertNull(IndicatorAlerts.rebased(alert(null), bars(100.0, 110.0, 120.0), null, today).lastHeld)
        val fired = alert(true).copy(lastFiredMillis = bars(1.0).single().openTimeMillis)
        assertEquals(fired, IndicatorAlerts.rebased(fired, bars(100.0, 100.0, 100.0), null, today))
        // Too little history to tell: skipped once.
        assertNull(IndicatorAlerts.rebased(alert(true), bars(120.0), null, today).lastHeld)
    }

    @Test fun `a strategy stands where the right bars put it at the close it was last judged on`() {
        val watched = Watched(Strategy.entries.first(), Strategy.entries.first().params.map { it.default })
        val closes = DoubleArray(300) { 100.0 + it }
        val right = bars(*closes)
        val holds = watched.strategy.positions(right, watched.params).last()
        val states = Flip.rebased(mapOf("AAA|${watched.key}" to !holds, "BBB|${watched.key}" to true), listOf(watched), "AAA", right)
        assertEquals(mapOf("AAA|${watched.key}" to holds, "BBB|${watched.key}" to true), states)
    }
}
