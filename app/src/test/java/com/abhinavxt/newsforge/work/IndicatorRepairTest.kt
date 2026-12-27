package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.quote.NseHistory
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.FetchedHistory
import com.abhinavxt.newsforge.data.FinalBarsTest
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.db.CandleEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.LocalTime

/** The daily indicator check over a sync that repairs a history sized by the gap. */
class IndicatorRepairTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val exDay = LocalDate.of(2026, 12, 23)
    private val days = generateSequence(exDay.minusDays(500)) { it.plusDays(1) }.takeWhile { it <= exDay.plusDays(30) }.filter(MarketClock::isTradingDay).toList()
    private val today = days.first { it >= exDay.plusDays(5) }

    private fun time(day: LocalDate, hour: Int = 0) = day.atTime(LocalTime.of(hour, 0)).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
    private fun dayOf(millis: Long) = java.time.Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    /** Split by 20 on [exDay], which opened 3 percent above where the ratio puts it. */
    private val raw = days.mapIndexed { i, day ->
        val before = 36_000.0 + (i % 7) * 10
        val close = if (day < exDay) before else before * 0.05 * 1.03
        val start = if (day == exDay) (36_000.0 + ((i - 1) % 7) * 10) * 0.05 * 1.03 else close
        Candle(time(day), start, maxOf(start, close) * 1.01, minOf(start, close) * 0.99, close, if (day < exDay) 100.0 else 2_000.0)
    }
    private val events = PriceEvents(exDay.minusYears(2), exDay.plusDays(60), listOf(PriceEvent("AAA", exDay, PriceAction.SPLIT, 0.05)))

    /** Alerts after one check in a sync at the close of [today]; the hits it rang. */
    private fun sync(rebase: Boolean): Pair<List<IndicatorAlert>, Int> = runBlocking {
        val now = time(today, 20)
        val dao = FinalBarsTest.Dao()
        // What a version without the list stored the evening before.
        val stored = raw.filter { dayOf(it.openTimeMillis) in today.minusDays(360)..today.minusDays(1) }
        dao.upsertAll(CorporateActions.adjust(stored).map { CandleEntity("AAA", CandleInterval.DAY.wireName, it.openTimeMillis, it.open, it.high, it.low, it.close, it.volume) })
        var alerts = listOf(IndicatorAlert("1", "AAA", "", "close > sma(20)", lastHeld = false))
        lateinit var candles: CandleRepository
        val rescaled = ArrayList<String>()
        candles = CandleRepository(
            dao, clock = { now }, log = {}, warmFile = folder.newFile(), events = { events },
            whole = { _, bars ->
                val got = raw.filter { it.openTimeMillis in now - (if (bars <= 50) 1 else 4) * 91 * DAY..now }
                val sized = HashMap<Long, Boolean>()
                val adjusted = CorporateActions.adjustDays(got.map { NseHistory.Day(dayOf(it.openTimeMillis), it, null, "EQ") }, sized) { from, to -> events.between("AAA", from, to).orEmpty() }
                FetchedHistory(adjusted, true, sized = sized)
            },
            // As the app's rebase does for indicator alerts.
            onRescaled = { symbol ->
                rescaled += symbol
                if (rebase) {
                    val bars = candles.dailySeries(listOf(symbol), finalOnly = true).first()[symbol].orEmpty()
                    alerts = alerts.map { IndicatorAlerts.rebased(it, bars, null, today) }
                }
            },
        )
        val (next, hits) = judgeIndicatorAlerts(
            armed = { alerts.filter { it.armed } },
            quotes = { emptyMap() },
            daily = { candles.dailyBars(it, 300, upToLastClose = true) },
            intraday = { emptyList() },
            rebasePending = { candles.rebasePending() },
            events = { null },
            now = { now },
            triedAt = HashMap(),
        )!!
        assertEquals("repaired in the sync", listOf("AAA"), rescaled)
        next to hits.size
    }

    @Test
    fun `a repair inside a sync does not ring a daily alert that held before it`() {
        // Without the state worked out again, the repaired bars would ring it.
        assertEquals(1, sync(rebase = false).second)
        val (after, rang) = sync(rebase = true)
        assertEquals(0, rang)
        assertTrue(after.single().armed)
        assertEquals(true, after.single().lastHeld)
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
