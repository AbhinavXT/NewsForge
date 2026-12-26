package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.auto.AutoSettings
import com.abhinavxt.newsforge.core.auto.AutoState
import com.abhinavxt.newsforge.core.auto.Judged
import com.abhinavxt.newsforge.core.auto.LearnReport
import com.abhinavxt.newsforge.core.auto.StockList
import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.desk.lastClose
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.quote.historyCurrent
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import com.abhinavxt.newsforge.data.db.CandleDao
import com.abhinavxt.newsforge.data.db.CandleEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** A day's bar is shown while it forms and stored, and traded on, only once it is final. */
class FinalBarsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val monday = LocalDate.of(2026, 3, 2)
    private val tuesday = monday.plusDays(1)

    private fun at(day: LocalDate, hour: Int, minute: Int) = ZonedDateTime.of(day, LocalTime.of(hour, minute), MarketClock.ZONE).toInstant().toEpochMilli()

    private fun bar(day: LocalDate, close: Double) =
        Candle(day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), 180.0, maxOf(180.0, close) + 1, 179.0, close, 1000.0)

    private class Dao : CandleDao {
        val rows = MutableStateFlow<Map<Triple<String, String, Long>, CandleEntity>>(emptyMap())
        private fun of(symbol: String, interval: String) = rows.value.values.filter { it.symbol == symbol && it.interval == interval }
        override fun observeSeries(symbol: String, interval: String, since: Long, limit: Int) = rows.map {
            of(symbol, interval).filter { it.openTimeMillis >= since }.sortedBy { it.openTimeMillis }.take(limit)
        }
        override fun observeMany(symbols: List<String>, interval: String, since: Long) = rows.map {
            symbols.sorted().flatMap { s -> of(s, interval).filter { it.openTimeMillis >= since }.sortedBy { it.openTimeMillis } }
        }
        override suspend fun upsertAll(candles: List<CandleEntity>) {
            rows.value = rows.value + candles.associateBy { Triple(it.symbol, it.interval, it.openTimeMillis) }
        }
        override suspend fun openTimesWithVolume(symbol: String, interval: String, since: Long) = emptyList<Long>()
        override suspend fun newestOpenTime(symbol: String, interval: String) = of(symbol, interval).maxOfOrNull { it.openTimeMillis }
        override suspend fun count(symbol: String, interval: String) = of(symbol, interval).size
        override suspend fun pruneOlderThan(interval: String, cutoff: Long) = 0
    }

    private val dao = Dao()
    private var now = at(tuesday, 14, 0)
    private var exchange = listOf(bar(monday, 182.0), bar(tuesday, 170.0))
    private var answering = true
    private val candles = CandleRepository(dao, clock = { now }, fallback = { _, _ -> exchange.takeIf { answering } })

    private suspend fun shown() = candles.series("AAA", CandleInterval.DAY).first().last().close
    private suspend fun finals() = candles.dailySeries(listOf("AAA"), finalOnly = true).first()["AAA"].orEmpty().map { it.close }
    private fun stored() = dao.rows.value.values.sortedBy { it.openTimeMillis }.map { it.close }

    @Test
    fun `a test asks for two years once, a short listing once a day, and tops up after`() = runBlocking {
        val asked = ArrayList<Int>()
        var sent = listOf(bar(monday, 182.0))
        val tested = CandleRepository(dao, clock = { now }, fallback = { _, bars -> sent.also { asked += bars } })

        assertEquals(1, tested.testBars("AAA").size)
        assertEquals(listOf(CandleRepository.DEEP_BARS), asked)
        now += 30 * 60 * 1000
        tested.testBars("AAA")
        assertEquals(1, asked.size)

        // The next session closes and only it is missing.
        now = at(tuesday, 18, 0)
        sent = listOf(bar(monday, 182.0), bar(tuesday, 170.0))
        assertEquals(2, tested.testBars("AAA").size)
        assertEquals(listOf(CandleRepository.DEEP_BARS, CandleRepository.TOP_UP_BARS), asked)

        now += 24 * 60 * 60 * 1000
        tested.testBars("AAA")
        assertEquals(CandleRepository.DEEP_BARS, asked[2])
    }

    @Test
    fun `a history cut off is asked for again after an hour, a short whole one after a day`() = runBlocking {
        fun repository(complete: Boolean, asked: MutableList<String>) = CandleRepository(
            Dao(), clock = { now },
            fallback = { _, _ -> null },
            whole = { s, _ -> asked += s; FetchedHistory(listOf(bar(monday, 182.0)), complete) },
        )
        for ((complete, again) in listOf(false to 2, true to 1)) {
            now = at(tuesday, 9, 0)
            val asked = ArrayList<String>()
            val tested = repository(complete, asked)
            tested.testBars("AAA")
            assertEquals(!complete, tested.cutShort("aaa"))
            now += 30 * 60 * 1000
            tested.testBars("AAA")
            assertEquals(1, asked.size)
            now += 60 * 60 * 1000
            tested.testBars("AAA")
            assertEquals(again, asked.size)
            // A day on, both are asked, the whole one having brought nothing new.
            now += 24 * 60 * 60 * 1000
            tested.testBars("AAA")
            assertEquals(again + 1, asked.size)
            now += 2 * 60 * 60 * 1000
            tested.testBars("AAA")
            assertEquals(if (complete) again + 1 else again + 2, asked.size)
        }
    }

    /** Daily bars up to tuesday: 100 a share after [split] bars at 200, the newest [restated] of which already say 100. */
    private suspend fun splitHistory(split: Int, restated: Int): List<Double> {
        val count = CandleRepository.DEEP_BARS
        val bars = (0 until count).map { i ->
            val c = if (i < split && i < split - restated) 200.0 else 100.0
            Candle(monday.minusDays((count - 1 - i).toLong()).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), c, c, c, c, 1000.0)
        }
        now = at(monday, 18, 0)
        candles.keep("SPLIT", bars)
        return candles.testBars("SPLIT").map { it.close }
    }

    @Test
    fun `a split older than the top-up is restated for a test`() = runBlocking {
        // The top-ups since restated 60 bars of the old price, leaving a step far behind the split.
        assertEquals(listOf(100.0), splitHistory(split = 400, restated = 60).distinct())
    }

    @Test
    fun `a split the top-up has wholly restated is not restated twice`() = runBlocking {
        assertEquals(listOf(100.0), splitHistory(split = 40, restated = 40).distinct())
    }

    @Test
    fun `a split not yet restated at all is restated once`() = runBlocking {
        assertEquals(listOf(100.0), splitHistory(split = 450, restated = 0).distinct())
    }

    private val sources = object : AutoSources {
        override val hasHistory = false
        override suspend fun symbols(list: StockList) = listOf("AAA")
        override suspend fun bars(symbols: Collection<String>) = candles.dailySeries(symbols, finalOnly = true).first()
        override suspend fun indexSession(index: String, day: Long) = Unit
        override suspend fun topUp(symbol: String, full: Boolean) = candles.topUp(symbol, full)
        override suspend fun newestStored(symbol: String) = candles.newestStored(symbol)
        override suspend fun niftyNow() = emptyMap<LocalDate, Double>()
        override fun storedLong(symbol: String, upTo: Long): List<Candle>? = null
        override suspend fun longBars(symbol: String, upTo: Long) = emptyList<Candle>()
        override suspend fun keep(symbol: String, bars: List<Candle>) = Unit
        override suspend fun nifty() = emptyMap<LocalDate, Double>()
        override suspend fun shareFactors(symbol: String, from: LocalDate) = emptyList<Pair<LocalDate, Double>>()
        override suspend fun priceEvents(): PriceEvents? = null
        override suspend fun note(notices: List<DeskNotice>) = Unit
        override fun startLearning() = Unit
    }

    /** A trader holding AAA, through [after], stepped at the present time. */
    private fun step(after: LocalDate, verified: Set<String>): AutoState {
        val rule = Watched(Strategy.PRICE_SMA, listOf(10.0))
        val pick = Judged(rule, null, null)
        val held = PaperTrade(1, "AAA", true, 10, 180.0, 150.0, null, at(after, 15, 30), setup = rule.key, firstStop = 150.0)
        val state = AutoState.start(AutoSettings(), listOf("AAA"), after = after.toEpochDay()).copy(
            report = LearnReport(after.toEpochDay(), after.toEpochDay(), listOf(pick), 1), picks = listOf(pick),
            trades = listOf(held), verified = verified,
        )
        var text: String? = state.encode()
        val store = object : AutoStore {
            override fun read() = text
            override fun write(next: String?) {
                text = next
            }
            override fun setAside(text: String) = Unit
        }
        runBlocking { AutoTraderRepository(store, sources, folder.newFolder(), clock = { now }).tick() }
        return AutoState.decode(text)!!
    }

    @Test
    fun aBarFetchedMidSessionIsNeverCalledTheLastClose() = runBlocking {
        candles.topUp("AAA")
        now = at(tuesday, 20, 0)
        answering = false
        suspend fun close() = lastClose(candles.dailyBars("AAA", upToLastClose = true), now)
        assertEquals(182.0 to MarketClock.closeMillis(monday), close())
        answering = true
        exchange = listOf(bar(monday, 182.0), bar(tuesday, 183.23))
        candles.topUp("AAA")
        assertEquals(183.23 to MarketClock.closeMillis(tuesday), close())
    }

    @Test
    fun barsSavedAtTwoAndAtTwentyFiveToFourAreShownButNeverTradedOn() = runBlocking {
        candles.topUp("AAA")
        assertEquals("a chart at 14:00 has today", 170.0, shown(), 0.0)
        assertEquals(listOf(182.0), stored())
        now = at(tuesday, 15, 35)
        exchange = listOf(bar(monday, 182.0), bar(tuesday, 206.57))
        candles.topUp("AAA")
        assertEquals(206.57, shown(), 0.0)
        assertEquals(listOf(182.0), stored())
        now = at(tuesday, 16, 5)
        assertEquals("still on the chart", 206.57, shown(), 0.0)
        assertEquals(listOf(182.0), finals())
        exchange = listOf(bar(monday, 182.0), bar(tuesday, 183.23))
        val state = step(after = monday, verified = setOf("AAA"))
        assertEquals(tuesday.toEpochDay(), state.lastSession)
        assertEquals(183.23, state.closes.getValue("AAA").last().second, 0.0)
        assertEquals(183.23, shown(), 0.0)
        assertEquals(listOf(182.0, 183.23), stored())
    }

    @Test
    fun aHalfFormedBarLeftByAnOlderVersionIsDownloadedAgainBeforeItIsUsed() = runBlocking {
        // As the earlier code left it: written straight to the table during the session.
        dao.upsertAll(listOf(bar(monday, 182.0), bar(tuesday, 206.57)).map {
            CandleEntity("AAA", CandleInterval.DAY.wireName, it.openTimeMillis, it.open, it.high, it.low, it.close, it.volume)
        })
        now = at(tuesday, 16, 5)
        answering = false
        val waiting = step(after = monday, verified = emptySet())
        assertEquals("not used while it cannot be checked", monday.toEpochDay(), waiting.lastSession)
        answering = true
        // An answer that stops at Monday leaves the old Tuesday bar where it was, so it is still not used.
        exchange = listOf(bar(monday, 182.0))
        val short = step(after = monday, verified = emptySet())
        assertEquals(monday.toEpochDay(), short.lastSession)
        assertFalse("AAA" in short.verified)
        now = at(tuesday, 16, 30)
        exchange = listOf(bar(monday, 182.0), bar(tuesday, 183.23))
        val state = step(after = monday, verified = emptySet())
        assertEquals(183.23, state.closes.getValue("AAA").last().second, 0.0)
        assertTrue("AAA" in state.verified)
    }

    @Test
    fun aSessionIsAddedOnlyFromAQuoteTakenAtOrAfterTheClose() = runBlocking {
        now = at(monday, 16, 5)
        exchange = listOf(bar(monday, 182.0))
        candles.topUp("AAA")
        now = at(tuesday, 16, 5)
        fun quote(hour: Int, minute: Int) = DeskPayload(
            symbol = "AAA", kind = "quote", timestampMillis = at(tuesday, hour, minute), ltp = 183.23, previousClose = 182.0, volume = 5,
        )
        candles.addSession(listOf(quote(15, 20)))
        assertEquals(listOf(182.0), stored())
        candles.addSession(listOf(quote(15, 30)))
        assertEquals(listOf(182.0, 183.23), stored())
    }

    @Test
    fun onceADayWorkWaitsForTodaysFinalBar() {
        assertFalse(MarketClock.isClosedAndSettled(at(tuesday, 15, 45)))
        assertTrue(MarketClock.isClosedAndSettled(at(tuesday, 16, 0)))
        assertFalse("not the next morning", MarketClock.isClosedAndSettled(at(tuesday, 9, 0)))
    }

    @Test
    fun aStoredHistoryIsCurrentByItsLastBarNotItsAge() {
        val monday915 = bar(monday, 182.0).openTimeMillis
        // Read at 16:05 before the exchange published Tuesday: still to be asked for.
        assertFalse(historyCurrent(monday915, at(tuesday, 16, 5), at(tuesday, 18, 0)))
        assertTrue(historyCurrent(bar(tuesday, 1.0).openTimeMillis, at(tuesday, 16, 5), at(tuesday, 18, 0)))
        // Read long after and still ending on Monday: the stock did not trade.
        assertTrue(historyCurrent(monday915, at(tuesday, 22, 30), at(tuesday, 23, 0)))
        assertFalse(MarketClock.isFinalDaily(monday915, at(monday, 15, 59)))
        assertTrue(MarketClock.isFinalDaily(monday915, at(monday, 16, 0)))
    }
}
