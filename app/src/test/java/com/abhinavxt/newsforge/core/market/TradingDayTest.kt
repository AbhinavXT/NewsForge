package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.plan.Journal
import com.abhinavxt.newsforge.core.plan.JournalEntry
import com.abhinavxt.newsforge.core.plan.PlanInputs
import com.abhinavxt.newsforge.core.plan.StopBasis
import com.abhinavxt.newsforge.core.plan.TradePlans
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Intraday
import com.abhinavxt.newsforge.core.scan.ScanSide
import com.abhinavxt.newsforge.core.scan.SignalTracker
import com.abhinavxt.newsforge.core.scan.TrackedSignal
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TradingDayTest {

    private val day: LocalDate = LocalDate.of(2026, 12, 21)
    private fun at(h: Int, m: Int): Long = day.atTime(LocalTime.of(h, m)).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    @Test
    fun `pre-open parse reads the auction price and computes the gap`() {
        val rows = listOf(
            mapOf("symbol" to "sbin", "IEP" to "0", "finalPrice" to "1030", "prevClose" to "1000",
                "finalQuantity" to "5000", "totalBuyQuantity" to "300", "totalSellQuantity" to "100"),
            mapOf("symbol" to "TCS", "IEP" to "3920", "prevClose" to "4000"),
            mapOf("symbol" to "BAD", "IEP" to "10", "prevClose" to "0"),
        )
        val snap = PreOpens.parse(rows, mapOf("advances" to "120", "declines" to "80", "statusMsg" to "Closed"), 0L)
        assertEquals(2, snap.rows.size)
        val sbin = snap.rows.first { it.symbol == "SBIN" }
        assertEquals(3.0, sbin.gapPercent, 1e-9)
        assertEquals(3.0, sbin.buySellRatio!!, 1e-9)
        assertEquals(-2.0, snap.rows.first { it.symbol == "TCS" }.gapPercent, 1e-9)
        assertEquals(listOf("SBIN", "TCS"), snap.gappers().map { it.symbol })
        assertEquals(120, snap.advances)
    }

    @Test
    fun `mood needs two points to call a side`() {
        val good = MarketMoods.read(MarketMoods.Inputs(300, 100, 0.8, 12.0, -2.0, 1500.0))!!
        assertEquals(MoodLevel.FAVOURABLE, good.level)
        assertEquals(4, good.score)
        val bad = MarketMoods.read(MarketMoods.Inputs(100, 300, -0.9, 19.0, 8.0, null))!!
        assertEquals(MoodLevel.AVOID_LONGS, bad.level)
        val mixed = MarketMoods.read(MarketMoods.Inputs(200, 180, 0.1, null, null, null))!!
        assertEquals(MoodLevel.MIXED, mixed.level)
        assertNull(MarketMoods.read(MarketMoods.Inputs(null, null, null, null, null, null)))
    }

    @Test
    fun `flag files parse and become warnings`() {
        val ban = TradeFlagParser.fnoBan("Securities in Ban For Trade Date 22-DEC-2026:\n1,AMBUJACEM\n2,SAIL\n")
        assertEquals(setOf("AMBUJACEM", "SAIL"), ban)
        val bands = TradeFlagParser.priceBands(
            "Symbol,Series,Security Name,Band,Remarks\nABC,EQ,\"Abc, Ltd\",5,-\nXYZ,EQ,Xyz,20,-\nABC,N1,Bond,No Band,-\n"
        )
        assertEquals(mapOf("ABC" to 5.0, "XYZ" to 20.0), bands)
        val delivery = TradeFlagParser.delivery(
            "SYMBOL, SERIES, DATE1, TTL_TRD_QNTY, DELIV_QTY, DELIV_PER\nSBIN, EQ, 19-Dec-2026, 100, 60, 60.00\nSBIN, BL, 19-Dec-2026, 1, 1, -\nTCS, EQ, x, 1, -, -\n" +
                "A2ZINFRA, BE, 19-Dec-2026, 100, 100, 100.00\nBOTH, EQ, x, 9, 3, 33.00\nBOTH, BE, x, 9, 9, 100.00\nGONE, BZ, x, 9, 9, 100.00\n"
        )
        assertEquals(mapOf("SBIN" to 60.0, "A2ZINFRA" to 100.0, "BOTH" to 33.0), delivery)
        val asm = TradeFlagParser.surveillance(listOf(mapOf("symbol" to "foo", "survCode" to "STASM (Stage I)", "asmSurvIndicator" to "Stage I")))
        assertEquals("STASM", asm["FOO"])

        val now = at(9, 0)
        val flags = TradeFlags(fnoBan = ban, priceBands = bands, surveillance = mapOf("ABC" to "LTASM"))
        val events = listOf(
            UpcomingEvent("1", "ABC", EventType.RESULTS, "Q3 results", now + 24 * 3600_000L, "x"),
            UpcomingEvent("2", "ABC", EventType.RESULTS, "Q4 results", now + 30L * 24 * 3600_000L, "x"),
        )
        val warnings = BuyerWarnings.of("ABC", flags, events, now)
        assertEquals(listOf("Surveillance", "5 % circuit", "Results"), warnings.map { it.label })
        assertEquals(listOf("F&O ban"), BuyerWarnings.of("SAIL", flags, events, now).map { it.label })
        assertTrue(BuyerWarnings.of("XYZ", flags, events, now).isEmpty())
    }

    @Test
    fun `position size rounds down and targets are multiples of risk`() {
        val plan = TradePlans.plan(PlanInputs(entry = 100.0, stop = 97.0, riskRupees = 1000.0, atr = 4.0))!!
        assertTrue(plan.long)
        assertEquals(333, plan.quantity)
        assertEquals(999.0, plan.riskRupees, 1e-9)
        assertEquals(listOf(103.0, 106.0, 109.0), plan.targets)
        assertTrue(plan.warnings.isEmpty())
        val own = plan.withQuantity(50)
        assertEquals(5000.0, own.capital, 1e-9)
        assertEquals(150.0, own.riskRupees, 1e-9)

        val capped = TradePlans.plan(PlanInputs(100.0, 99.0, 5000.0, maxCapital = 20000.0, atr = 10.0))!!
        assertEquals(200, capped.quantity)
        assertEquals(2, capped.warnings.size) // capped, and inside the noise

        val short = TradePlans.plan(PlanInputs(100.0, 102.0, 1000.0))!!
        assertFalse(short.long)
        assertEquals(98.0, short.targets[0], 1e-9)
        assertNull(TradePlans.plan(PlanInputs(100.0, 100.0, 1000.0)))

        assertEquals(94.0, TradePlans.stopFor(StopBasis.ATR, 100.0, null, null, null, null, 4.0)!!, 1e-9)
        assertNull(TradePlans.stopFor(StopBasis.VWAP, 100.0, 101.0, null, null, null, null))
    }

    private fun bar(h: Int, m: Int, high: Double, low: Double, close: Double, volume: Double) =
        Candle(at(h, m), close, high, low, close, volume)

    @Test
    fun `opening range break needs a closed bar through the range on volume`() {
        val bars = listOf(
            bar(9, 15, 101.0, 99.0, 100.0, 1000.0),
            bar(9, 20, 101.5, 99.5, 101.0, 1000.0),
            bar(9, 25, 101.2, 100.0, 100.5, 1000.0),
            bar(9, 30, 101.4, 100.2, 101.3, 3000.0), // inside the range
            bar(9, 35, 102.5, 101.0, 102.2, 2500.0), // through, on 1.67× volume
        )
        val range = Intraday.openingRange(bars)!!
        assertEquals(101.5, range.high, 1e-9)
        assertEquals(99.0, range.low, 1e-9)
        assertNull(Intraday.rangeBreak("X", bars, at(9, 38)))
        val hit = Intraday.rangeBreak("X", bars, at(9, 40))!!
        assertTrue(hit.up)
        assertEquals(at(9, 35), hit.barMillis)

        val thin = bars.dropLast(1) + bar(9, 35, 102.5, 101.0, 102.2, 1200.0)
        assertNull(Intraday.rangeBreak("X", thin, at(9, 45)))
        assertNull(Intraday.openingRange(bars.take(2)))
    }

    @Test
    fun `live bar replaces today's daily bar`() {
        val yesterday = Candle(day.minusDays(1).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), 99.0, 101.0, 98.0, 100.0, 1e6)
        val stale = Candle(day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), 100.0, 100.0, 100.0, 100.0, 1.0)
        val quote = DeskPayload(
            symbol = "X", kind = "exchange", timestampMillis = at(11, 0), ltp = 104.0,
            dayOpen = 101.0, dayHigh = 105.0, dayLow = 100.5, volume = 500_000L,
        )
        val live = Intraday.withLiveBar(listOf(yesterday, stale), quote, at(11, 0))
        assertEquals(2, live.size)
        assertEquals(104.0, live.last().close, 1e-9)
        assertEquals(105.0, live.last().high, 1e-9)
        assertEquals(listOf(yesterday), Intraday.withLiveBar(listOf(yesterday), null, at(11, 0)))
    }

    @Test
    fun `journal stats and round trip`() {
        val entries = listOf(
            JournalEntry(1, "SBIN", "ORB", true, 100.0, 98.0, 10, 0L, exit = 104.0, closedAtMillis = 1L),
            JournalEntry(2, "TCS", "ORB", true, 200.0, 190.0, 5, 0L, exit = 195.0, closedAtMillis = 2L),
            JournalEntry(3, "INFY", "VCP|pipe", false, 50.0, 52.0, 20, 0L, note = "two\nlines"),
        )
        val stats = Journal.stats(entries)
        assertEquals(1, stats.size)
        assertEquals(2, stats[0].trades)
        assertEquals(0.5, stats[0].winRate, 1e-9)
        assertEquals(0.75, stats[0].averageR, 1e-9) // (+2R + -0.5R) / 2
        assertEquals(15.0, stats[0].totalRupees, 1e-9) // +40 - 25

        val back = Journal.decode(Journal.encode(entries))
        assertEquals(3, back.size)
        assertEquals("VCP/pipe", back[2].setup)
        assertFalse(back[2].long)
        assertTrue(back[2].open)
        assertEquals(104.0, back[0].exit!!, 1e-9)
    }

    @Test
    fun `tracked signals score forward from the announced price`() {
        val base = day.minusDays(2)
        fun daily(offset: Long, close: Double) =
            Candle(base.plusDays(offset).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), close, close, close, close, 1.0)
        val bars = mapOf("X" to listOf(daily(0, 100.0), daily(1, 102.0), daily(2, 101.0)))
        val signals = SignalTracker.record(
            emptyList(),
            listOf(
                TrackedSignal("X", "r", "Rule", ScanSide.BULL, base.toEpochDay(), 100.0),
                TrackedSignal("X", "r", "Rule", ScanSide.BULL, base.toEpochDay(), 100.0), // duplicate
            ),
        )
        assertEquals(1, signals.size)
        val record = SignalTracker.records(signals, bars).single()
        assertEquals(0.0, record.byHorizon[0]!!.first, 1e-9)
        assertEquals(2.0, record.byHorizon[1]!!.first, 1e-9)
        assertNull(record.byHorizon[3])
        assertEquals(signals, SignalTracker.decode(SignalTracker.encode(signals)))
        assertNotNull(Vix.from(listOf(mapOf("index" to "INDIA VIX", "last" to "13.62", "percentChange" to "1.66"))))
        assertEquals(-1200.0, InstitutionalFlows.fiiNet(InstitutionalFlows.parse(listOf(
            mapOf("category" to "DII", "netValue" to "900"), mapOf("category" to "FII/FPI", "netValue" to "-1,200.0"),
        )))!!, 1e-9)
    }
}
