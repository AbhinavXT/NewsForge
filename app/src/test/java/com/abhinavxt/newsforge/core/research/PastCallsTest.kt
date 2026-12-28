package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class PastCallsTest {
    private val monday = LocalDate.of(2026, 11, 2)
    private val weekdays = generateSequence(monday) { it.plusDays(1) }
        .filter { it.dayOfWeek != DayOfWeek.SATURDAY && it.dayOfWeek != DayOfWeek.SUNDAY }.take(20).toList()
    private val later = millis(monday.plusDays(60))

    @After
    fun noHolidays() {
        MarketClock.holidays = emptySet()
    }

    private fun millis(d: LocalDate, hour: Int = 0) = d.atTime(hour, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
    private fun bar(d: LocalDate, close: Double, open: Double = close) =
        Candle(millis(d), open, maxOf(open, close), minOf(open, close), close, 1.0)

    /** A rupee a session, from 100. */
    private fun bars(days: List<LocalDate> = weekdays) = days.mapIndexed { i, d -> bar(d, 100.0 + i) }
    private val flat = weekdays.map { millis(it) to 25_000.0 }
    private fun mark(day: LocalDate, verdict: Verdict = Verdict.FAVOURABLE, price: Double = 100.0) =
        ScoreMark("ABC", day.toString(), 64, verdict, price)

    private fun one(
        day: LocalDate, bars: List<Candle> = bars(), nifty: List<Pair<Long, Double>> = flat, now: Long = later,
        verdict: Verdict = Verdict.FAVOURABLE, price: Double = 100.0,
    ) = PastCalls.of(listOf(mark(day, verdict, price)), bars, nifty, emptyList(), now).calls.single()

    private fun judged(call: PastCall) = (call.five as FiveSessions.Judged).call
    private fun moved(call: PastCall) = (call.next as NextSession.Moved).movePercent

    @Test
    fun aWeekendMarkStartsFromFridaysClose() {
        val call = one(monday.plusDays(5))
        assertEquals((105.0 / 104 - 1) * 100, moved(call), 1e-9)
        assertEquals((109.0 / 104 - 1) * 100, judged(call).movePercent, 1e-9)
    }

    @Test
    fun aHolidayMarkStartsFromTheCloseBeforeIt() {
        val holiday = monday.plusDays(2)
        MarketClock.holidays = setOf(holiday)
        val call = one(holiday, bars(weekdays - holiday))
        assertEquals((102.0 / 101 - 1) * 100, moved(call), 1e-9)
        assertNull(call.rest)
        assertEquals(false, call.fromOwnClose)
    }

    @Test
    fun aMidSessionMarkWaitsForTheNextSessionToClose() {
        val friday = bar(monday.minusDays(3), 99.0)
        val bars = listOf(friday) + bars(weekdays.take(2))
        // Scored on Monday at eleven: Monday's bar is still forming.
        val during = one(monday, bars.take(2), now = millis(monday, 11))
        assertEquals(NextSession.Pending, during.next)
        assertEquals(FiveSessions.Pending(0), during.five)
        // Tuesday's bar is there but its session is not over.
        val tuesday = one(monday, bars, now = millis(monday.plusDays(1), 11))
        assertEquals(NextSession.Pending, tuesday.next)
        val after = one(monday, bars, now = millis(monday.plusDays(1), 18))
        assertEquals(1.0, moved(after), 1e-9)
        assertEquals(FiveSessions.Pending(1), after.five)
    }

    @Test
    fun pendingWindowsSayHowFarTheyHaveGot() {
        val call = one(monday, bars(weekdays.take(3)), now = millis(weekdays[2], 18))
        assertEquals(FiveSessions.Pending(2), call.five)
    }

    @Test
    fun barsThatStopShortAreNotAWait() {
        val call = one(monday, bars(weekdays.take(1)))
        assertEquals(NextSession.NotInYet, call.next)
        assertEquals(FiveSessions.NotInYet, call.five)
        assertEquals(NextSession.NoPrices, one(monday.minusDays(30)).next)
    }

    @Test
    fun aSplitBetweenTheMarkAndTheCheckIsNotACrash() {
        // Kept at 1000, the bars since restated to a tenth.
        val call = one(monday, price = 1000.0)
        assertEquals(1.0, moved(call), 1e-9)
        assertEquals(true, judged(call).correct)
    }

    @Test
    fun theOpeningGapNeedsASoundOpen() {
        val gapped = listOf(bar(monday, 100.0), bar(weekdays[1], 99.0, open = 97.0))
        assertEquals(-3.0, (one(monday, gapped).next as NextSession.Moved).gapPercent!!, 1e-9)
        val broken = listOf(bar(monday, 100.0), Candle(millis(weekdays[1]), 0.0, 100.0, 98.0, 99.0, 1.0))
        assertNull((one(monday, broken).next as NextSession.Moved).gapPercent)
    }

    @Test
    fun aMissingNiftyDayKeepsTheStocksOwnMove() {
        val call = one(monday, nifty = flat.filterIndexed { i, _ -> i != 5 })
        assertEquals(5.0, (call.five as FiveSessions.NoNifty).movePercent, 1e-9)
        val none = PastCalls.of(listOf(mark(monday)), bars(), emptyList(), emptyList(), later)
        assertTrue(!none.niftyRead && none.pricesRead)
        assertEquals(1.0, moved(none.calls.single()), 1e-9)
    }

    @Test
    fun everyOverlappingMarkIsListedNewestFirstWithScoreChecksVerdict() {
        val marks = weekdays.take(10).mapIndexed { i, d -> mark(d, if (i % 2 == 0) Verdict.STRONG else Verdict.WEAK) }
        val stories = listOf(StoryFact(millis(weekdays[2], 12), "SEBI penalty on ABC", Category.REGULATORY))
        val mine = PastCalls.of(marks, bars(), flat, stories, later).calls
        assertEquals(marks.map { it.day }.reversed(), mine.map { it.mark.day })
        val scoreCheck = PredictionReview.judge(marks, mapOf("ABC" to bars()), flat, mapOf("ABC" to stories), later)
        assertEquals(2, scoreCheck.size)
        for (c in scoreCheck) assertEquals(c, judged(mine.single { it.mark.day == c.mark.day }))
        for (m in marks) {
            val alone = PredictionReview.judge(listOf(m), mapOf("ABC" to bars()), flat, mapOf("ABC" to stories), later).single()
            assertEquals(alone, judged(mine.single { it.mark.day == m.day }))
        }
    }

    @Test
    fun neutralMakesNoCall() {
        val call = judged(one(monday, verdict = Verdict.NEUTRAL))
        assertEquals(0, call.call)
        assertNull(call.correct)
    }

    // ---- The rest of the day scored -------------------------------------------------------

    private val tuesday = weekdays[1]

    /** Monday closes at 412, Tuesday 6% down from it, Wednesday 1.1% up, then on up. */
    private val fall = listOf(412.0, 387.28, 391.54, 396.0, 400.0, 404.0, 408.0, 412.0)
        .mapIndexed { i, c -> bar(weekdays[i], c, open = if (i == 1) 405.0 else c) }

    private fun fromScore(call: PastCall) = call.rest as RestOfDay.FromScore

    @Test
    fun aFallOnTheDayScoredIsShownBesideTheVerdict() {
        val call = one(tuesday, fall, price = 412.0)
        assertEquals(-6.0, fromScore(call).movePercent, 1e-9)
        assertEquals(412.0, fromScore(call).price, 1e-9)
        assertEquals(1.1, moved(call), 0.01)
        assertEquals("Right on the evidence it had", judged(call).why)
        assertTrue(call.restAgainst)
        // For a weak call the same fall is no contradiction.
        assertEquals(false, one(tuesday, fall, price = 412.0, verdict = Verdict.WEAK).restAgainst)
    }

    @Test
    fun aScoreBeforeTheOpenIsOnScaleThoughOutsideTheDaysRange() {
        val gapped = fall.toMutableList().also { it[1] = bar(tuesday, 387.28, open = 390.0) }
        assertEquals(412.0, fromScore(one(tuesday, gapped, price = 413.0)).price - 1, 1e-9)
    }

    @Test
    fun aScoreDuringTheSessionCountsFromItsOwnPrice() {
        assertEquals((387.28 / 400 - 1) * 100, fromScore(one(tuesday, fall, price = 400.0)).movePercent, 1e-9)
    }

    @Test
    fun aSweptScoreHasNothingLeftOfItsDay() {
        val swept = mark(tuesday, price = 387.28).copy(swept = true)
        assertNull(PastCalls.of(listOf(swept), fall, flat, emptyList(), later).calls.single().rest)
    }

    @Test
    fun aSplitShowsTheDaysOwnMove() {
        val call = one(tuesday, fall, price = 4120.0)
        assertEquals(-6.0, (call.rest as RestOfDay.WholeDay).movePercent, 1e-9)
        assertEquals(false, call.restAgainst)
    }

    @Test
    fun aFallBeforeTheScoreIsNotHeldAgainstItAfterASplit() {
        // Kept at 94 after the close, the bars since restated to a tenth.
        val split = listOf(bar(monday, 10.0), bar(tuesday, 9.4))
        val call = one(tuesday, split, price = 94.0)
        assertEquals(-6.0, (call.rest as RestOfDay.WholeDay).movePercent, 1e-9)
        assertEquals(false, call.restAgainst)
    }

    @Test
    fun aPriceARoundingAboveTheHighIsStillThatDays() {
        val bars = listOf(bar(monday, 100.0), Candle(millis(tuesday), 104.0, 108.0499, 101.0, 103.0, 1.0))
        assertEquals(-4.7, fromScore(one(tuesday, bars, price = 108.05)).movePercent, 0.05)
    }

    @Test
    fun anUnfinishedDayIsSaidToBeUnfinished() {
        val call = one(tuesday, fall.take(2), price = 412.0, now = millis(tuesday, 11))
        assertEquals(RestOfDay.Pending, call.rest)
        assertEquals(false, call.restAgainst)
    }

    // ---- Holes and late bars ----------------------------------------------------------------

    @Test
    fun aMissingDayIsNotReadAsTheNextSession() {
        val holed = bars(weekdays - tuesday)
        val call = one(monday, holed)
        assertEquals(NextSession.Missing, call.next)
        assertTrue((call.five as FiveSessions.Judged).dayMissing)
        // The mark's own day missing: nothing to count the next session from.
        val own = one(tuesday, holed)
        assertEquals(NextSession.Missing, own.next)
        assertEquals(RestOfDay.Missing, own.rest)
        assertEquals(false, (one(monday).five as FiveSessions.Judged).dayMissing)
    }

    @Test
    fun aHolidayTheListMissesIsKnownFromTheNifty() {
        val holiday = weekdays[2]
        val bars = bars(weekdays - holiday)
        val nifty = flat.filterIndexed { i, _ -> i != 2 }
        val before = one(tuesday, bars, nifty)
        assertEquals((102.0 / 101 - 1) * 100, moved(before), 1e-9)
        assertEquals(false, (before.five as FiveSessions.Judged).dayMissing)
        val on = one(holiday, bars, nifty)
        assertNull(on.rest)
        assertTrue(on.next is NextSession.Moved)
        // With the Nifty holding that day, it is the stock's price that is missing.
        assertEquals(NextSession.Missing, one(tuesday, bars).next)
    }

    @Test
    fun aSpecialWeekendSessionIsTheNextSession() {
        val friday = weekdays[4]
        val special = bars((weekdays + friday.plusDays(1)).sorted())
        assertEquals((105.0 / 104 - 1) * 100, moved(one(friday, special)), 1e-9)
    }

    @Test
    fun barsThatHaveNotCaughtUpAreNotAWaitOrAHole() {
        // Scored Monday, Tuesday over, the bars still ending on Monday.
        val call = one(monday, bars(weekdays.take(1)), now = millis(tuesday, 18))
        assertEquals(NextSession.NotInYet, call.next)
        assertEquals(FiveSessions.NotInYet, call.five)
        assertEquals(RestOfDay.NotInYet, one(tuesday, bars(weekdays.take(1)), now = millis(tuesday, 18)).rest)
    }

    @Test
    fun scoresOnTooLittleDataAreNotCalledNoScore() {
        val past = PastCalls.of(listOf(mark(monday, Verdict.UNKNOWN)), bars(), flat, emptyList(), later)
        assertTrue(past.calls.isEmpty() && past.onlyUnknown)
        assertEquals(false, PastCalls.of(emptyList(), bars(), flat, emptyList(), later).onlyUnknown)
    }
}
