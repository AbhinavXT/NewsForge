package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.ipo.IpoBoard
import com.abhinavxt.newsforge.core.ipo.IpoListing
import com.abhinavxt.newsforge.core.ipo.IpoStatus
import com.abhinavxt.newsforge.core.market.FlowDay
import com.abhinavxt.newsforge.core.market.MorningBrief
import com.abhinavxt.newsforge.core.scan.MarketMovers
import com.abhinavxt.newsforge.core.scan.Mover
import com.abhinavxt.newsforge.core.market.PreOpenRow
import com.abhinavxt.newsforge.core.market.PreOpenSnapshot
import com.abhinavxt.newsforge.core.plan.JournalEntry
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class MarketAnswersTest {
    private fun millis(day: Int, hour: Int = 12) =
        LocalDateTime.of(2026, 12, day, hour, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    // Thursday the 24th.
    private val now = millis(24)

    private fun snapshot(stamp: String) = PreOpenSnapshot(
        listOf(
            PreOpenRow("BEL", 390.0, 405.0, -3.7, 1, 1, 1),
            PreOpenRow("TCS", 4040.0, 4000.0, 1.0, 1, 1, 1),
        ),
        null, stamp, 1, 1, now,
    )

    private val trade = JournalEntry(1, "BEL", "", true, 405.0, 398.0, 10, millis(23))

    @Test
    fun `pre-open names yours and a stop the gap goes through`() {
        val text = MarketAnswers.preOpen(snapshot("24-Dec-2026 09:07:59"), setOf("TCS"), listOf(trade), emptyList(), true, now).text
        assertTrue(text, "Yours: TCS +1.00%" in text)
        assertTrue(text, "through the ₹398.00 stop of your logged trade" in text)
    }

    @Test
    fun `a trade entered after the auction is not judged against it`() {
        val later = trade.copy(openedAtMillis = millis(24, 11))
        val text = MarketAnswers.preOpen(snapshot("24-Dec-2026 09:07:59"), emptySet(), listOf(later), emptyList(), true, now).text
        assertFalse(text, "stop of your" in text)
    }

    @Test
    fun `figures from hours earlier are not recent`() {
        assertTrue(MarketAnswers.recent(now - 10 * 60_000, now))
        assertFalse(MarketAnswers.recent(millis(24, 10), now))
        // After the close only figures read after it are the session's.
        assertTrue(MarketAnswers.recent(millis(24, 16), millis(24, 20)))
        assertFalse(MarketAnswers.recent(millis(24, 11), millis(24, 20)))
        // Yesterday's, once today's market is open.
        assertFalse(MarketAnswers.recent(millis(23, 20), now))
    }

    @Test
    fun `an empty brief without prices says so`() {
        val empty = MorningBrief(LocalDate.of(2026, 12, 24), now, emptyList(), emptyList())
        assertTrue("could not be read" in MarketAnswers.brief(empty, emptyList(), false, now).text)
        assertTrue("No stock stands out." in MarketAnswers.brief(empty, emptyList(), true, now).text)
    }

    @Test
    fun `a list cut at the source says at least`() {
        val high = Mover("BEL", 1.0, 1.0, null, null, null, null, null)
        val movers = MarketMovers(
            "NIFTY 500", now, 500, emptyList(), emptyList(), List(15) { high }, List(7) { high }, emptyList(), emptyList(),
            leaders = listOf(high), laggards = listOf(high),
        )
        val text = MarketAnswers.movers(movers, now).text
        assertTrue(text, "and at least 10 more" in text)
        assertTrue(text, "BEL and 2 more" in text)
    }

    @Test
    fun `an old pre-open says its day and judges no stop`() {
        val text = MarketAnswers.preOpen(snapshot("23-Dec-2026 09:07:59"), emptySet(), listOf(trade), emptyList(), false, now).text
        assertTrue(text, "pre-open of 23 Dec, not today's" in text)
        assertTrue(text, "NSE did not answer" in text)
        assertFalse(text, "stop of your" in text)
    }

    @Test
    fun `figures from an earlier session carry its date`() {
        assertEquals("as of 12:00", MarketAnswers.stamp(now, now))
        assertEquals("session of 25 Dec", MarketAnswers.stamp(millis(26), millis(26)))
        assertEquals("session of 23 Dec", MarketAnswers.stamp(millis(24, 8), millis(24, 8)))
    }

    @Test
    fun `a stock brief names each missing part`() {
        val text = MarketAnswers.stockBrief("BEL", null, null, null, null, null, null).text
        for (part in listOf("no price", "Valuation: could not", "News: could not", "Next event: could not", "Alerts: could not", "Open trades: could not")) {
            assertTrue(part, part in text)
        }
    }

    @Test
    fun `flows that could not be read say so over the kept days`() {
        val days = listOf(FlowDay(LocalDate.of(2026, 12, 23), -1200.0, 900.0))
        val text = MarketAnswers.flows(days, read = false).text
        assertTrue(text, text.startsWith("NSE's figure could not be read. Kept days:\n23 Dec: FII sold ₹1,200 cr"))
        assertTrue(text, "5 sessions: not enough days kept." in text)
    }

    @Test
    fun `calendar keeps yours within two weeks`() {
        fun results(symbol: String, day: Int) = UpcomingEvent("$symbol$day", symbol, EventType.RESULTS, "Results", millis(day), "x")
        val events = listOf(results("BEL", 28), results("TCS", 28), results("BEL", 23))
        val answer = MarketAnswers.calendar(events, setOf("BEL"), null, now)
        assertTrue(answer.text, "28 Dec BEL: Results" in answer.text)
        assertFalse(answer.text, "TCS" in answer.text || "23 Dec" in answer.text)
        assertTrue(answer.text, "(expected)" in answer.text)
        assertEquals("Nothing on the calendar for INFY in the next 14 days.", MarketAnswers.calendar(events, emptySet(), "INFY", now).text)
    }

    @Test
    fun `ipo list drops closed bidding and marks the premium unofficial`() {
        fun issue(name: String, status: IpoStatus, close: Int) = IpoListing(
            1, name, status, IpoBoard.MAINBOARD, 120.0, 20.0, 16.7, null, 100, null, 3.2,
            LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, close), null, null, source = "x",
        )
        val list = listOf(issue("Alpha", IpoStatus.OPEN, 28), issue("Beta", IpoStatus.OPEN, 22))
        val text = MarketAnswers.ipos(list, "x", now, "", now).text
        assertTrue(text, "Alpha" in text && "unofficial" in text)
        assertFalse(text, "Beta" in text)
        assertTrue(MarketAnswers.ipos(list, "x", now, "gamma", now).text.startsWith("No issue matching"))
    }

    @Test
    fun `holidays not yet read`() {
        assertTrue("has not been read" in MarketAnswers.holidays(emptySet(), now).text)
    }

    @Test
    fun `the shade's part of the pre-open says nothing of the reader's stocks or stops`() {
        val answer = MarketAnswers.preOpen(snapshot("24-Dec-2026 09:07:59"), setOf("TCS"), listOf(trade), emptyList(), true, now)
        val shade = answer.shade!!
        assertTrue(shade, "Pre-open of F&O stocks" in shade && "Biggest: " in shade)
        assertFalse(shade, "Yours" in shade || "stop" in shade || "None of yours" in shade)
        // The same for a reader with no stock and no trade, so it cannot tell the two apart.
        assertEquals(shade, MarketAnswers.preOpen(snapshot("24-Dec-2026 09:07:59"), emptySet(), emptyList(), emptyList(), true, now).shade)
        val line = DeskCommands.parse("preopen") as DeskLine.Run
        assertEquals(shade, DeskSchedules.shadeText(line, answer))
    }
}
