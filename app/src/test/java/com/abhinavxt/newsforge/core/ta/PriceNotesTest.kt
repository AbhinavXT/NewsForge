package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class PriceNotesTest {

    private fun day(d: Int) = LocalDate.of(2025, 8, d)

    private fun bar(d: Int, hour: Int = 0) = Candle(
        day(d).atStartOfDay(MarketClock.ZONE).plusHours(hour.toLong()).toInstant().toEpochMilli(), 1.0, 1.0, 1.0, 1.0, 1.0,
    )

    private fun event(d: Int, action: PriceAction = PriceAction.BONUS) = PriceEvent("X", day(d), action)

    // Mon 11 to Fri 15, then Mon 18.
    private val daily = listOf(11, 12, 13, 14, 15, 18).map { bar(it) }

    private fun indices(bars: List<Candle>, frame: Timeframe, vararg events: PriceEvent) =
        PriceNotes.place(bars, events.toList(), frame).map { it.index }

    @Test
    fun theExDateOrTheNextSession() {
        assertEquals(listOf(1), indices(daily, Timeframe.DAY, event(12)))
        // Saturday the 16th: Monday's bar.
        assertEquals(listOf(5), indices(daily, Timeframe.DAY, event(16)))
        // No bar stored that day: the next one.
        assertEquals(listOf(2), indices(daily - daily[2], Timeframe.DAY, event(13)).map { it })
    }

    @Test
    fun nothingOutsideTheBars() {
        assertEquals(emptyList<Int>(), indices(daily, Timeframe.DAY, event(8), event(19)))
        assertEquals(emptyList<Int>(), indices(emptyList(), Timeframe.DAY, event(12)))
    }

    @Test
    fun intradayMarksTheDaysFirstBar() {
        val bars = listOf(bar(11, 9), bar(11, 10), bar(12, 9), bar(12, 10))
        assertEquals(listOf(2), indices(bars, Timeframe.M5, event(12)))
    }

    @Test
    fun weeklyAndMonthlyBarsHoldTheirDays() {
        val weekly = listOf(bar(4), bar(11), bar(18))
        assertEquals(listOf(1), indices(weekly, Timeframe.WEEK, event(14)))
        // A weekend ex-date belongs to the next week.
        assertEquals(listOf(2), indices(weekly, Timeframe.WEEK, event(16)))
        assertEquals(emptyList<Int>(), indices(weekly, Timeframe.WEEK, event(25)))
        assertEquals(listOf(0), indices(listOf(bar(1)), Timeframe.MONTH, event(20)))
    }

    @Test
    fun twoEventsOnOneDayShareANote() {
        val note = PriceNotes.place(daily, listOf(event(12, PriceAction.SPLIT), event(12)), Timeframe.DAY).single()
        assertEquals("Bonus + Split", note.mark)
        assertEquals("Bonus issue and stock split, 12 Aug: a price jump that day may come from this, not from trading", note.text(day(20)))
        assertEquals(
            "Rights issue, 12 Aug 2025: a price jump that day may come from this, not from trading",
            PriceNote(0, day(12), listOf(PriceAction.RIGHTS)).text(LocalDate.of(2026, 1, 1)),
        )
    }
}
