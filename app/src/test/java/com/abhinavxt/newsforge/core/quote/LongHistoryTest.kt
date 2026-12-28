package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.net.ExtraJson
import com.abhinavxt.newsforge.data.net.NseJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LongHistoryTest {

    private val today = LocalDate.of(2026, 3, 27)

    /** Weekdays up to [last], oldest first, at [close] of the day's index. */
    private fun bars(count: Int, last: LocalDate = today, close: (Int) -> Double = { 100.0 }): List<Candle> {
        val days = generateSequence(last) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(count).toList().asReversed()
        return days.mapIndexed { i, day ->
            val c = close(i)
            Candle(day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), c, c, c, c, 1_000.0)
        }
    }

    /** [before] up to the bar [at], 100 from it on. */
    private fun stepped(before: Double, at: Int = 30) = bars(60) { if (it < at) before else 100.0 }

    private fun bonus(bars: List<Candle>, factor: Double, at: Int = 30) = dayOf(bars[at]).let { ex ->
        ShareEvents(emptyList(), listOf(ex to factor), bonuses = listOf(ex to factor))
    }

    private fun dayOf(bar: Candle) = java.time.Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()

    @Test
    fun `a bonus still in the prices is taken out at any size`() {
        for (factor in listOf(1.10, 1.25, 2.0)) {
            val raw = stepped(100.0 * factor)
            val chart = LongHistory.chart("X", raw, bonus(raw, factor), today)
            assertEquals("$factor", 100.0, chart.bars.first().close, 1e-9)
            assertEquals("$factor", 100.0, chart.bars.last().close, 1e-9)
            assertTrue(chart.notes.isEmpty())
        }
    }

    @Test
    fun `a history that arrived adjusted is left alone`() {
        for (factor in listOf(1.10, 1.25, 2.0)) {
            val adjusted = stepped(100.0)
            assertEquals("$factor", adjusted, LongHistory.chart("X", adjusted, bonus(adjusted, factor), today).bars)
        }
    }

    @Test
    fun `a gap between the two is left and said`() {
        val raw = stepped(105.0)
        val chart = LongHistory.chart("X", raw, bonus(raw, 1.10), today)
        assertEquals(raw, chart.bars)
        assertEquals(dayOf(raw[30]), chart.notes.single().day)
        assertTrue(chart.notes.single().text.contains("cannot be told"))
    }

    @Test
    fun `a small split is taken out like a bonus, and one the store divided is not divided again`() {
        val raw = stepped(125.0)
        val ex = dayOf(raw[30])
        val split = ShareEvents(emptyList(), listOf(ex to 1.25))
        assertEquals(100.0, LongHistory.chart("X", raw, split, today).bars.first().close, 1e-9)
        val divided = stepped(100.0)
        assertEquals(divided, LongHistory.chart("X", divided, ShareEvents(emptyList(), listOf(dayOf(divided[30]) to 5.0)), today).bars)
    }

    @Test
    fun `without the list of bonuses the prices are left and it is said`() {
        val raw = stepped(110.0)
        val chart = LongHistory.chart("X", raw, null, today)
        assertEquals(raw, chart.bars)
        assertEquals(1, chart.notes.size)
    }

    @Test
    fun `a demerger is marked and not adjusted`() {
        val raw = stepped(130.0)
        val ex = dayOf(raw[30])
        val chart = LongHistory.chart("X", raw, ShareEvents(emptyList(), emptyList(), demergers = listOf(ex)), today)
        assertEquals(raw, chart.bars)
        assertTrue(chart.notes.single().text.endsWith("not adjusted."))
        assertEquals(PriceAction.DEMERGER, chart.events.single().action)
    }

    @Test
    fun `a stock listed two years ago says where its prices start`() {
        val young = bars(490)
        assertTrue(LongHistory.lateStart(young, today.minusYears(3))!!.startsWith("Prices start on "))
        assertNull(LongHistory.lateStart(young, dayOf(young.first())))
    }

    /** ORIENTTECH, a 1:10 bonus ex 5 January 2026: NSE's history is as traded, and the price opened above the close before. */
    @Test
    fun `ORIENTTECH has no step at its bonus`() {
        fun resource(name: String) = javaClass.getResourceAsStream("/nse/$name")!!.readBytes()
        val bars = NseHistory.parse(NseJson.rows(resource("orienttech_history.json")))
        val events = Dividends.parse(ExtraJson.nseList(resource("orienttech_corporate_actions.json")))
        val ex = LocalDate.of(2026, 1, 5)
        assertEquals(listOf(ex), events.bonuses.map { it.first })
        assertEquals(1.1, events.bonuses.single().second, 1e-9)
        val at = bars.indexOfFirst { dayOf(it) == ex }
        // Unadjusted: the close before is as it was traded.
        assertEquals(447.6, bars[at - 1].close, 1e-9)

        val drawn = LongHistory.chart("ORIENTTECH", bars, events, today).bars
        assertEquals(bars, drawn)
        assertTrue(drawn[at - 1].close / drawn[at].close < 1.05)
    }

    private fun refresh(held: List<Candle>, source: List<Candle>, asked: MutableList<Int?>) = runBlocking {
        LongHistory.refreshed(held, today) { days ->
            asked += days
            val from = days?.let { today.minusDays(it.toLong()) }
            LongHistory.Read(source.filter { from == null || !dayOf(it).isBefore(from) }, 1_910)
        }
    }

    @Test
    fun `a day-old history is topped up with one request and is as if read whole`() {
        val source = bars(300) { 100.0 + it }
        val asked = mutableListOf<Int?>()
        assertEquals(source, refresh(source.dropLast(1), source, asked))
        assertEquals(1, asked.size)
        assertTrue(asked.single()!! < 20)
    }

    @Test
    fun `a restated history is read whole`() {
        val source = bars(300) { 100.0 + it }
        val held = source.dropLast(1).map { it.copy(close = it.close * 2) }
        val asked = mutableListOf<Int?>()
        assertEquals(source, refresh(held, source, asked))
        assertEquals(listOf(false, true), asked.map { it == null })
    }

    @Test
    fun `nothing held, or held too long ago, is read whole`() {
        val source = bars(300)
        for (held in listOf(emptyList(), source.dropLast(100))) {
            val asked = mutableListOf<Int?>()
            assertEquals(source, refresh(held, source, asked))
            assertEquals(listOf<Int?>(null), asked)
        }
    }

    @Test
    fun `a source that is behind or silent changes nothing`() {
        val source = bars(300)
        val asked = mutableListOf<Int?>()
        assertTrue(refresh(source, source.dropLast(1), asked).isEmpty())
        assertTrue(refresh(source.dropLast(1), emptyList(), asked).isEmpty())
        assertEquals(2, asked.size)
    }

    @Test
    fun `a topped up history does not grow past what the source gives`() {
        val source = bars(1_400) { 100.0 + it }
        val floor = today.minusDays(1_910)
        val got = refresh(source.dropLast(1).filter { !dayOf(it).isBefore(floor.minusDays(1)) }, source, mutableListOf())
        assertEquals(source.filter { !dayOf(it).isBefore(floor) }, got)
    }

    @Test
    fun `NSE answers a top-up with one request`() = runBlocking {
        var asked = 0
        val recent = bars(60).map { NseHistory.Day(dayOf(it), it, it.close, NseSeries.EQ) }
        NseSeries.walk(today, 1, NseSeries.EQ, mayAsk = { true }, asked = { _, _ -> }, cut = {}) { _, _, _ ->
            asked++
            recent
        }
        assertEquals(1, asked)
    }
}
