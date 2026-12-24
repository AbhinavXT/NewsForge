package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.tag.Tone
import com.abhinavxt.newsforge.data.BacktestRepository
import com.abhinavxt.newsforge.data.StrengthTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PredictionReviewTest {
    private val start = LocalDate.of(2026, 11, 2)
    private fun millis(d: LocalDate, hour: Int = 0) = d.atTime(hour, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
    private fun bars(step: Double, n: Int = 12) = (0 until n).map { i ->
        val c = 100.0 + step * i
        Candle(millis(start.plusDays(i.toLong())), c, c, c, c, 1.0)
    }
    private val flat = (0 until 12).map { millis(start.plusDays(it.toLong())) to 25_000.0 }
    private val later = millis(start.plusDays(30))
    private fun mark(symbol: String, verdict: Verdict, day: Int = 0) =
        ScoreMark(symbol, start.plusDays(day.toLong()).toString(), 50, verdict, 100.0)
    private fun story(title: String, day: Int, category: Category) = StoryFact(millis(start.plusDays(day.toLong()), 12), title, category)

    @Test
    fun callsAreJudgedAgainstTheNiftyAndExplainedByLaterNews() {
        val marks = listOf(mark("UP", Verdict.STRONG), mark("DOWN", Verdict.STRONG), mark("SHOCK", Verdict.FAVOURABLE), mark("LOW", Verdict.AVOID))
        val bars = mapOf("UP" to bars(1.0), "DOWN" to bars(-1.0), "SHOCK" to bars(-1.0), "LOW" to bars(-1.0))
        val stories = mapOf(
            "SHOCK" to listOf(story("SEBI penalty on Shock", 2, Category.REGULATORY)),
            // Before the score, and a headline about the price itself: neither explains anything.
            "DOWN" to listOf(story("SEBI probe into Down", 0, Category.REGULATORY), story("Down shares plunge", 2, Category.OTHER)),
        )
        val calls = PredictionReview.judge(marks, bars, flat, stories, later).associateBy { it.mark.symbol }
        assertEquals(5.0, calls.getValue("UP").excessPercent, 1e-9)
        assertEquals(true, calls.getValue("UP").correct)
        assertEquals(true, calls.getValue("LOW").correct)
        assertEquals(false, calls.getValue("DOWN").correct)
        assertEquals(Tone.NEUTRAL, calls.getValue("DOWN").newsTone)
        assertTrue(calls.getValue("SHOCK").newsExplains)
        assertEquals("SEBI penalty on Shock", calls.getValue("SHOCK").headline)
    }

    @Test
    fun aRisingMarketIsNotACorrectCall() {
        val nifty = bars(1.0).map { it.openTimeMillis to it.close * 250 }
        assertNull(PredictionReview.judge(listOf(mark("UP", Verdict.STRONG)), mapOf("UP" to bars(1.0)), nifty, emptyMap(), later).single().correct)
    }

    @Test
    fun windowsDoNotOverlapAndUnfinishedOnesWait() {
        val marks = (0..11).map { mark("UP", Verdict.STRONG, it) }
        val all = PredictionReview.judge(marks, mapOf("UP" to bars(1.0)), flat, emptyMap(), later)
        assertEquals(listOf(5, 0).map { start.plusDays(it.toLong()).toString() }, all.map { it.mark.day })
        // During the fifth session, its bar is still forming.
        val early = PredictionReview.judge(marks, mapOf("UP" to bars(1.0)), flat, emptyMap(), millis(start.plusDays(5), 11))
        assertTrue(early.isEmpty())
    }

    /** TREND lines up with the outcome, VALUE runs against it, NEWS is unrelated. */
    private fun record(n: Int) = (0 until n).map { i ->
        val good = i % 2 == 0
        val pillars = mapOf(
            Pillar.TREND to if (good) 80 else 20,
            Pillar.VALUE to if (good) 20 else 80,
            Pillar.NEWS to if (i % 4 < 2) 80 else 20,
            // Always the same: enough evidence for a score, nothing to learn from.
            Pillar.FLOW to 50, Pillar.ALIGNMENT to 50, Pillar.QUALITY to 50, Pillar.OWNERSHIP to 50,
        )
        JudgedCall(mark("S$i", Verdict.NEUTRAL, i % 30).copy(pillars = pillars), 0.0, (if (good) 3.0 else -3.0) + i % 3, Tone.NEUTRAL, null)
    }

    @Test
    fun weightsFollowTheEvidenceWithinBoundsAndOnlyWithEnoughOfIt() {
        val lessons = PredictionReview.learn(record(120)).associateBy { it.pillar }
        assertEquals(1.5, lessons.getValue(Pillar.TREND).multiplier, 1e-9)
        assertEquals(0.5, lessons.getValue(Pillar.VALUE).multiplier, 1e-9)
        assertEquals(1.0, lessons.getValue(Pillar.NEWS).multiplier, 1e-9)
        assertEquals(1.0, lessons.getValue(Pillar.FLOW).multiplier, 1e-9)
        assertTrue(PredictionReview.learn(record(40)).all { it.multiplier == 1.0 })
        // Plenty of stocks, but all scored on one day: one market mood, not a pattern.
        val oneDay = record(120).map { it.copy(mark = it.mark.copy(day = start.toString())) }
        assertTrue(PredictionReview.learn(oneDay).all { it.multiplier == 1.0 })
    }

    /** TREND is right for the first rounds; in the newest it is right again, or flips. */
    private fun rounds(flips: Boolean) = (0 until 12).flatMap { round ->
        record(20).map { c ->
            val newest = flips && round >= 8
            c.copy(
                mark = c.mark.copy(day = start.plusDays(7L * round).toString()),
                excessPercent = if (newest) -c.excessPercent else c.excessPercent,
            )
        }
    }

    @Test
    fun lessonsMustAlsoWorkOnNewerCallsTheyDidNotSee() {
        val (kept, passed) = PredictionReview.tested(rounds(flips = false))
        assertEquals(true, passed)
        assertTrue(kept.first { it.pillar == Pillar.TREND }.multiplier > 1)
        val (dropped, failed) = PredictionReview.tested(rounds(flips = true))
        assertEquals(false, failed)
        assertTrue(dropped.all { it.multiplier == 1.0 })
        assertNull(PredictionReview.tested(rounds(flips = false).filter { it.mark.day < start.plusDays(21).toString() }).second)
        assertNull(PredictionReview.tested(emptyList()).second)
    }

    @Test
    fun newsIsTrustedByWhatFollowsItNotByTheDayItself() {
        // Orders: the stock drifts on up. Penalties: it falls, then recovers.
        val n = 60
        fun series(step: (Int) -> Double) = (0 until n).map { i -> step(i).let { Candle(millis(start.plusDays(i.toLong())), it, it, it, it, 1.0) } }
        val bars = HashMap<String, List<Candle>>()
        val stories = HashMap<String, List<StoryFact>>()
        for (s in 0 until 40) {
            val at = 2 + s
            val slope = 1.0 + s % 3
            bars["O$s"] = series { 100.0 + if (it > at) slope * (it - at) else 0.0 }
            stories["O$s"] = listOf(
                story("O$s bags order", at, Category.ORDER_WIN),
                story("O$s bags another order", at + 1, Category.ORDER_WIN), // the same five sessions
            )
            bars["P$s"] = series { if (it < at) 120.0 else 100.0 + slope * (it - at) }
            stories["P$s"] = listOf(story("SEBI penalty on P$s", at, Category.REGULATORY))
        }
        val nifty = (0 until n).map { millis(start.plusDays(it.toLong())) to 25_000.0 }
        val lessons = NewsLearning.learn(stories, bars, nifty, millis(start.plusDays(100))).associateBy { it.category }
        assertEquals(40, lessons.getValue(Category.ORDER_WIN).events)
        assertEquals(1.5, lessons.getValue(Category.ORDER_WIN).multiplier, 1e-9)
        assertEquals(0.5, lessons.getValue(Category.REGULATORY).multiplier, 1e-9)
        val few = NewsLearning.learn(stories.filterKeys { it in setOf("O1", "O2") }, bars, nifty, millis(start.plusDays(100)))
        assertEquals(1.0, few.single().multiplier, 1e-9)
    }

    @Test
    fun trustChangesTheNewsPillarEvenWithOneKindOfNews() {
        val i = StrengthInputs("A", later, stories = listOf(StoryFact(later - 1000, "A bags order", Category.ORDER_WIN)))
        fun news() = BuyStrengthScorer.score(i).pillar(Pillar.NEWS)!!.score!!
        val shipped = news()
        try {
            BuyStrengthScorer.newsTrust = mapOf(Category.ORDER_WIN to 0.5)
            assertTrue(news() < shipped)
        } finally {
            BuyStrengthScorer.newsTrust = null
        }
    }

    @Test
    fun confidenceIsPulledTowardACoinTossAndSurvivesStorage() {
        val record = mapOf(Verdict.STRONG to (9 to 1), Verdict.WEAK to (3 to 0))
        assertEquals(record, BacktestRepository.decodeRecord(BacktestRepository.encodeRecord(record)))
        val t = StrengthTuning(record = record)
        assertEquals(19.0 / 30, t.confidence(Verdict.STRONG)!!, 1e-9)
        assertNull(t.confidence(Verdict.WEAK))
        val trust = mapOf(Category.ORDER_WIN to 1.25)
        assertEquals(trust, BacktestRepository.decodeTrust(BacktestRepository.encodeTrust(trust)))
    }

    @Test
    fun learnedWeightsSitOnTopOfAppliedOnesAndCanBeSwitchedOff() {
        val t = StrengthTuning(applied = mapOf(Pillar.TREND to 30.0), learned = mapOf(Pillar.TREND to 0.5, Pillar.VALUE to 1.5))
        assertEquals(mapOf(Pillar.TREND to 15.0, Pillar.VALUE to 30.0), t.active)
        assertEquals(mapOf(Pillar.TREND to 30.0), t.copy(learning = false).active)
        assertNull(StrengthTuning().active)
    }
}
