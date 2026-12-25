package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.auto.AutoPageState
import com.abhinavxt.newsforge.core.kite.KiteSip
import com.abhinavxt.newsforge.core.plan.Journal
import com.abhinavxt.newsforge.core.plan.JournalEntry
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperTrade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TradeAnswersTest {
    private val usage = "usage"
    private val now = 1_766_640_000_000L
    private val open = JournalEntry(1_000_012_345L, "BEL", "", true, 405.0, 398.0, 250, now)

    private fun words(line: String) = line.split(' ')
    private fun refusal(block: () -> Unit) = assertThrows(DeskProblem::class.java) { block() }.message.orEmpty()

    @Test fun `size reads bare numbers as entry then stop`() {
        assertEquals(SizeAsk("BEL", 412.0, 404.0, null), TradeAnswers.size(words("BEL 412 404"), usage))
        val text = TradeAnswers.sized("BEL", TradeAnswers.size(words("BEL entry=412 sl=404"), usage), null, 2000.0, 0.0, null, false).text
        assertTrue(text, "250 shares to buy" in text)
        assertTrue(text, "₹1.03 L" in text)
        assertTrue(text, "1R ₹420" in text)
    }

    @Test fun `size uses the price and an ATR stop when none is given, and refuses a stop on the entry`() {
        val text = TradeAnswers.sized("BEL", SizeAsk("BEL", null, null, 900.0), Mark(400.0, "last close", now), 2000.0, 0.0, 6.0, true).text
        assertTrue(text, "Stop ₹391" in text && "1.5 ATR" in text && "last close" in text && "loss you set" in text)
        assertEquals("The stop is the same as the entry.", refusal { TradeAnswers.sized("BEL", SizeAsk("BEL", 400.0, 400.0, null), null, 2000.0, 0.0, null, false) })
    }

    @Test fun `log refuses what it cannot take`() {
        assertTrue("below" in refusal { TradeAnswers.log(words("buy BEL 405 sl=410"), usage) })
        assertTrue("above" in refusal { TradeAnswers.log(words("sell BEL 405 sl=398"), usage) })
        assertTrue("qty=" in refusal { TradeAnswers.log(words("buy BEL 405"), usage) })
        assertTrue("stop=" in refusal { TradeAnswers.log(words("buy BEL 405 stop=398 qty=1"), usage) })
        assertTrue("whole" in refusal { TradeAnswers.log(words("buy BEL 405 qty=1.5"), usage) })
        assertTrue("above 0" in refusal { TradeAnswers.log(words("buy BEL -405 qty=1"), usage) })
        assertEquals(usage, refusal { TradeAnswers.log(words("hold BEL 405"), usage) })
        assertTrue("20%" in refusal { TradeAnswers.checkNear(41.0, "BEL", Mark(405.0, "NSE", now)) })
    }

    @Test fun `log sizes from risk, keeps no stop as the entry, and will not repeat or overfill`() {
        val ask = TradeAnswers.log(words("buy BEL 405 sl=398"), usage)
        assertEquals(285, TradeAnswers.logPlan(ask, 2000.0, 0.0).second)
        val bare = TradeAnswers.log(words("sell BEL 405 qty=10"), usage)
        assertNull(TradeAnswers.logPlan(bare, 2000.0, 0.0).first)
        val e = TradeAnswers.entry(listOf(open.copy(id = now)), bare, "BEL", 10, emptySet(), now)
        assertEquals(now + 1, e.id)
        assertEquals(false, e.hasStop)
        assertTrue("Already logged" in refusal { TradeAnswers.entry(listOf(e), bare, "BEL", 10, emptySet(), now) })
        assertTrue("full" in refusal { TradeAnswers.entry(List(Journal.MAX_ENTRIES) { open }, ask, "BEL", 1, emptySet(), now) })
        val said = TradeAnswers.logged(open, listOf("Results due"), ask, null, true).text
        assertTrue(said, "bought 250 BEL" in said && "risk ₹1,750" in said && "no order was placed" in said && "Zerodha" in said && "Results due" in said)
    }

    @Test fun `close finds one open trade by ticker or id`() {
        assertEquals(open, TradeAnswers.closing(listOf(open), "bel"))
        assertEquals(open, TradeAnswers.closing(listOf(open), "j12345"))
        val second = open.copy(id = 2_000_067_890L)
        assertTrue("j12345" in refusal { TradeAnswers.closing(listOf(open, second), "BEL") })
        val done = open.copy(exit = 411.0, closedAtMillis = now)
        assertTrue("closed on" in refusal { TradeAnswers.closing(listOf(done), "j12345") })
        assertTrue("Zerodha filled" in refusal { TradeAnswers.closing(listOf(open.copy(product = "CNC")), "BEL") })
        assertTrue("No TCS" in refusal { TradeAnswers.closing(listOf(open), "TCS") })
        assertTrue("reason" in refusal { TradeAnswers.close(words("BEL 419 reason=x"), usage) })
    }

    @Test fun `closing figures for a long and a short`() {
        val long = TradeAnswers.closed(open, 419.0).text
        assertTrue(long, "+₹3,500 (+2.0R)" in long && "no order was placed" in long)
        val short = TradeAnswers.closed(open.copy(long = false, stop = 412.0), 419.0).text
        assertTrue(short, "short 250" in short && "−₹3,500 (-2.0R)" in short)
    }

    @Test fun `journal answers`() {
        assertEquals("No trades logged.", TradeAnswers.journal(emptyList(), emptyMap(), null, now).text)
        val text = TradeAnswers.journal(listOf(open), mapOf("BEL" to Mark(419.0, "NSE", now)), null, now).text
        assertTrue(text, "j12345 BEL bought 250" in text && "+2.0R" in text && "NSE 25 Dec" in text)
        val done = open.copy(exit = 419.0, closedAtMillis = now, setup = "Breakout")
        assertTrue("Breakout (1)" in TradeAnswers.journalStats(listOf(done)).text)
        assertEquals("No closed trade was logged past a warning.", TradeAnswers.journalChecks(listOf(done)).text)
    }

    @Test fun `paper orders say they are practice and cannot be repeated or closed twice`() {
        val t = PaperTrade(1_000_054_321L, "BEL", true, 100, 405.2, 398.0, null, now)
        val placed = TradeAnswers.placed(t, 459_480.0, Mark(405.0, "NSE", now)).text
        assertTrue(placed, "Paper bought 100 BEL" in placed && "target" !in placed && "nothing was sent to Zerodha" in placed)
        assertEquals(t, TradeAnswers.paperTarget(listOf(t), "t54321"))
        assertTrue("already closed" in refusal { TradeAnswers.paperTarget(listOf(t.copy(exit = 410.0)), "BEL") })
        val closed = TradeAnswers.paperClosed(t, 40, Mark(420.0, "Zerodha", now), now).text
        assertTrue(closed, "sold 40 BEL" in closed && "after charges" in closed && "60 still open" in closed)
        assertTrue("Nothing had been bought" in TradeAnswers.cancelled(t.copy(pending = true)).text)
        assertTrue("qty=" in refusal { TradeAnswers.paperNew(true, words("BEL"), usage) })
        assertEquals(true, TradeAnswers.paperNew(true, words("BEL qty=5 intraday"), usage).intraday)
    }

    @Test fun `portfolio and sips are private and say where they came from`() {
        assertTrue(DeskCommand.PORTFOLIO.private && DeskCommand.SIPS.private)
        val text = TradeAnswers.portfolio(
            listOf(Held("BEL", 10.0, 300.0, 400.0, 1.0), Held("TCS", 1.0, 3000.0, null, null)), emptyList(), 5000.0, "Copy.", now, now,
        ).text
        assertTrue(text, "Holdings worth ₹4,000" in text && "Since bought +₹1,000" in text && "No price read, so not counted: TCS" in text && "Today +₹" in text && text.endsWith("Copy."))
        val old = TradeAnswers.portfolio(listOf(Held("BEL", 10.0, 300.0, 400.0, null, now)), emptyList(), null, "Copy.", now, now).text
        assertTrue(old, "close of 25 Dec" in old && "1 valued at a stored close of 25 Dec" in old)
        assertTrue("mutual-fund access" in TradeAnswers.sips(emptyList(), null).text)
        assertTrue("paused" in TradeAnswers.sips(listOf(KiteSip("Fund", 5000.0, null, "monthly", false)), null).text)
        assertEquals("The auto trader has not been started.", TradeAnswers.auto(AutoPageState(null)).text)
    }

    // Wednesday 24 Dec 2025, 11:00 IST: the market is open.
    private val session = 1_766_554_200_000L
    private val buy = PaperNew(true, "BEL", 10, 390.0, null, null, null, false)

    private fun quoted(at: Long, last: Double = 400.0) = Mark(last, "Zerodha", at, DeskPayload("BEL", DeskPayload.KIND_QUOTE, at, ltp = last))

    @Test fun `an old price fills nothing`() {
        val old = quoted(session - 3 * 3_600_000)
        assertTrue("too old" in refusal { TradeAnswers.newTrade(1e6, emptyList(), buy, "BEL", old, 2000.0, session) })
        // A limit waits for its own price.
        assertTrue(TradeAnswers.newTrade(1e6, emptyList(), buy.copy(limit = 395.0), "BEL", old, 2000.0, session).pending)
        val t = TradeAnswers.newTrade(1e6, emptyList(), buy, "BEL", quoted(session), 2000.0, session)
        assertTrue("too old" in refusal { TradeAnswers.paperExit(listOf(t), t.id, null, old, session) })
    }

    @Test fun `a second market order is refused although the price moved`() {
        val t = TradeAnswers.newTrade(1e6, emptyList(), buy, "BEL", quoted(session), 2000.0, session)
        val later = quoted(session + 5_000, 400.5)
        assertTrue("minute" in refusal { TradeAnswers.newTrade(1e6, listOf(t), buy, "BEL", later, 2000.0, session + 5_000) })
        val sized = buy.copy(quantity = null)
        assertTrue("minute" in refusal { TradeAnswers.newTrade(1e6, listOf(t), sized, "BEL", later, 2000.0, session + 5_000) })
        TradeAnswers.newTrade(1e6, listOf(t), buy.copy(stop = 385.0), "BEL", later, 2000.0, session + 5_000)
        TradeAnswers.newTrade(1e6, listOf(t), buy, "BEL", quoted(session + 61_000), 2000.0, session + 61_000)
    }

    @Test fun `the same part is not closed twice within a minute`() {
        val t = PaperTrade(1L, "BEL", true, 100, 400.0, 390.0, null, session - 3_600_000)
        val after = PaperBook.close(listOf(t), 1L, 40, 410.0, session)
        val again = refusal { TradeAnswers.paperExit(after, 1L, 40, quoted(session + 5_000), session + 5_000) }
        assertTrue(again, "40 BEL were closed" in again)
        assertEquals(30, TradeAnswers.paperExit(after, 1L, 30, quoted(session + 5_000), session + 5_000).second)
        assertEquals(40, TradeAnswers.paperExit(after, 1L, 40, quoted(session + 61_000), session + 61_000).second)
    }

    @Test fun `words not understood and repeated options are refused`() {
        assertTrue("twice" in refusal { TradeAnswers.log(words("buy BEL 405 sl=398 sl=390"), usage) })
        assertTrue("twice" in refusal { TradeAnswers.size(words("BEL 412 entry=400"), usage) })
        assertTrue("twice" in refusal { TradeAnswers.paperNew(true, words("BEL qty=1 intraday intraday"), usage) })
        assertTrue(usage in refusal { TradeAnswers.paperClose(words("BEL half"), usage) })
        assertTrue(usage in refusal { TradeAnswers.close(words("BEL 419 now"), usage) })
        assertTrue(usage in refusal { TradeAnswers.noArgs(words("all"), usage) })
    }

    @Test fun `a decimal comma is not a number anywhere`() {
        listOf<() -> Unit>(
            { TradeAnswers.size(words("BEL entry=412 sl=405,5"), usage) },
            { TradeAnswers.size(words("BEL 412 405,5"), usage) },
            { TradeAnswers.log(words("buy BEL 410 sl=405,5"), usage) },
            { TradeAnswers.close(words("BEL 405,5"), usage) },
            { TradeAnswers.paperNew(true, words("BEL qty=1 limit=405,5"), usage) },
            { TradeAnswers.paperClose(words("BEL qty=4,5"), usage) },
        ).forEach { assertTrue("not a number" in refusal(it)) }
    }

    @Test fun `prices keep their paise, dates their year, and old figures their day`() {
        assertTrue("no price to check" in TradeAnswers.closed(open, 41.9, checked = false).text)
        assertTrue("₹2,412.35" in TradeAnswers.closed(open.copy(entry = 2412.35, stop = 2400.0), 2450.0).text)
        val lastYear = open.copy(id = 2L, exit = 410.0, closedAtMillis = session - 365L * 86_400_000)
        assertTrue("Nothing closed today." in TradeAnswers.journal(listOf(lastYear), emptyMap(), null, session).text)
        val held = listOf(Held("BEL", 10.0, 300.0, 400.0, 1.0), Held("TCS", null, null, 3000.0, 1.0))
        val text = TradeAnswers.portfolio(held, emptyList(), null, "Copy.", session, session + 2 * 86_400_000L).text
        assertTrue(text, "On 24 Dec +" in text && "1 stock." in text && "No quantity, so not counted: TCS." in text)
        assertEquals(false, "could not" in TradeAnswers.accountNote(session + 1, session, "timeout"))
        assertTrue("could not" in TradeAnswers.accountNote(session - 1, session, "timeout"))
    }

    @Test fun `ids that match nothing, choices, levels not given and large totals read plainly`() {
        assertTrue("No open trade with id j99" in refusal { TradeAnswers.closing(emptyList(), "j99") })
        assertTrue("`paper`" in refusal { TradeAnswers.paperTarget(emptyList(), "t99") })
        assertEquals("Price has to be above 0.", refusal { TradeAnswers.close(words("BEL 0"), usage) })
        assertTrue(refusal { TradeAnswers.close(words("BEL abc"), usage) }.first().isUpperCase())
        val open = PaperTrade(100001L, "BEL", true, 10, 400.0, null, null, now)
        val waiting = open.copy(id = 100002L, pending = true, limit = 390.0)
        val which = refusal { TradeAnswers.paperTarget(listOf(open, waiting), "BEL") }
        assertTrue(which, "t00001 buy 10 BEL at ₹400.00, open\nt00002 buy 10 BEL limit ₹390.00, waiting" in which)
        val placed = TradeAnswers.placed(waiting, 2_186_095.0, Mark(405.0, "NSE", now)).text
        assertTrue(placed, "stop ₹" !in placed && "target" !in placed && "₹21.86 L" in placed && "sent to Zerodha" in placed)
        fun market(at: String) = waiting.copy(limit = null, openedAtMillis = java.time.Instant.parse(at).toEpochMilli())
        val price = Mark(405.0, "last close", now)
        assertTrue("next live price" in TradeAnswers.placed(market("2026-12-24T06:00:00Z"), 1.0, price).text)
        assertTrue("next open" in TradeAnswers.placed(market("2026-12-24T14:00:00Z"), 1.0, price).text)
    }
}
