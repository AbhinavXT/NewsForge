package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class ScoreLedgerTest {

    private fun millis(d: LocalDate) = d.atTime(9, 15).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    @Test
    fun encodeDecodeRoundTripsAndSkipsJunk() {
        val marks = listOf(
            ScoreMark("TCS", "2026-12-01", 72, Verdict.STRONG, 3500.5, mapOf(Pillar.TREND to 80, Pillar.NEWS to 40)),
            ScoreMark("INFY", "2026-12-01", 50, Verdict.NEUTRAL, 1500.0),
        )
        val text = ScoreLedger.encode(marks) + "\nbroken|line\nX|2026-12-01|50|NOPE|10"
        assertEquals(marks, ScoreLedger.decode(text))
        // A line kept before pillars were recorded.
        assertEquals(listOf(marks[1]), ScoreLedger.decode("INFY|2026-12-01|50|NEUTRAL|1500.00"))
    }

    @Test
    fun oneMarkPerStockPerDay() {
        val a = ScoreMark("A", "2026-12-01", 60, Verdict.FAVOURABLE, 100.0)
        val b = a.copy(score = 40, verdict = Verdict.WEAK)
        val merged = ScoreLedger.record(listOf(a), listOf(b))
        assertEquals(listOf(b), merged)
    }

    @Test
    fun partialScoreNeverReplacesACompleteOneOfTheSameDay() {
        val full = ScoreMark("A", "2026-12-01", 60, Verdict.FAVOURABLE, 100.0, complete = true)
        val partial = full.copy(score = 40, verdict = Verdict.WEAK, complete = false)
        assertEquals(listOf(full), ScoreLedger.record(listOf(full), listOf(partial)))
        assertEquals(listOf(full), ScoreLedger.record(listOf(partial), listOf(full)))
        val next = partial.copy(day = "2026-12-02")
        assertEquals(listOf(full, next), ScoreLedger.record(listOf(full), listOf(next)))
        assertEquals(listOf(full, partial.copy(symbol = "B")), ScoreLedger.decode(ScoreLedger.encode(listOf(full, partial.copy(symbol = "B")))))
    }

    @Test
    fun theAfterCloseSweepReplacesTheDaysEarlierMark() {
        val earlier = ScoreMark("A", "2026-12-01", 60, Verdict.FAVOURABLE, 100.0, complete = true)
        val close = earlier.copy(score = 40, verdict = Verdict.WEAK, price = 95.0, complete = false)
        assertEquals(listOf(close.copy(swept = true)), ScoreLedger.record(listOf(earlier), listOf(close), afterClose = true))
    }

    @Test
    fun nothingPricedBeforeTheCloseReplacesTheSweepsMark() {
        val closing = MarketClock.closeMillis(LocalDate.of(2026, 12, 1))
        val sweep = ScoreLedger.record(emptyList(), listOf(ScoreMark("A", "2026-12-01", 40, Verdict.WEAK, 95.0)), afterClose = true)
        val morning = sweep.single().copy(score = 60, complete = true, swept = false, pricedAtMillis = closing - 1)
        assertEquals(sweep, ScoreLedger.record(sweep, listOf(morning)))
        // One on the closing price does, and stays protected, saved and read back.
        val later = ScoreLedger.record(sweep, listOf(morning.copy(pricedAtMillis = closing + 1)))
        assertEquals(60, later.single().score)
        val saved = ScoreLedger.decode(ScoreLedger.encode(later))
        assertEquals(saved, ScoreLedger.record(saved, listOf(morning)))
        assertEquals(true, ScoreLedger.decode("A|2026-12-01|60|NEUTRAL|100.00||full").single().complete)
    }

    @Test
    fun forwardReturnsByBand() {
        val start = LocalDate.of(2026, 11, 2)
        // Price rises 1 a session from 100 after the mark's day.
        val bars = (0..30).map { i ->
            val c = 100.0 + i
            Candle(millis(start.plusDays(i.toLong())), c, c, c, c, 1.0)
        }
        val marks = listOf(
            ScoreMark("UP", start.toString(), 75, Verdict.STRONG, 100.0),
            ScoreMark("UP", start.plusDays(28).toString(), 75, Verdict.STRONG, 128.0),
        )
        val report = ScoreLedger.report(marks, mapOf("UP" to bars))
        val strong = report.bands.first { it.verdict == Verdict.STRONG }
        assertEquals(2, strong.marks)
        // Only the first mark has five sessions after it: close 105 against 100.
        assertEquals(1, strong.checked5)
        assertEquals(5.0, strong.average5!!, 1e-9)
        assertEquals(1.0, strong.hitRate5!!, 1e-9)
        assertEquals(20.0, strong.average20!!, 1e-9)
        assertNull(report.bands.first { it.verdict == Verdict.WEAK }.average5)
    }
}
