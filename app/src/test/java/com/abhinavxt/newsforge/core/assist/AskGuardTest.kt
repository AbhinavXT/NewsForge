package com.abhinavxt.newsforge.core.assist

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Technicals
import com.abhinavxt.newsforge.core.scan.EventGaps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AskGuardTest {

    private val dates = generateSequence(LocalDate.of(2026, 12, 24)) { it.minusDays(1) }
        .filter(MarketClock::isTradingDay).take(300).toList().reversed()
    private val exDate = dates[dates.size - 10]

    /** 100 before a 1:4 bonus and 80 from it: nobody lost anything. */
    private val bars = dates.map { d ->
        val p = if (d < exDate) 100.0 else 80.0
        Candle(MarketClock.closeMillis(d), p, p, p, p, 1.0)
    }
    private val event = PriceEvent("X", exDate, PriceAction.BONUS, 0.8)

    @Test
    fun `a bonus is named instead of read as a fall`() {
        val gaps = EventGaps.of("X", bars) { _, from, to -> listOf(event).filter { it.exDate in from..to } }
        val (t, note) = AskContext.guarded(Technicals.from(bars)!!, bars, gaps)
        assertEquals(listOf("1W"), t.returns.keys.toList())
        assertNull(t.belowHighPercent)
        assertTrue(note!!, note.startsWith("Left out: 1M return, 3M return, 6M return, 1Y return, 52-week high, because of the bonus on "))
    }

    @Test
    fun `nothing is hidden without an event, and an unchecked fall is said`() {
        val t = Technicals.from(bars)!!
        assertEquals(t to null, AskContext.guarded(t, bars, EventGaps.NONE))
        val (same, note) = AskContext.guarded(t, bars, EventGaps.of("X", bars, null))
        assertEquals(t, same)
        assertEquals("A fall in the past year was not checked for a bonus.", note)
    }
}
