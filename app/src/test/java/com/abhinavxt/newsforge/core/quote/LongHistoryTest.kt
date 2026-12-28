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

    private fun resource(name: String) = javaClass.getResourceAsStream("/nse/$name")!!.readBytes()

    /** ORIENTTECH, a 1:10 bonus ex 5 January 2026: the price opened above the close before. */
    private fun orienttech() = NseHistory.parse(NseJson.rows(resource("orienttech_history.json"))) to
        Dividends.parse(ExtraJson.nseList(resource("orienttech_corporate_actions.json")))

    private val orienttechEx = LocalDate.of(2026, 1, 5)

    @Test
    fun `ORIENTTECH from NSE has no step at its bonus`() {
        val (raw, events) = orienttech()
        // As the app keeps NSE's history: only large gaps are divided out.
        val bars = CorporateActions.adjust(raw)
        assertEquals(listOf(orienttechEx), events.bonuses.map { it.first })
        assertEquals(1.1, events.bonuses.single().second, 1e-9)
        val at = bars.indexOfFirst { dayOf(it) == orienttechEx }
        assertEquals(447.6, bars[at - 1].close, 1e-9)

        val chart = LongHistory.chart("ORIENTTECH", bars, events, today, BarSource.NSE)
        assertEquals(447.6 / 1.1, chart.bars[at - 1].close, 1e-9)
        assertEquals(bars.first().close / 1.1, chart.bars.first().close, 1e-9)
        assertEquals(bars.drop(at), chart.bars.drop(at))
        assertTrue(chart.notes.isEmpty())
    }

    @Test
    fun `the same prices from Zerodha are left, and with no source the gap decides`() {
        val (bars, events) = orienttech()
        assertEquals(bars, LongHistory.chart("ORIENTTECH", bars, events, today, BarSource.ZERODHA).bars)
        // The gap reads the rally as a history already adjusted.
        assertEquals(bars, LongHistory.chart("ORIENTTECH", bars, events, today).bars)
    }

    @Test
    fun `from Zerodha not even a gap of the bonus's size is taken out`() {
        val raw = stepped(110.0)
        val chart = LongHistory.chart("X", raw, bonus(raw, 1.10), today, BarSource.ZERODHA)
        assertEquals(raw, chart.bars)
        assertTrue(chart.notes.isEmpty())
    }

    @Test
    fun `an NSE bonus the app divided is not divided again`() {
        // Sized by the announced ratio: by 5 the prices are still on a paisa, as if sent so.
        for (factor in listOf(2.0, 5.0)) {
            val raw = stepped(100.0 * factor)
            val divided = CorporateActions.scaled(raw, listOf(raw[30].openTimeMillis to factor))
            assertEquals("$factor", divided, LongHistory.chart("X", divided, bonus(raw, factor), today, BarSource.NSE).bars)
        }
        // By the gap itself, for want of one.
        val gapped = stepped(199.0)
        val byGap = CorporateActions.adjust(gapped)
        assertEquals(100.0, byGap.first().close, 1e-9)
        assertEquals(byGap, LongHistory.chart("X", byGap, bonus(gapped, 2.0), today, BarSource.NSE).bars)
    }

    @Test
    fun `a flat 1 to 10 bonus before a split the app divided out is still taken out`() {
        val raw = bars(60) { if (it < 45) 2198.25 else 219.825 }
        val events = ShareEvents(
            emptyList(), listOf(dayOf(raw[30]) to 1.1, dayOf(raw[45]) to 10.0), bonuses = listOf(dayOf(raw[30]) to 1.1),
        )
        val chart = LongHistory.chart("X", CorporateActions.adjust(raw), events, today, BarSource.NSE)
        assertEquals(219.825 / 1.1, chart.bars.first().close, 1e-9)
        assertEquals(219.825, chart.bars[30].close, 1e-9)
    }

    @Test
    fun `today's session joins the long history only when none is missing before it`() {
        val daily = bars(10) { 100.0 + it }
        assertEquals(daily, LongHistory.withToday(daily.dropLast(1), daily, today))
        assertEquals(daily, LongHistory.withToday(daily, daily, today))
        assertEquals(daily.dropLast(2), LongHistory.withToday(daily.dropLast(2), daily, today))
        assertEquals(daily.dropLast(1), LongHistory.withToday(daily.dropLast(1), daily.dropLast(1), today))
        assertTrue(LongHistory.withToday(emptyList(), daily, today).isEmpty())
    }

    @Test
    fun `a history that could not be read is not said to have none`() {
        val some = bars(100)
        val from = today.minusYears(5)
        assertEquals("The longer history could not be read.", LongHistory.lateStart(some, from, Shortfall.FAILED))
        assertTrue(LongHistory.lateStart(some, from, Shortfall.CUT)!!.endsWith("could not all be read."))
        assertNull(LongHistory.lateStart(some, dayOf(some.first()), Shortfall.CUT))
    }

    private fun refresh(held: List<Candle>, source: List<Candle>, asked: MutableList<Int?>) = runBlocking {
        LongHistory.refreshed(held, today, BarSource.NSE) { days ->
            asked += days
            val from = days?.let { today.minusDays(it.toLong()) }
            LongHistory.Read(source.filter { from == null || !dayOf(it).isBefore(from) }, 1_910, BarSource.NSE)
        }.bars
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
