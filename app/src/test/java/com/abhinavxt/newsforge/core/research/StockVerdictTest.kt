package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import com.abhinavxt.newsforge.data.BacktestRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StockVerdictTest {

    private val now = 400L * 24 * 60 * 60 * 1000

    /** A score built from pillar scores alone, through the scorer's own second half. */
    private fun strength(
        vararg parts: Pair<Pillar, Int>,
        flags: List<RedFlag> = emptyList(),
        horizon: Horizon = Horizon.SWING,
        nextResults: Long? = null,
    ): BuyStrength {
        val known = parts.toMap()
        val pillars = Pillar.entries.map { p ->
            PillarScore(p, known[p], emptyList(), if (p in known) 1.0 else 0.0)
        }
        val t = BuyStrengthScorer.tally(pillars, flags, horizon, null)
        return BuyStrength(
            "X", t.score, t.verdict, t.raw.toInt(), t.trade, t.invest, horizon, pillars, flags, null, t.coverage,
            nextResultsMillis = nextResults,
        )
    }

    private fun all(score: Int, vararg own: Pair<Pillar, Int>) =
        (Pillar.entries.associateWith { score } + own).toList().toTypedArray()

    @Test
    fun aCapThatHoldsTheBandIsNamed() {
        val cap = RedFlag("Surveillance", "d", 0.7, cap = 40)
        val s = strength(*all(80), flags = listOf(cap))
        assertEquals(Verdict.WEAK, s.verdict)
        val change = StockVerdict.changes(s).first()
        assertEquals(Verdict.STRONG, change.verdict)
        assertEquals("Without the red flag “Surveillance”, the score would be about 80: Strong.", change.text)
    }

    @Test
    fun aRedFlagWithNoCapThatDecidesTheBandIsNamed() {
        val flags = listOf(RedFlag("Promoters selling", "d", 0.85), RedFlag("F&O ban", "d", 0.85))
        val s = strength(*all(51), flags = flags)
        assertEquals(Verdict.WEAK, s.verdict)
        assertEquals("Without the red flag “Promoters selling”, the score would be about 43: Neutral.", StockVerdict.changeLines(s, now).first())
    }

    @Test
    fun saysNoFlagEitherWhenThereAreFlags() {
        val s = strength(*all(90), flags = listOf(RedFlag("F&O ban", "d", 0.85)))
        assertEquals(listOf("No single part or red flag would change the band."), StockVerdict.changeLines(s, now))
    }

    @Test
    fun aCalledOffOrMovedResultsMeetingIsNotQuoted() {
        val day = 86_400_000L
        fun next(vararg meetings: ResultsMeeting): Long? {
            val events = meetings.mapIndexed { n, m -> UpcomingEvent("$n", "X", EventType.RESULTS, m.title, m.dateMillis, "f") }
            return BuyStrengthScorer.score(StrengthInputs("X", now, events = events, meetings = meetings.toList())).nextResultsMillis
        }
        val first = ResultsMeeting(now + 9 * day, now - 5 * day, "Board meeting for results")
        assertEquals(now + 9 * day, next(first))
        assertNull(next(first, ResultsMeeting(now + 9 * day, now - day, "Board meeting cancelled")))
        assertEquals(now + 20 * day, next(first, ResultsMeeting(now + 20 * day, now - day, "Board meeting for results")))
    }

    @Test
    fun aBacktestStoredWithoutItsHorizonBelongsToNone() {
        assertNull(BacktestRepository.decodeHorizon(null))
        assertEquals(Horizon.LONG_TERM, BacktestRepository.decodeHorizon("LONG_TERM"))
    }

    @Test
    fun theHeaviestPartEachWayIsTurnedFlatAndGivesTheBandItNames() {
        val s = strength(*all(60, Pillar.ALIGNMENT to 90, Pillar.FLOW to 40))
        assertEquals(Verdict.FAVOURABLE, s.verdict)
        val changes = StockVerdict.changes(s)
        assertEquals(1, changes.size)
        assertEquals(Verdict.NEUTRAL, changes[0].verdict)
        assertTrue(changes[0].text, changes[0].text.startsWith("If the Alignment part turned flat"))
        // Applied by hand, it is the band it names.
        val applied = strength(*all(60, Pillar.ALIGNMENT to 50, Pillar.FLOW to 40))
        assertEquals(changes[0].score, applied.score)
        assertEquals(changes[0].verdict, applied.verdict)

        val against = StockVerdict.changes(strength(*all(60, Pillar.ALIGNMENT to 10, Pillar.FLOW to 80))).last()
        assertTrue(against.text, against.text.startsWith("If the Alignment part"))
        assertEquals(Verdict.FAVOURABLE, against.verdict)
    }

    @Test
    fun saysSoWhenNoSinglePartMovesTheBand() {
        val s = strength(*all(90), nextResults = now)
        assertEquals(
            listOf("No single part would change the band.", "Results are due on ${StockVerdict.date(now)}; new figures can move the parts."),
            StockVerdict.changeLines(s, now),
        )
        assertEquals(1, StockVerdict.changeLines(strength(*all(90), nextResults = now - 3 * 86_400_000L), now).size)
    }

    @Test
    fun anUnknownBandHasNothingToChangeAndNoRecord() {
        val s = strength()
        assertEquals(Verdict.UNKNOWN, s.verdict)
        assertEquals(emptyList<String>(), StockVerdict.changeLines(s, now))
        assertEquals(listOf("No record: there is not enough data for a band."), StockVerdict.record(s.verdict, Horizon.SWING, emptyMap(), emptyMap()))
    }

    @Test
    fun missingPartsAreCounted() {
        assertEquals("from 2 of 11 parts", StockVerdict.partsKnown(strength(Pillar.TREND to 60, Pillar.VALUE to 60)))
        assertNull(StockVerdict.partsKnown(strength(*all(60))))
    }

    @Test
    fun theReasonsAreThreeAtMostAndNeverPadded() {
        fun factors(n: Int) = (1..n).map { Factor("f$it", 1.0, it.toDouble(), "n") }
        for (n in 0..4) {
            val s = strength().copy(pillars = listOf(PillarScore(Pillar.TREND, 60, factors(n), 1.0)))
            assertEquals(minOf(n, 3), s.reasonsFor.take(3).size)
        }
    }

    private val record = mapOf(Verdict.FAVOURABLE to (20 to 14), Verdict.WEAK to (6 to 4), Verdict.STRONG to (1 to 1))
    private val days = mapOf(Verdict.FAVOURABLE to 41, Verdict.WEAK to 8)

    private fun lines(v: Verdict, r: Map<Verdict, Pair<Int, Int>> = record, d: Map<Verdict, Int> = days, h: Horizon = Horizon.SWING) =
        StockVerdict.record(v, h, r, d)

    @Test
    fun theRecordQuotesTheBandAndAllBandsTheSameWay() {
        assertEquals(
            "Of 34 earlier Favourable scores with a clear move, 20 beat the Nifty over the next five sessions. Over 41 days.",
            lines(Verdict.FAVOURABLE)[0],
        )
        // 20 + 1 right upper calls and 4 wrong lower ones beat it, of 46.
        assertEquals("For comparison, 25 of 46 scores across all bands beat it.", lines(Verdict.FAVOURABLE)[1])
        assertEquals("For comparison, 21 of 46 scores across all bands lagged it.", lines(Verdict.WEAK)[1])
        assertTrue(lines(Verdict.WEAK)[0].contains("6 lagged the Nifty"))
        assertTrue(lines(Verdict.FAVOURABLE)[2].contains("1% or more"))
    }

    @Test
    fun nothingIsQuotedUnderTenCallsOrEightDays() {
        assertEquals(listOf("Too few cases so far to say (9)."), lines(Verdict.FAVOURABLE, mapOf(Verdict.FAVOURABLE to (5 to 4))))
        assertEquals(3, lines(Verdict.FAVOURABLE, mapOf(Verdict.FAVOURABLE to (5 to 5))).size)
        assertEquals(listOf("Too few cases so far to say (0)."), lines(Verdict.STRONG, emptyMap()))
        assertEquals(listOf("Too few days so far to say (34 cases over 7)."), lines(Verdict.FAVOURABLE, d = mapOf(Verdict.FAVOURABLE to 7)))
        assertEquals(3, lines(Verdict.FAVOURABLE, d = mapOf(Verdict.FAVOURABLE to 8)).size)
    }

    @Test
    fun otherHorizonsAndNeutralQuoteNoFigures() {
        for (h in listOf(Horizon.INTRADAY, Horizon.LONG_TERM)) {
            assertEquals(listOf("Kept for Swing scores only."), lines(Verdict.FAVOURABLE, h = h))
        }
        assertTrue(lines(Verdict.NEUTRAL).single().startsWith("Neutral makes no call"))
    }

    @Test
    fun aRecordStoredWithoutDaysReadsAsNotKnown() {
        assertEquals(emptyMap<Verdict, Int>(), BacktestRepository.decodeDays(null))
        assertEquals(emptyMap<Verdict, Int>(), BacktestRepository.decodeDays("junk,STRONG=x"))
        assertEquals(days, BacktestRepository.decodeDays(BacktestRepository.encodeDays(days)))
        assertTrue(lines(Verdict.FAVOURABLE, d = emptyMap()).single().startsWith("Not known yet over how many days"))
    }

    @Test
    fun daysAreCountedPerBandFromClearCallsOnly() {
        fun call(day: Int, verdict: Verdict, excess: Double) = JudgedCall(
            ScoreMark("X", LocalDate.of(2026, 1, day).toString(), 60, verdict, 100.0), excess, excess,
            com.abhinavxt.newsforge.core.tag.Tone.NEUTRAL, null,
        )
        val report = PredictionReport(
            listOf(call(1, Verdict.FAVOURABLE, 2.0), call(1, Verdict.FAVOURABLE, -2.0), call(2, Verdict.FAVOURABLE, 0.5), call(3, Verdict.WEAK, 3.0)),
            emptyList(), null, emptyList(),
        )
        assertEquals(mapOf(Verdict.FAVOURABLE to 1, Verdict.WEAK to 1), report.recordDays)
    }
}
