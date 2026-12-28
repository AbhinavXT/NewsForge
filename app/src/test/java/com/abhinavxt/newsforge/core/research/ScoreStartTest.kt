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

/** Where a kept score's five sessions are counted from. */
class ScoreStartTest {
    private val monday = LocalDate.of(2026, 11, 2)
    private val weekdays = generateSequence(monday) { it.plusDays(1) }
        .filter { it.dayOfWeek != DayOfWeek.SATURDAY && it.dayOfWeek != DayOfWeek.SUNDAY }.take(14).toList()
    private val tuesday = weekdays[1]
    private val later = millis(monday.plusDays(60))

    @After
    fun noHolidays() {
        MarketClock.holidays = emptySet()
    }

    private fun millis(d: LocalDate, hour: Int = 0, minute: Int = 0) =
        d.atTime(hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private fun series(closes: List<Double>, days: List<LocalDate> = weekdays) =
        closes.mapIndexed { i, c -> Candle(millis(days[i]), c, c + 0.0, c, c, 1.0) }

    /** Monday 412, Tuesday 6% down with a day's range up to 412, Wednesday 1.1% up, 404 by the window's end. */
    private val fall = series(listOf(412.0, 387.28, 391.54, 394.0, 397.0, 400.0, 404.0, 405.0))
        .toMutableList().also { it[1] = Candle(millis(weekdays[1]), 405.0, 412.0, 385.0, 387.28, 1.0) }

    /** The Nifty moves every day, so a mismatched stretch shows. */
    private val nifty = weekdays.mapIndexed { i, d -> millis(d) to 25_000.0 + 100 * i }

    private fun mark(
        at: Long = 0, price: Double = 412.0, day: LocalDate = tuesday, level: Double? = null, swept: Boolean = false,
    ) = ScoreMark("ABC", day.toString(), 64, Verdict.FAVOURABLE, price, swept = swept, pricedAtMillis = at, nifty = level)

    private fun judge(
        mark: ScoreMark, bars: List<Candle> = fall, index: List<Pair<Long, Double>> = nifty, stories: List<StoryFact> = emptyList(),
    ) = PredictionReview.judge(listOf(mark), mapOf("ABC" to bars), index, mapOf("ABC" to stories), later).single()

    private fun percent(from: Double, to: Double) = (to / from - 1) * 100

    private fun assertFrom(call: JudgedCall, from: CountedFrom, price: Double, level: Double, end: Int = 6, endPrice: Double = 404.0) {
        assertEquals(from, call.countedFrom)
        assertEquals(percent(price, endPrice), call.movePercent, 1e-9)
        assertEquals(percent(price, endPrice) - percent(level, nifty[end].second), call.excessPercent, 1e-9)
    }

    @Test
    fun aScoreBeforeTheOpenCountsTheFallOfThatDay() {
        val early = judge(mark(at = millis(tuesday, 8, 30)))
        assertFrom(early, CountedFrom.SCORE, 412.0, 25_000.0)
        assertEquals(false, early.correct)
        // The same mark without its time, as older ones are, starts after the fall.
        val old = judge(mark())
        assertFrom(old, CountedFrom.DAY_CLOSE, 387.28, 25_100.0)
        assertEquals(true, old.correct)
    }

    @Test
    fun afterCloseScoresCountFromThatDaysClose() {
        assertFrom(judge(mark(at = millis(tuesday, 15, 30), price = 387.28)), CountedFrom.DAY_CLOSE, 387.28, 25_100.0)
        val swept = mark(at = millis(tuesday, 8, 30), price = 387.28, swept = true)
        assertFrom(judge(swept), CountedFrom.DAY_CLOSE, 387.28, 25_100.0)
    }

    @Test
    fun aScoreDuringTheSessionCountsFromItsPriceAgainstTheNiftyOfThatMoment() {
        val at = millis(tuesday, 10, 15)
        assertFrom(judge(mark(at, price = 400.0, level = 25_300.0)), CountedFrom.SCORE, 400.0, 25_300.0)
        // No Nifty level, or a price the bars no longer hold: both from the day's close.
        assertFrom(judge(mark(at, price = 400.0)), CountedFrom.DAY_CLOSE, 387.28, 25_100.0)
        assertFrom(judge(mark(at, price = 4000.0, level = 25_300.0)), CountedFrom.DAY_CLOSE, 387.28, 25_100.0)
    }

    @Test
    fun aPriceOffTheLastCloseBeforeTheOpenFallsBackToTheDaysClose() {
        // A split since: kept at 4120, the bars restated to a tenth.
        assertFrom(judge(mark(millis(tuesday, 8, 30), price = 4120.0)), CountedFrom.DAY_CLOSE, 387.28, 25_100.0)
        // A hole where the session before should be.
        val day = weekdays[2]
        val holed = judge(mark(millis(day, 8, 30), price = 412.0, day = day), fall - fall[1])
        assertEquals(CountedFrom.DAY_CLOSE, holed.countedFrom)
    }

    @Test
    fun weekendAndHolidayScoresCountFromTheCloseBefore() {
        val saturday = monday.plusDays(5)
        val bars = series(List(14) { 100.0 + it })
        val weekend = judge(mark(millis(saturday, 11), price = 104.0, day = saturday, level = 1.0), bars)
        assertFrom(weekend, CountedFrom.SCORE, 104.0, 25_400.0, end = 9, endPrice = 109.0)
        assertEquals(CountedFrom.CLOSE_BEFORE, judge(mark(price = 1040.0, day = saturday), bars).countedFrom)

        val holiday = weekdays[2]
        MarketClock.holidays = setOf(holiday)
        val shut = judge(
            mark(millis(holiday, 11), price = 101.0, day = holiday, level = 1.0),
            bars.filterIndexed { i, _ -> i != 2 }, nifty.filterIndexed { i, _ -> i != 2 },
        )
        assertEquals(CountedFrom.SCORE, shut.countedFrom)
        assertEquals(percent(101.0, 107.0), shut.movePercent, 1e-9)
    }

    @Test
    fun aWindowNeverStartsInsideTheOneBeforeIt() {
        val bars = series(List(14) { 100.0 })
        val first = mark(price = 100.0, day = monday)
        val end = weekdays[5]
        fun days(second: ScoreMark) =
            PredictionReview.judge(listOf(first, second), mapOf("ABC" to bars), nifty, emptyMap(), later).map { it.mark.day }
        assertEquals(2, days(mark(price = 100.0, day = end)).size)
        assertEquals(1, days(mark(millis(end, 8, 30), price = 100.0, day = end)).size)
        assertEquals(1, days(mark(millis(end, 11), price = 100.0, day = end, level = 25_000.0)).size)
    }

    @Test
    fun pastCallsAgreeWithScoreCheck() {
        val marks = listOf(
            mark(millis(tuesday, 8, 30)),
            mark(millis(tuesday, 10, 15), price = 400.0, level = 25_300.0),
            mark(millis(tuesday, 10, 15), price = 400.0),
            mark(millis(tuesday, 16), price = 387.28),
            mark(),
        )
        for (m in marks) {
            val row = PastCalls.of(listOf(m), fall, nifty, emptyList(), later).calls.single()
            val call = judge(m)
            assertEquals(call, (row.five as FiveSessions.Judged).call)
            assertEquals(call.countedFrom, row.countedFrom)
        }
    }

    @Test
    fun aFallInsideTheCountedStretchIsNotHeldAgainstTheRowTwice() {
        fun row(m: ScoreMark, bars: List<Candle> = fall, now: Long = later) =
            PastCalls.of(listOf(m), bars, nifty, emptyList(), now).calls.single()
        val early = row(mark(millis(tuesday, 8, 30)))
        assertTrue(early.rest is RestOfDay.FromScore)
        assertEquals(false, early.restAgainst)
        assertTrue(row(mark()).restAgainst)
        // Before the day's bar is in, only a score from before the bell knows where it counts from.
        assertEquals(CountedFrom.SCORE, row(mark(millis(tuesday, 8, 30)), fall.take(1), millis(tuesday, 11)).countedFrom)
        assertNull(row(mark(millis(tuesday, 10), level = 25_000.0), fall.take(1), millis(tuesday, 11)).countedFrom)
    }

    @Test
    fun newsCountsFromWhenTheScoreWasGiven() {
        fun news(hour: Int, m: ScoreMark) =
            judge(m, stories = listOf(StoryFact(millis(tuesday, hour), "SEBI penalty on ABC", Category.REGULATORY))).headline
        val early = mark(millis(tuesday, 8, 30))
        assertNull(news(8, early))
        assertEquals("SEBI penalty on ABC", news(9, early))
        // With the time not known, or after the sweep, the close.
        assertNull(news(12, mark()))
        assertNull(news(12, mark(millis(tuesday, 8, 30), swept = true)))
    }

    @Test
    fun theTimeAndTheNiftyAreKeptAsFlags() {
        val full = mark(millis(tuesday, 10), level = 25_312.45, swept = true).copy(complete = true, pillars = mapOf(Pillar.TREND to 60))
        for (m in listOf(full, mark(millis(tuesday, 8, 30)), mark())) {
            val line = ScoreLedger.encode(listOf(m))
            assertEquals(listOf(m), ScoreLedger.decode(line))
            // What v1.27.0 asks of a line.
            assertTrue(line.split('|').size in 5..7)
        }
        val flags = ScoreLedger.encode(listOf(full)).split('|')[6].split(',')
        assertTrue("full" in flags && "close" in flags)
        val old = ScoreLedger.decode("ABC|2026-11-03|64|FAVOURABLE|412.00||full,close").single()
        assertEquals(0L, old.pricedAtMillis)
        assertNull(old.nifty)
    }

    @Test
    fun onlyANiftyOfTheSameMomentIsKept() {
        val at = millis(tuesday, 11)
        assertEquals(25_000.0, ScoreLedger.niftyBeside(at, 25_000.0, at - 4 * 60_000)!!, 0.0)
        assertNull(ScoreLedger.niftyBeside(at, 25_000.0, at - 6 * 60_000))
        assertNull(ScoreLedger.niftyBeside(at, 25_000.0, at + 6 * 60_000))
        assertNull(ScoreLedger.niftyBeside(millis(tuesday, 9, 16), 25_000.0, millis(tuesday, 9, 14)))
        assertNull(ScoreLedger.niftyBeside(0, 25_000.0, 0))
        assertNull(ScoreLedger.niftyBeside(at, null, at))
    }

    @Test
    fun theBandTableDoesNotReadASplitAsACrash() {
        val bars = series(List(8) { 100.0 + it })
        val report = ScoreLedger.report(listOf(mark(price = 1010.0)), mapOf("ABC" to bars))
        assertEquals(percent(101.0, 106.0), report.all.average5!!, 1e-9)
    }

    // ---- Two marks a day -----------------------------------------------------------------

    private fun shown(hour: Int, minute: Int = 0, score: Int = 64, complete: Boolean = false, day: LocalDate = tuesday) =
        mark(millis(day, hour, minute), day = day).copy(score = score, complete = complete, givenAtMillis = millis(day, hour, minute))

    private fun swept(score: Int = 40, day: LocalDate = tuesday) =
        mark(millis(day, 18), price = 387.28, day = day).copy(score = score, verdict = Verdict.WEAK)

    private fun record(vararg steps: Pair<ScoreMark, Boolean>) =
        steps.fold(emptyList<ScoreMark>()) { held, (m, afterClose) -> ScoreLedger.record(held, listOf(m), afterClose) }

    private fun judged(marks: List<ScoreMark>) =
        PredictionReview.judge(marks, mapOf("ABC" to fall), nifty, emptyMap(), later)

    @Test
    fun theSweepLeavesTheMorningScoreAndItIsTheOneJudged() {
        val kept = record(shown(8, 30) to false, swept() to true)
        assertEquals(listOf(64, 40), kept.map { it.score })
        val call = judged(kept).single()
        assertEquals(64, call.mark.score)
        assertEquals(false, call.correct)
        // Stored order is no matter, and the next day's mark waits for the window.
        assertEquals(64, judged(kept.reversed() + shown(8, 30, day = weekdays[2])).single().mark.score)
        assertEquals(kept, ScoreLedger.decode(ScoreLedger.encode(kept)))
        assertTrue(ScoreLedger.encode(kept).lines().all { it.split('|').size in 5..7 })
    }

    @Test
    fun aLaterScoreTheSameDayDoesNotReplaceTheFirstUnlessItWasPartial() {
        assertEquals(listOf(64), record(shown(8, 30) to false, shown(11, score = 50) to false).map { it.score })
        val full = record(shown(8, 30) to false, shown(11, score = 50, complete = true) to false)
        assertEquals(listOf(50), full.map { it.score })
        assertEquals(full, ScoreLedger.record(full, listOf(shown(12, score = 70, complete = true))))
        assertEquals(full, ScoreLedger.record(full, listOf(shown(12, score = 70))))
    }

    @Test
    fun aScoreAfterTheCloseTakesTheOtherPlaceAsBefore() {
        val kept = record(shown(8, 30) to false, shown(16, score = 55) to false)
        assertEquals(listOf(64, 55), kept.map { it.score })
        assertEquals(listOf(64, 57), ScoreLedger.record(kept, listOf(shown(17, score = 57))).map { it.score })
        assertEquals(listOf(64, 40), ScoreLedger.record(kept, listOf(swept()), afterClose = true).map { it.score })
        // With nothing before the close, the sweep replaces it, and a sweep alone stands.
        assertEquals(listOf(40), record(shown(16) to false, swept() to true).map { it.score })
        assertEquals(listOf(40), record(swept() to true).map { it.score })
    }

    @Test
    fun aDayCountsOnceAndShowsItsLast() {
        val kept = record(shown(8, 30) to false, swept() to true, swept(score = 45, day = weekdays[2]) to true)
        assertEquals(listOf(40, 45), ScoreLedger.lastOfDay(kept).map { it.score })
        assertEquals(listOf(64, 45), ScoreLedger.firstOfDay(kept.reversed()).map { it.score })
        val report = ScoreLedger.report(kept, mapOf("ABC" to fall))
        assertEquals(2, report.total)
        assertEquals(2, report.all.marks)
        assertEquals(1, report.bands.first { it.verdict == Verdict.FAVOURABLE }.marks)
        assertEquals(1, report.bands.first { it.verdict == Verdict.WEAK }.marks)
    }

    @Test
    fun pastCallsListsBothTheLaterOneFirst() {
        val kept = record(shown(8, 30) to false, swept() to true)
        val rows = PastCalls.of(kept, fall, nifty, emptyList(), later).calls
        assertEquals(listOf(40, 64), rows.map { it.mark.score })
        assertTrue(ScoreLedger.givenBeforeClose(rows[1].mark) && !ScoreLedger.givenBeforeClose(rows[0].mark))
        assertEquals(judged(kept).single(), (rows[1].five as FiveSessions.Judged).call)
    }

    @Test
    fun aPriceFromTheBarsCountsFromTheTimeItWasGiven() {
        assertEquals(CountedFrom.SCORE, judged(listOf(shown(8, 30).copy(pricedAtMillis = 0))).single().countedFrom)
    }
}
