package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.desk.DeskSchedules.Due
import com.abhinavxt.newsforge.core.notify.AlertType
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime

class DeskSchedulesTest {

    private val before = MarketClock.holidays

    @Before fun holiday() {
        MarketClock.holidays = setOf(java.time.LocalDate.of(2027, 1, 4))
    }

    @After fun restore() {
        MarketClock.holidays = before
    }

    private fun at(text: String) = LocalDateTime.parse(text).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    @Test fun `every command that changes data, and batch, is refused and every other is allowed`() {
        for (command in DeskCommand.entries) {
            for (word in command.aliases + command.word) {
                val problem = DeskSchedules.problem("$word BEL")
                if (command.changes || command == DeskCommand.BATCH) assertNotNull(word, problem) else assertNull(word, problem)
            }
        }
    }

    @Test fun `refusals are in the words of the design`() {
        assertEquals("`log` can change your data, so it cannot be scheduled.", DeskSchedules.problem("log buy BEL 405"))
        assertEquals("`paper` can place practice trades, so it cannot be scheduled.", DeskSchedules.problem("paper stats"))
        assertEquals("`batch` takes too long to run in the background.", DeskSchedules.problem("batch supertrend"))
        for (line in listOf("", "why is BEL down", "price BEL\nalert BEL > 1", "price " + "x".repeat(300))) {
            assertEquals(line, "That is not a command.", DeskSchedules.problem(line))
        }
        assertTrue(DeskSchedules.problem("buy BEL")!!.startsWith("NewsForge cannot place"))
    }

    @Test fun `the next run is strictly after, on a trading day`() {
        fun next(after: String) = DeskSchedules.nextRun(550, at(after))
        assertEquals(at("2026-12-29T09:10"), next("2026-12-29T09:09:59"))
        assertEquals(at("2026-12-30T09:10"), next("2026-12-29T09:10"))
        assertEquals(at("2026-12-30T09:10"), next("2026-12-29T09:11"))
        // Over a weekend and the Monday holiday.
        assertEquals(at("2027-01-05T09:10"), next("2027-01-01T09:10"))
    }

    @Test fun `an hour late still runs, over it does not, and a shut day is neither`() {
        val due = at("2026-12-29T09:10")
        assertEquals(Due.RUN, DeskSchedules.due(due, due))
        assertEquals(Due.RUN, DeskSchedules.due(due, due + DeskSchedules.LATE_MILLIS))
        assertEquals(Due.LATE, DeskSchedules.due(due, due + DeskSchedules.LATE_MILLIS + 1))
        assertEquals(Due.SHUT, DeskSchedules.due(at("2027-01-04T09:10"), at("2027-01-04T09:10")))
        assertEquals(Due.SHUT, DeskSchedules.due(at("2027-01-02T09:10"), at("2027-01-05T09:10")))
    }

    @Test fun `the shade gets an ordinary answer, and nothing of trades or private ones`() {
        fun shade(line: String, private: Boolean = false) =
            DeskSchedules.shadeText(DeskCommands.parse(line) as DeskLine.Run, DeskAnswer("12 lakh", private = private))
        assertEquals("12 lakh", shade("preopen"))
        for (line in listOf("journal", "auto", "size BEL entry=1 sl=2", "portfolio", "sips")) assertNull(line, shade(line))
        assertNull(shade("preopen", private = true))
    }

    @Test fun `a list takes only what may run, once, to the limit`() {
        val one = DeskSchedules.add(emptyList(), DeskSchedule("a", " preopen ", 550))
        assertEquals("preopen", one.single().line)
        assertTrue(one.single().id != "a")
        for (bad in listOf(DeskSchedule("b", "preopen", 550), DeskSchedule("b", "follow BEL", 1), DeskSchedule("b", "news", -1), DeskSchedule("b", "news", 1440))) {
            assertEquals(bad.toString(), one, DeskSchedules.add(one, bad))
        }
        val full = (0 until 20).fold(one) { list, i -> DeskSchedules.add(list, DeskSchedule("x", "preopen", i)) }
        assertEquals(DeskSchedules.MAX, full.size)
    }

    @Test fun `the help page does not say the background sync checks them`() {
        assertEquals(
            "Commands you scheduled on the Desk tab: about the time you set. On trading days. Off with Alerts, silent in quiet hours.",
            AlertType.SCHEDULED.line,
        )
    }
}
