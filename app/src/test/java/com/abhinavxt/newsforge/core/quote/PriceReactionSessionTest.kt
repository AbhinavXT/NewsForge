package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a previous-close figure is called, by when the story broke and when it is read. */
class PriceReactionSessionTest {

    @After
    fun noHolidays() {
        MarketClock.holidays = emptySet()
    }

    private val tuesday = LocalDate.of(2026, 12, 29)

    private fun at(hour: Int, minute: Int = 0, day: LocalDate = tuesday) =
        day.atTime(hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private fun basis(published: Long, now: Long) =
        PriceReaction.of("BEL", emptyList(), published, lastPrice = 412.0, previousClose = 400.0, nowMillis = now)?.basis

    @Test
    fun aStoryFromTheOpenSessionIsTodaysMove() {
        assertEquals(ReactionBasis.TODAY, basis(at(11), at(11, 5)))
        assertEquals(ReactionBasis.TODAY, basis(at(9, 15), at(15, 29)))
    }

    @Test
    fun beforeTheOpenItIsTheClose() {
        assertEquals(ReactionBasis.PREVIOUS_CLOSE, basis(at(8), at(9, 14)))
    }

    @Test
    fun anOlderStoryReadDuringTheSessionKeepsTheClose() {
        assertEquals(ReactionBasis.PREVIOUS_CLOSE, basis(at(9, 14), at(11)))
        assertEquals(ReactionBasis.PREVIOUS_CLOSE, basis(at(14, day = tuesday.minusDays(1)), at(11)))
    }

    @Test
    fun fromTheBellOnItIsTheClose() {
        assertEquals(ReactionBasis.PREVIOUS_CLOSE, basis(at(15, 20), at(15, 30)))
        assertEquals(ReactionBasis.PREVIOUS_CLOSE, basis(at(15, 40), at(15, 45)))
    }

    @Test
    fun weekendsAndHolidaysHaveNoSession() {
        val saturday = LocalDate.of(2027, 1, 2)
        assertEquals(ReactionBasis.PREVIOUS_CLOSE, basis(at(11, day = saturday), at(11, 5, saturday)))
        MarketClock.holidays = setOf(tuesday)
        assertEquals(ReactionBasis.PREVIOUS_CLOSE, basis(at(11), at(11, 5)))
    }
}
