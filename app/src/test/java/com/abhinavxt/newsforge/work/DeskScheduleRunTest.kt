package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskSchedule
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class DeskScheduleRunTest {

    private val before = MarketClock.holidays

    @Before fun holiday() {
        MarketClock.holidays = setOf(LocalDate.of(2027, 1, 4))
    }

    @After fun restore() {
        MarketClock.holidays = before
    }

    private fun at(text: String) = LocalDateTime.parse(text).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private val due = at("2026-12-29T09:10")
    private val tomorrow = at("2026-12-30T09:10")

    private var schedule: DeskSchedule? = DeskSchedule("a", "preopen", 550)
    private var now = due
    private var quiet = false
    private val done = HashMap<String, Long>()
    private var answer: suspend (String) -> DeskAnswer? = { DeskAnswer("BEL +2%") }

    private val ran = ArrayList<String>()
    private val notes = ArrayList<Pair<String, String>>()
    private val notices = ArrayList<Triple<String, String?, Boolean>>()
    private val queued = ArrayList<Long>()

    private fun fire(dueMillis: Long = due) = runBlocking {
        deskScheduledRun(
            "a",
            dueMillis,
            DeskRunSteps(
                schedule = { schedule },
                now = { now },
                done = done::get,
                markDone = { id, at -> done[id] = at },
                run = { ran += it; answer(it) },
                note = { _, title, body -> notes += title to body },
                quiet = { quiet },
                notify = { title, text, reminder -> notices += Triple(title, text, reminder) },
                queue = { _, at -> queued += at },
                warn = {},
            ),
        )
    }

    @Test fun `an ordinary command runs, is told, and queues tomorrow`() {
        fire()
        assertEquals(listOf("preopen"), ran)
        assertEquals(listOf(Triple("preopen", "BEL +2%", false)), notices)
        assertEquals(listOf(tomorrow), queued)
    }

    @Test fun `a repeat of a filed run only queues the next`() {
        fire()
        fire()
        assertEquals(1, ran.size)
        assertEquals(1, notices.size)
        assertEquals(listOf(tomorrow, tomorrow), queued)
    }

    @Test fun `a time moved to later the same day runs again`() {
        fire()
        schedule = schedule!!.copy(minuteOfDay = 600)
        now = at("2026-12-29T10:00")
        fire(now)
        assertEquals(2, ran.size)
    }

    @Test fun `a trades answer is only said to have come, under its word`() {
        schedule = schedule!!.copy(line = "size BEL entry=412 sl=404")
        fire()
        assertEquals(listOf(Triple("size", null, false)), notices)
    }

    @Test fun `portfolio and sips are never read, only reminded of`() {
        for (word in listOf("portfolio", "sips")) {
            done.clear()
            notes.clear()
            notices.clear()
            schedule = schedule!!.copy(line = word)
            fire()
            assertEquals(emptyList<String>(), ran)
            assertEquals(
                listOf(word to "Due at 09:10. Not read in the background, so that no amounts are kept. Run it to see them."),
                notes,
            )
            assertEquals(listOf(Triple(word, null, true)), notices)
        }
    }

    @Test fun `quiet hours send nothing, and a cancelled run tells nothing`() {
        quiet = true
        fire()
        assertEquals(1, ran.size)
        quiet = false
        done.clear()
        answer = { null }
        fire()
        assertEquals(emptyList<Any>(), notices)
        assertEquals(due, done["a"])
    }

    @Test fun `over an hour late is noted and not run`() {
        now = at("2026-12-29T11:24")
        fire()
        assertEquals(emptyList<String>(), ran)
        assertEquals(listOf("preopen" to "Not run: due 09:10, but it could not start until 11:24."), notes)
        assertEquals(emptyList<Any>(), notices)
        assertEquals(listOf(tomorrow), queued)
    }

    @Test fun `days late gives one note with the dates, then the next trading day`() {
        now = at("2027-01-02T12:00")
        fire()
        assertEquals(listOf("preopen" to "Not run: due 09:10 on 29 Dec, but it could not start until 12:00 on 2 Jan."), notes)
        assertEquals(listOf(at("2027-01-05T09:10")), queued)
    }

    @Test fun `a holiday does nothing but queue`() {
        val shut = at("2027-01-04T09:10")
        now = shut
        fire(shut)
        assertEquals(emptyList<Any>(), ran + notes + notices)
        assertEquals(listOf(at("2027-01-05T09:10")), queued)
    }

    @Test fun `one switched off or removed ends the chain`() {
        schedule = schedule!!.copy(on = false)
        fire()
        schedule = null
        fire()
        assertEquals(emptyList<Any>(), ran + notes + notices + queued)
    }

    @Test fun `one removed while it ran queues nothing`() {
        answer = { schedule = null; DeskAnswer("x") }
        fire()
        assertEquals(emptyList<Long>(), queued)
    }

    @Test fun `a command that may not run is noted, not run and not queued`() {
        schedule = schedule!!.copy(line = "follow BEL")
        fire()
        assertEquals(emptyList<String>(), ran)
        assertEquals(listOf("follow BEL" to "Not run: `follow` can change your data, so it cannot be scheduled."), notes)
        assertEquals(emptyList<Long>(), queued)
    }

    @Test fun `a failure still queues the next, and a cancel queues nothing`() {
        answer = { error("disk") }
        fire()
        assertEquals(listOf(tomorrow), queued)
        queued.clear()
        answer = { throw CancellationException() }
        assertThrows(CancellationException::class.java) { fire() }
        assertEquals(emptyList<Long>(), queued)
    }

    @Test fun `woken early it waits for its moment, and after a clock set back it is not run again`() {
        now = due - 30 * 60_000
        fire()
        assertEquals(emptyList<String>(), ran)
        assertEquals(listOf(due), queued)
        queued.clear()
        now = due
        fire()
        now = due - 30_000
        fire()
        assertEquals(1, ran.size)
        assertEquals(listOf(tomorrow, tomorrow), queued)
    }
}
