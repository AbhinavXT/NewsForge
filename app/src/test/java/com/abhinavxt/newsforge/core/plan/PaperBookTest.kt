package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperBookTest {
    private val opened = 1_766_550_000_000L // 24 Dec 2025, ~09:50 IST
    private val trade = PaperTrade(1, "INFY", true, 10, 100.0, stop = 95.0, target = 110.0, openedAtMillis = opened)

    private fun quote(ltp: Double, low: Double, high: Double, at: Long) =
        DeskPayload(symbol = "INFY", kind = "quote", timestampMillis = at, ltp = ltp, dayLow = low, dayHigh = high)

    /** [t] held unread since the 25th. */
    private fun marked(t: PaperTrade) = listOf(t.copy(unreadSince = PaperBook.istDay(nextDay)))

    private val noEvents = mapOf("INFY" to emptyList<Pair<java.time.LocalDate, Double>>())

    @Test
    fun sameDayUsesOnlyTheLastPrice() {
        // The day's low of 90 may have come before the entry, so it must not stop the trade out.
        val none = PaperBook.advance(listOf(trade), mapOf("INFY" to quote(101.0, 90.0, 102.0, opened + 60_000)), opened + 60_000)
        assertTrue(none.single().open)
        val hit = PaperBook.advance(listOf(trade), mapOf("INFY" to quote(94.0, 90.0, 102.0, opened + 60_000)), opened + 60_000).single()
        assertEquals("Stop", hit.exitReason)
        assertEquals(PaperBook.slipped(94.0, buying = false), hit.exit!!, 1e-9)
    }

    @Test
    fun laterDaysUseTheRangeAndAssumeTheStopFirst() {
        val nextDay = opened + 86_400_000L
        val hit = PaperBook.advance(listOf(trade), mapOf("INFY" to quote(105.0, 94.0, 111.0, nextDay)), nextDay).single()
        assertEquals("Stop", hit.exitReason)
        assertEquals(PaperBook.slipped(95.0, buying = false), hit.exit!!, 1e-9)
        val target = PaperBook.advance(listOf(trade), mapOf("INFY" to quote(109.0, 99.0, 111.0, nextDay)), nextDay).single()
        assertEquals("Target", target.exitReason)
        assertEquals(110.0, target.exit!!, 1e-9)
    }

    @Test
    fun aGapPastTheStopFillsAtTheOpen() {
        val nextDay = opened + 86_400_000L
        val long = PaperBook.advance(listOf(trade), mapOf("INFY" to quote(91.0, 89.0, 92.0, nextDay).copy(dayOpen = 90.0)), nextDay, shares = noEvents).single()
        assertEquals(PaperBook.slipped(90.0, buying = false), long.exit!!, 1e-9)
        val short = trade.copy(long = false, stop = 105.0, target = 90.0)
        val covered = PaperBook.advance(listOf(short), mapOf("INFY" to quote(111.0, 109.0, 112.0, nextDay).copy(dayOpen = 110.0)), nextDay).single()
        assertEquals(PaperBook.slipped(110.0, buying = true), covered.exit!!, 1e-9)
    }

    @Test
    fun statsCountCashEquityAndR() {
        val closed = trade.copy(exit = 110.0, closedAtMillis = opened + 1)
        val open = trade.copy(id = 2, symbol = "TCS", entry = 200.0, stop = null)
        val s = PaperBook.stats(10_000.0, listOf(closed, open), mapOf("TCS" to 210.0))
        assertEquals(100.0 - closed.charges, s.realised, 1e-9)
        assertEquals(100.0, s.unrealised, 1e-9)
        assertEquals(10_200.0 - closed.charges, s.equity, 1e-9)
        assertEquals(2.0, s.averageR!!, 1e-9)
        assertEquals(1.0, s.winRate!!, 1e-9)
    }

    @Test
    fun sizesByRiskCappedByCash() {
        assertEquals(400, PaperBook.sizeFor(100.0, 95.0, 2000.0, 1_000_000.0))
        assertEquals(100, PaperBook.sizeFor(100.0, 95.0, 2000.0, 10_000.0))
    }

    @Test
    fun storageRoundTrips() {
        val trades = listOf(trade, trade.copy(id = 2, long = false, stop = null, exit = 90.0, closedAtMillis = 5, exitReason = "Target", setup = "a|b"))
        val (cash, back) = PaperBook.decode(PaperBook.encode(500_000.0, trades))
        assertEquals(500_000.0, cash, 1e-9)
        assertEquals(trades.map { it.copy(setup = it.setup.replace('|', '/')) }, back)
    }

    @Test
    fun aLimitFillsOnlyWhenThePriceTradesThroughIt() {
        val order = trade.copy(entry = 98.0, limit = 98.0, pending = true)
        val at = opened + 60_000
        fun after(ltp: Double) = PaperBook.advance(listOf(order), mapOf("INFY" to quote(ltp, 90.0, 102.0, at)), at).single()
        // The day's low of 90 came before the order, and a touch of 98 is not a fill.
        assertTrue(after(99.0).pending)
        assertTrue(after(98.0).pending)
        val filled = after(97.9)
        assertEquals(false, filled.pending)
        assertEquals(98.0, filled.entry, 1e-9)
    }

    @Test
    fun anOrderPlacedOvernightFillsAtTheNextOpen() {
        val placed = opened + 8 * 3_600_000L
        val order = trade.copy(openedAtMillis = placed, pending = true)
        val evening = PaperBook.advance(listOf(order), mapOf("INFY" to quote(101.0, 99.0, 103.0, placed + 60_000)), placed + 60_000, shares = noEvents).single()
        assertTrue(evening.pending)
        val morning = opened + 86_400_000L
        val filled = PaperBook.advance(listOf(order), mapOf("INFY" to quote(104.0, 101.0, 105.0, morning).copy(dayOpen = 102.0)), morning, shares = noEvents).single()
        assertEquals(PaperBook.slipped(102.0, buying = true), filled.entry, 1e-9)
    }

    @Test
    fun aTrailingStopFollowsUpAndNeverDown() {
        val trailing = trade.copy(target = null, trail = 5.0)
        fun step(t: PaperTrade, ltp: Double, minute: Int) =
            PaperBook.advance(listOf(t), mapOf("INFY" to quote(ltp, ltp, ltp, opened + minute * 60_000)), opened + minute * 60_000).single()
        val up = step(trailing, 108.0, 1)
        assertEquals(103.0, up.stop!!, 1e-9)
        val dip = step(up, 104.0, 2)
        assertEquals(103.0, dip.stop!!, 1e-9)
        val out = step(dip, 102.0, 3)
        assertEquals("Trailing stop", out.exitReason)
        // R stays counted against the first stop, five rupees away.
        assertEquals((PaperBook.slipped(102.0, buying = false) - 100) / 5, out.rMultiple!!, 1e-9)
        assertEquals(1.6, out.bestR!!, 1e-9)
    }

    @Test
    fun intradaySquaresOffAtTwentyPastThree() {
        val at = opened + (5 * 60 + 31) * 60_000L // 15:21
        val out = PaperBook.advance(listOf(trade.copy(intraday = true)), mapOf("INFY" to quote(101.0, 99.0, 102.0, at)), at).single()
        assertEquals("Square-off", out.exitReason)
    }

    @Test
    fun closingPartLeavesTheRestOpen() {
        val after = PaperBook.close(listOf(trade), 1, 4, 105.0, opened + 60_000)
        assertEquals(6, after.single { it.open }.quantity)
        assertEquals(4, after.single { !it.open }.quantity)
        assertEquals(2, after.map { it.id }.distinct().size)
    }

    @Test
    fun chargesMatchTheBrokersArithmetic() {
        // ₹1,00,000 bought and ₹1,10,000 sold on a later day: no brokerage, STT 210, stamp 15, fees 6.657, GST 1.198, DP 15.34.
        val held = trade.copy(quantity = 1000, exit = 110.0, closedAtMillis = opened + 2 * 86_400_000L)
        assertEquals(210 + 15 + 6.657 + 1.19826 + 15.34, held.charges, 1e-6)
        // The same in a day: brokerage 20 a side, STT 27.5, stamp 3, GST on brokerage and fees.
        val day = held.copy(closedAtMillis = opened + 60_000)
        assertEquals(40 + 27.5 + 3 + 6.657 + (40 + 6.657) * 0.18, day.charges, 1e-6)
    }

    @Test
    fun aBookSavedBeforeLimitOrdersStillOpens() {
        val new = PaperBook.encode(500_000.0, listOf(trade))
        val old = new.lines().joinToString("\n") { line -> if (line.count { it == '|' } > 11) line.split("|").take(12).joinToString("|") else line }
        assertEquals(500_000.0 to listOf(trade), PaperBook.decode(old))
        val full = trade.copy(pending = true, limit = 98.0, trail = 2.0, intraday = true, best = 104.0, worst = 97.0, note = "early", stop = 99.0, firstStop = 95.0)
        assertEquals(listOf(full), PaperBook.decode(PaperBook.encode(1.0, listOf(full))).second)
    }
    @Test
    fun wholeDayChecksTheEntryDaysLow() {
        val order = trade.copy(openedAtMillis = opened + 8 * 3_600_000L, pending = true, target = null)
        val morning = opened + 86_400_000L
        val quotes = mapOf("INFY" to quote(101.0, 90.0, 105.0, morning).copy(dayOpen = 100.0))
        assertTrue(PaperBook.advance(listOf(order), quotes, morning, shares = noEvents).single().open)
        val stopped = PaperBook.advance(listOf(order), quotes, morning, wholeDay = true, shares = noEvents).single()
        assertEquals("Stop", stopped.exitReason)
        assertEquals(PaperBook.slipped(95.0, buying = false), stopped.exit!!, 1e-9)
    }

    @Test
    fun aRescaledTradeSplitsItsPriceByTheFactor() {
        val split = PaperBook.rescaled(trade.copy(trail = 5.0, best = 104.0), 5.0)
        assertEquals(50, split.quantity)
        assertEquals(20.0, split.entry, 1e-9)
        assertEquals(19.0, split.stop!!, 1e-9)
        assertEquals(22.0, split.target!!, 1e-9)
        assertEquals(1.0, split.trail!!, 1e-9)
        assertEquals(20.8, split.best!!, 1e-9)
        assertEquals(1000.0, split.cost, 1e-9)
        // 1 bonus for 2 on 25 shares is 37.5: 37 at 66.67 are kept, and the half share's 33.33 returns to cash.
        val bonus = PaperBook.rescaled(trade.copy(quantity = 25), 1.5)
        assertEquals(37, bonus.quantity)
        assertEquals(200.0 / 3, bonus.entry, 1e-9)
        assertEquals(37 * 200.0 / 3, bonus.cost, 1e-9)
        assertEquals(10_000 - 37 * 200.0 / 3, PaperBook.stats(10_000.0, listOf(bonus), emptyMap()).cash, 1e-9)
        // R is the same before and after: 105 on the old scale is 70 on the new, one R either way.
        assertEquals(1.0, bonus.rAt(70.0)!!, 1e-9)
    }

    @Test
    fun aTradeWithNoWholeShareLeftIsClosedAtItsEntry() {
        val gone = PaperBook.rescaled(trade.copy(quantity = 1), 0.5, nextDay)
        assertEquals(false, gone.open)
        assertEquals(1, gone.quantity)
        assertEquals(0.0, gone.realised!!, 1e-9)
        assertEquals(PaperBook.TOO_FEW_SHARES, gone.exitReason)
    }

    @Test
    fun chargePartsAddUpToTheTotal() {
        val held = trade.copy(quantity = 1000, exit = 110.0, closedAtMillis = opened + 2 * 86_400_000L)
        val parts = PaperCosts.parts(held).toMap()
        assertEquals(210.0, parts.getValue("Securities transaction tax"), 1e-6)
        assertEquals(15.34, parts.getValue("Depository fee"), 1e-9)
        assertEquals(held.charges, parts.values.sum(), 1e-9)
        assertTrue(PaperCosts.parts(trade).isEmpty())
    }

    @Test
    fun toCloseMatchesTheChargeOfTheClosedTrade() {
        val closed = trade.copy(exit = 110.0, closedAtMillis = opened + 86_400_000L)
        assertEquals(closed.charges, PaperCosts.toClose(trade, 110.0), 1e-9)
        // ₹1,25,000 each way: STT 250, stamp 18.75, fees 7.925, GST 1.4265, DP 15.34, halved, plus 5 bp of slippage.
        assertEquals((250 + 18.75 + 7.925 + 1.4265 + 15.34) / 2 / 125_000 * 10_000 + 5, PaperCosts.sideBps(125_000.0), 1e-6)
    }

    private val nextDay = opened + 86_400_000L
    private val exDate = java.time.LocalDate.of(2025, 12, 25)

    private fun exQuote(price: Double, at: Long = nextDay) =
        mapOf("INFY" to quote(price, price * 0.99, price * 1.01, at).copy(dayOpen = price, previousClose = 100.0))

    @Test
    fun aOneForOneBonusKeepsTheMoneyAndDoesNotHitTheStop() {
        val events = mapOf("INFY" to listOf(exDate to 2.0))
        val after = PaperBook.advance(listOf(trade), exQuote(50.0), nextDay, shares = events).single()
        assertTrue(after.open)
        assertEquals(20, after.quantity)
        assertEquals(50.0, after.entry, 1e-9)
        assertEquals(47.5, after.stop!!, 1e-9)
        assertEquals(55.0, after.target!!, 1e-9)
        assertEquals(1000.0, after.cost, 1e-9)
    }

    @Test
    fun aOneToFiveSplitKeepsTheMoneyAndDoesNotHitTheStop() {
        val after = PaperBook.advance(listOf(trade), exQuote(20.0), nextDay, shares = mapOf("INFY" to listOf(exDate to 5.0))).single()
        assertTrue(after.open)
        assertEquals(50, after.quantity)
        assertEquals(19.0, after.stop!!, 1e-9)
        assertEquals(1000.0, after.cost, 1e-9)
    }

    @Test
    fun anEventIsNotAppliedTwice() {
        val events = mapOf("INFY" to listOf(exDate to 2.0))
        val once = PaperBook.advance(listOf(trade), exQuote(50.0), nextDay, shares = events)
        val saved = PaperBook.decode(PaperBook.encode(1.0, once)).second
        assertTrue(PaperBook.sharesDue(saved, exQuote(50.0, nextDay + 60_000)).isEmpty())
        val again = PaperBook.advance(saved, exQuote(50.0, nextDay + 60_000), nextDay + 60_000, shares = events)
        val later = PaperBook.advance(again, exQuote(50.0, nextDay + 86_400_000L), nextDay + 86_400_000L, shares = events).single()
        assertEquals(20, later.quantity)
        assertEquals(47.5, later.stop!!, 1e-9)
        // Bought on the ex-date, at the new price: nothing to restate.
        val bought = trade.copy(entry = 50.0, stop = 47.5, target = null, openedAtMillis = nextDay)
        val held = PaperBook.advance(listOf(bought), exQuote(50.0, nextDay + 86_400_000L), nextDay + 86_400_000L, shares = events).single()
        assertEquals(10, held.quantity)
    }

    @Test
    fun aWaitingOrderIsRestatedBeforeItFills() {
        val order = trade.copy(openedAtMillis = opened + 8 * 3_600_000L, pending = true, stop = 95.0, target = null)
        assertEquals(setOf("INFY"), PaperBook.sharesDue(listOf(order), exQuote(50.0)).keys)
        val filled = PaperBook.advance(listOf(order), exQuote(50.0), nextDay, shares = mapOf("INFY" to listOf(exDate to 2.0))).single()
        assertEquals(20, filled.quantity)
        assertEquals(PaperBook.slipped(50.0, buying = true), filled.entry, 1e-9)
        assertEquals(47.5, filled.stop!!, 1e-9)
    }

    @Test
    fun aSplitLikeGapIsNotActedOnWhileEventsCannotBeRead() {
        assertEquals(marked(trade), PaperBook.advance(listOf(trade), exQuote(50.0), nextDay))
        // The exchange may restate yesterday's close too; the trade's own prices still show the gap.
        val restated = mapOf("INFY" to exQuote(50.0).getValue("INFY").copy(previousClose = 50.0))
        assertEquals(marked(trade), PaperBook.advance(listOf(trade), restated, nextDay))
        // An ordinary fall still stops out, and so does a halving the exchange says was no split.
        assertEquals("Stop", PaperBook.advance(listOf(trade), exQuote(94.0), nextDay).single().exitReason)
        assertEquals("Stop", PaperBook.advance(listOf(trade), exQuote(50.0), nextDay, shares = mapOf("INFY" to emptyList())).single().exitReason)
    }

    /** Stop 95 trailing by 5; the next morning's high of 112 lifts it to 107, after a low of 99. */
    private fun raised() = PaperBook.advance(
        listOf(trade.copy(target = null, trail = 5.0)),
        mapOf("INFY" to quote(110.0, 99.0, 112.0, nextDay).copy(dayOpen = 100.0)), nextDay,
    )

    @Test
    fun aLowFromBeforeTheRaiseDoesNotSell() {
        val up = PaperBook.decode(PaperBook.encode(1.0, raised())).second
        assertEquals(107.0, up.single().stop!!, 1e-9)
        val at = nextDay + 60_000
        fun after(ltp: Double, low: Double) = PaperBook.advance(up, mapOf("INFY" to quote(ltp, low, 112.0, at).copy(dayOpen = 100.0)), at, shares = noEvents).single()
        assertTrue(after(109.0, 99.0).open)
        // The price itself, or a new low for the day, came after the raise.
        assertEquals(PaperBook.slipped(106.0, buying = false), after(106.0, 99.0).exit!!, 1e-9)
        assertEquals(PaperBook.slipped(107.0, buying = false), after(108.0, 98.0).exit!!, 1e-9)
    }

    @Test
    fun aNextDayGapStillSells() {
        val at = nextDay + 86_400_000L
        val out = PaperBook.advance(raised(), mapOf("INFY" to quote(101.0, 99.0, 102.0, at).copy(dayOpen = 100.0)), at, shares = noEvents).single()
        assertEquals("Trailing stop", out.exitReason)
        assertEquals(PaperBook.slipped(100.0, buying = false), out.exit!!, 1e-9)
    }

    @Test
    fun anOldSavedBookDecodes() {
        // The 22 fields written before shares and raises were remembered.
        val old = "cash=500000.0\n" + PaperBook.encode(1.0, listOf(trade)).lines()[1].split("|").take(22).joinToString("|")
        assertEquals(500_000.0 to listOf(trade), PaperBook.decode(old))
        val full = trade.copy(sharesAsOf = 20_447, raisedOn = 20_447, raisedPast = 99.0)
        assertEquals(listOf(full), PaperBook.decode(PaperBook.encode(1.0, listOf(full))).second)
    }

    /** 10 shares at 100, stop 90, and a 1 for 4 bonus opening at 80. */
    private val held = trade.copy(stop = 90.0, target = null)

    @Test
    fun aOneForFourBonusWaitsForItsEventsThenRestates() {
        assertEquals(marked(held), PaperBook.advance(listOf(held), exQuote(80.0), nextDay))
        val after = PaperBook.advance(listOf(held), exQuote(80.0), nextDay, shares = mapOf("INFY" to listOf(exDate to 1.25))).single()
        assertTrue(after.open)
        assertEquals(12, after.quantity)
        assertEquals(80.0, after.entry, 1e-9)
        assertEquals(72.0, after.stop!!, 1e-9)
    }

    @Test
    fun aOneForTwoBonusIsNotSoldWhileUnread() {
        assertEquals(marked(held), PaperBook.advance(listOf(held), exQuote(69.4), nextDay))
        val after = PaperBook.advance(listOf(held), exQuote(69.4), nextDay, shares = mapOf("INFY" to listOf(exDate to 1.5))).single()
        assertTrue(after.open)
        assertEquals(15, after.quantity)
        assertEquals(60.0, after.stop!!, 1e-9)
    }

    @Test
    fun aRealFallIsActedOnOnceTheEventsAreRead() {
        assertEquals(marked(held), PaperBook.advance(listOf(held), exQuote(80.0), nextDay))
        val out = PaperBook.advance(listOf(held), exQuote(80.0), nextDay, shares = noEvents).single()
        assertEquals("Stop", out.exitReason)
        assertEquals(80.0 * 0.9995, out.exit!!, 1e-9)
    }

    @Test
    fun aWaitingOrderDoesNotFillWhileUnread() {
        // A 1 for 10 bonus is only 1.1 times, under the gap: still no fill that would skip it for good.
        val order = trade.copy(openedAtMillis = opened + 8 * 3_600_000L, pending = true, stop = 90.0, target = null)
        assertEquals(marked(order), PaperBook.advance(listOf(order), exQuote(91.0), nextDay))
        val filled = PaperBook.advance(listOf(order), exQuote(91.0), nextDay, shares = mapOf("INFY" to listOf(exDate to 1.1))).single()
        assertEquals(11, filled.quantity)
        assertEquals(90.0 / 1.1, filled.stop!!, 1e-9)
    }

    @Test
    fun nothingHappensBeforeTheOpenOfANewDay() {
        // 08:50 the next morning.
        val early = nextDay - 3_600_000L
        assertEquals(listOf(held), PaperBook.advance(listOf(held), exQuote(85.0, early), early, shares = noEvents))
    }

    @Test
    fun oneExpensiveShareShowsNoFalseLoss() {
        val one = trade.copy(quantity = 1, entry = 20_000.0, stop = 18_000.0, target = null)
        val quotes = mapOf("INFY" to quote(13_333.33, 13_300.0, 13_400.0, nextDay).copy(dayOpen = 13_333.33, previousClose = 20_000.0))
        val after = PaperBook.advance(listOf(one), quotes, nextDay, shares = mapOf("INFY" to listOf(exDate to 1.5))).single()
        assertEquals(1, after.quantity)
        assertEquals(40_000.0 / 3, after.entry, 1e-9)
        assertEquals(0.0, after.pnlAt(13_333.33), 0.01)
    }

    @Test
    fun aStopRaisedPastThePriceSellsAtOnce() {
        val out = PaperBook.advance(
            listOf(trade.copy(target = null, trail = 5.0)),
            mapOf("INFY" to quote(105.0, 99.0, 112.0, nextDay).copy(dayOpen = 100.0)), nextDay,
        ).single()
        assertEquals("Trailing stop", out.exitReason)
        assertEquals(107.0, out.stop!!, 1e-9)
        assertEquals(105.0 * 0.9995, out.exit!!, 1e-9)
    }

    @Test
    fun aStopRaisedByHandIgnoresTheEarlierLow() {
        val quotes = mapOf("INFY" to quote(105.0, 99.0, 106.0, nextDay).copy(dayOpen = 100.0))
        val before = trade.copy(target = null)
        val raised = PaperBook.stopMoved(before, before.copy(stop = 102.0), quotes.getValue("INFY"), nextDay)
        assertTrue(PaperBook.advance(listOf(raised), quotes, nextDay).single().open)
        val at = nextDay + 60_000
        val out = PaperBook.advance(listOf(raised), mapOf("INFY" to quote(101.0, 99.0, 106.0, at).copy(dayOpen = 100.0)), at).single()
        assertEquals(101.0 * 0.9995, out.exit!!, 1e-9)
    }

    @Test
    fun aMissedSquareOffIsRestatedOnOneScale() {
        val day = trade.copy(intraday = true, stop = null, target = null)
        val events = mapOf("INFY" to listOf(exDate to 1.25))
        // The close may come on the old scale (100) or already restated (80): either way it is 80 for 12 shares.
        for (close in listOf(100.0, 80.0)) {
            val quotes = mapOf("INFY" to quote(80.0, 79.0, 81.0, nextDay).copy(dayOpen = 80.0, previousClose = close))
            val out = PaperBook.advance(listOf(day), quotes, nextDay, shares = events).single()
            assertEquals(12, out.quantity)
            assertEquals("Square-off", out.exitReason)
            assertEquals(80.0 * 0.9995, out.exit!!, 1e-9)
        }
        assertEquals(setOf("INFY"), PaperBook.sharesDue(listOf(day), exQuote(80.0)).keys)
        assertEquals(marked(day), PaperBook.advance(listOf(day), exQuote(80.0), nextDay))
    }

    @Test
    fun aQuoteOlderThanTheRestatementTriggersNothing() {
        val events = mapOf("INFY" to listOf(exDate to 2.0))
        val once = PaperBook.advance(listOf(trade), exQuote(50.0), nextDay, shares = events)
        // 08:50 on the ex-date, and the afternoon before: both still on the old price, far above the new target of 55.
        for (at in listOf(nextDay - 3_600_000L, opened + 3_600_000L)) {
            assertEquals(once, PaperBook.advance(once, mapOf("INFY" to quote(100.0, 99.0, 101.0, at)), nextDay, shares = events))
        }
    }

    @Test
    fun sharesAreReadGappedFirstTwelveAPassUntilOneFails() = kotlinx.coroutines.runBlocking {
        val due = (1..30).map { "S$it" }
        val asked = HashMap<String, Long>()
        val failed = HashMap<String, Long>()
        val first = PaperBook.readShares(due, setOf("S30"), asked, failed, 1_000) { it }
        assertEquals(12, first.size)
        assertTrue("S30" in first)
        val second = PaperBook.readShares(due, emptySet(), asked, failed, 2_000) { it }
        val third = PaperBook.readShares(due, emptySet(), asked, failed, 3_000) { it }
        assertEquals(due.toSet(), first.keys + second.keys + third.keys)
        var calls = 0
        assertTrue(PaperBook.readShares<String>(due, emptySet(), asked, failed, 4_000) { calls++; null }.isEmpty())
        assertEquals(1, calls)
    }

    /** 10:00 IST, [days] sessions or weekend days after 25 Dec 2025 (a Thursday in these tests' calendar). */
    private fun later(days: Int) = nextDay + days * 86_400_000L

    /** Placed at 17:50 on the 24th for 10 shares at about 100. */
    private val order = trade.copy(openedAtMillis = opened + 8 * 3_600_000L, pending = true, target = null)

    @Test
    fun anOrderReadAWeekLateIsCancelledAndTheCashComesBack() {
        val quotes = mapOf("INFY" to quote(140.0, 139.0, 141.0, later(7)).copy(dayOpen = 140.0))
        for ((events, reason) in listOf(null to PaperBook.NOT_FILLED_UNREAD, emptyList<Pair<java.time.LocalDate, Double>>() to PaperBook.NOT_FILLED)) {
            val out = PaperBook.advance(listOf(order), quotes, later(7), shares = events?.let { mapOf("INFY" to it) }.orEmpty(), cash = 1_000.0).single()
            assertEquals(false, out.open)
            assertEquals(reason, out.exitReason)
            val stats = PaperBook.stats(1_000.0, listOf(out), emptyMap())
            assertEquals(1_000.0, stats.cash, 1e-9)
            assertEquals(0, stats.closed)
            assertEquals(null, out.realised)
            assertEquals(listOf(out), PaperBook.decode(PaperBook.encode(1.0, listOf(out))).second)
        }
    }

    @Test
    fun anUnreadOrderWaitsForItsSessionThenIsCancelled() {
        val quotes = mapOf("INFY" to quote(101.0, 99.0, 102.0, nextDay).copy(dayOpen = 100.0))
        assertTrue(PaperBook.advance(listOf(order), quotes, nextDay).single().open)
        // 16:00 the same day.
        assertEquals(PaperBook.NOT_FILLED_UNREAD, PaperBook.advance(listOf(order), quotes, nextDay + 6 * 3_600_000L).single().exitReason)
    }

    @Test
    fun anOrderNeverSpendsMoreThanIsFree() {
        fun at(open: Double, cash: Double) = PaperBook.advance(
            listOf(order.copy(stop = null)), mapOf("INFY" to quote(open, open, open, nextDay).copy(dayOpen = open)), nextDay, shares = noEvents, cash = cash,
        ).single()
        // ₹1,000 free buys 7 shares at 140.07, not the 10 ordered.
        val gap = at(140.0, 1_000.0)
        assertEquals(7, gap.quantity)
        assertTrue(PaperBook.stats(1_000.0, listOf(gap), emptyMap()).cash >= 0)
        assertEquals(PaperBook.NOT_FILLED_CASH, at(1_100.0, 1_000.0).exitReason)
    }

    @Test
    fun aMissedSquareOffBooksItsOwnSessionsPrice() {
        val day = trade.copy(intraday = true, stop = null, target = null)
        fun quoted(at: Long) = mapOf("INFY" to quote(103.0, 102.0, 104.0, at).copy(dayOpen = 102.0, previousClose = 101.0))
        val next = PaperBook.advance(listOf(day), quoted(nextDay), nextDay).single()
        assertEquals(101.0 * 0.9995, next.exit!!, 1e-9)
        assertEquals(PaperBook.istDay(opened), PaperBook.istDay(next.closedAtMillis!!))
        // Five days on, 101 is no longer the 24th's close: the price and date are both today's.
        val late = PaperBook.advance(listOf(day), quoted(later(4)), later(4)).single()
        assertEquals(103.0 * 0.9995, late.exit!!, 1e-9)
        assertEquals(later(4), late.closedAtMillis)
    }

    @Test
    fun aOneForTenBonusIsHeldWhileUnreadAndRightOnceRead() {
        val held10 = trade.copy(target = null)
        assertEquals(marked(held10), PaperBook.advance(listOf(held10), exQuote(91.0), nextDay))
        val out = PaperBook.advance(listOf(held10), exQuote(91.0), nextDay, shares = mapOf("INFY" to listOf(exDate to 1.1))).single()
        assertTrue(out.open)
        assertEquals(11, out.quantity)
        assertEquals(95.0 / 1.1, out.stop!!, 1e-9)
    }

    /** A 20% fall, quoted [days] after the 25th. */
    private fun fallen(days: Int) = mapOf("INFY" to quote(80.0, 79.0, 81.0, later(days)).copy(dayOpen = 80.0, previousClose = 80.0))

    @Test
    fun aRealFallSellsOnTheFirstRead() {
        assertEquals("Stop", PaperBook.advance(listOf(held), fallen(0), later(0), shares = noEvents).single().exitReason)
    }

    @Test
    fun withNoAnswerEverATradeIsHeldThreeSessionsThenTradesNormally() {
        // The 25th, the 26th and Monday the 29th are the three sessions; the 30th is the fourth.
        var book = listOf(held)
        for (days in listOf(0, 1, 4)) book = PaperBook.advance(book, fallen(days), later(days))
        assertEquals(marked(held), book)
        val out = PaperBook.advance(book, fallen(5), later(5)).single()
        assertEquals("Stop", out.exitReason)
        assertEquals(80.0 * 0.9995, out.exit!!, 1e-9)
        assertEquals(PaperBook.UNREAD_NOTE, out.note)
        assertEquals(null, out.sharesAsOf)
    }

    @Test
    fun anEventReadAfterTheHoldEndsAppliesOnce() {
        val free = trade.copy(stop = null, target = null)
        val blind = PaperBook.advance(PaperBook.advance(listOf(free), fallen(0), later(0)), fallen(6), later(6))
        assertEquals(PaperBook.UNREAD_NOTE, blind.single().note)
        assertEquals(10, blind.single().quantity)
        val events = mapOf("INFY" to listOf(exDate to 1.25))
        var read = PaperBook.advance(blind, fallen(6), later(6), shares = events)
        read = PaperBook.advance(read, fallen(7), later(7), shares = events)
        assertEquals(12, read.single().quantity)
        assertEquals(80.0, read.single().entry, 1e-9)
        assertEquals("", read.single().note)
    }

    @Test
    fun aLimitOrderWaitsPastItsFirstSession() {
        val limit = order.copy(entry = 98.0, limit = 98.0)
        fun at(days: Int, low: Double) = mapOf("INFY" to quote(99.0, low, 100.0, later(days)).copy(dayOpen = 99.0))
        // Not reached on the 25th, looked at again after that close, then reached on the 29th.
        var book = PaperBook.advance(listOf(limit), at(0, 98.5), later(0) + 6 * 3_600_000L, shares = noEvents)
        assertEquals(98.0, book.single().limit!!, 1e-9)
        assertTrue(book.single().open && book.single().pending)
        val filled = PaperBook.advance(book, at(4, 97.0), later(4), shares = noEvents).single()
        assertEquals(false, filled.pending)
        assertEquals(98.0, filled.entry, 1e-9)

        // With its events never read it waits three sessions, then fills at its own price.
        book = listOf(limit)
        for (days in listOf(0, 1, 4)) book = PaperBook.advance(book, at(days, 97.0), later(days))
        assertEquals(marked(limit), book)
        assertEquals(98.0, PaperBook.advance(book, at(5, 97.0), later(5)).single().also { assertEquals(false, it.pending) }.entry, 1e-9)
    }

    /** 10 shares at 100, bought on the 24th, with a stop at 95; [days] after the 25th it quotes [price] after a 1:1 bonus. */
    private fun halved(days: Int, price: Double = 50.0) =
        mapOf("INFY" to quote(price, price * 0.99, price * 1.01, later(days)).copy(dayOpen = price, previousClose = price))

    @Test
    fun oneFailedReadAfterDaysOfflineDoesNotEndTheHold() {
        // Offline from the 24th; the first check is five sessions later, on 1 January.
        val mine = trade.copy(target = null, note = "mine")
        val held5 = PaperBook.advance(listOf(mine), halved(7), later(7)).single()
        assertTrue(held5.open)
        assertEquals(mine.copy(unreadSince = PaperBook.istDay(later(7))), held5)
        val read = PaperBook.advance(listOf(held5), halved(7), later(7), shares = mapOf("INFY" to listOf(exDate to 2.0))).single()
        assertEquals(20, read.quantity)
        assertEquals(50.0, read.entry, 1e-9)
        assertEquals("mine", read.note)
        assertEquals(null, read.unreadSince)
    }

    @Test
    fun theNoteAppearsOnlyWhenTheHoldEndsAndGoesOnceRead() {
        var book = listOf(trade.copy(stop = null, target = null, note = "mine · early"))
        for (days in listOf(0, 1, 4)) {
            book = PaperBook.advance(book, halved(days), later(days))
            assertEquals("mine · early", book.single().note)
        }
        book = PaperBook.advance(book, halved(5), later(5))
        assertEquals("mine · early · " + PaperBook.UNREAD_NOTE, book.single().note)
        book = PaperBook.advance(book, halved(5), later(5), shares = mapOf("INFY" to listOf(exDate to 2.0)))
        assertEquals("mine · early", book.single().note)
        assertEquals(null, book.single().unreadSince)
        assertEquals(20, book.single().quantity)
    }

    @Test
    fun aBookSavedBeforeUnreadSessionsWereKeptStillOpens() {
        val saved = trade.copy(sharesAsOf = 20_447, raisedOn = 20_447, raisedPast = 99.0)
        val old = "cash=1.0\n" + PaperBook.encode(1.0, listOf(saved)).lines()[1].split("|").take(25).joinToString("|")
        assertEquals(listOf(saved), PaperBook.decode(old).second)
        val marked = saved.copy(unreadSince = 20_448)
        assertEquals(listOf(marked), PaperBook.decode(PaperBook.encode(1.0, listOf(marked))).second)
    }

    @Test
    fun aStockWithAWaitingOrderIsAskedInTheFirstPass() = kotlinx.coroutines.runBlocking {
        val due = (1..30).map { "S$it" }
        val gapped = (1..15).map { "S$it" }.toSet()
        val failed = HashMap<String, Long>()
        val asked = ArrayList<String>()
        PaperBook.readShares(due, gapped, HashMap(), failed, 1_000, setOf("S30")) { asked += it; it }
        assertEquals("S30", asked.first())
        assertEquals(12, asked.size)
    }

    @Test
    fun anOrderNotYetAskedWaitsForTheNextSession() {
        fun quoted(days: Int) = mapOf("INFY" to quote(101.0, 99.0, 102.0, later(days)).copy(dayOpen = 100.0))
        // 16:00 on the 25th, its session: another stock failed first, so this one was never asked.
        val evening = later(0) + 6 * 3_600_000L
        val unasked = PaperBook.unasked(setOf("INFY"), emptySet(), mapOf("TCS" to evening), evening)
        assertEquals(setOf("INFY"), unasked)
        val waiting = PaperBook.advance(listOf(order), quoted(0), evening, unasked = unasked)
        assertTrue(waiting.single().open && waiting.single().pending)
        // Asked and refused, it is cancelled that evening.
        val refused = PaperBook.unasked(setOf("INFY"), emptySet(), mapOf("INFY" to evening), evening)
        assertEquals(PaperBook.NOT_FILLED_UNREAD, PaperBook.advance(listOf(order), quoted(0), evening, unasked = refused).single().exitReason)
        // Monday's session: cancelled, not filled, read or not, and even on Friday's stale quote.
        for ((quotes, events) in listOf(quoted(1) to noEvents, quoted(0) to noEvents, quoted(0) to emptyMap())) {
            val out = PaperBook.advance(waiting, quotes, later(1), shares = events, unasked = unasked).single()
            assertEquals(false, out.open)
            assertTrue(out.pending)
        }
    }

    @Test
    fun aWaitingOrderSetsAsideTheSameChargesAsTheTradeItBecomes() {
        assertTrue(PaperCosts.toClose(order) > 0)
        assertEquals(PaperCosts.toClose(order.copy(pending = false)), PaperCosts.toClose(order), 1e-9)
    }
}
