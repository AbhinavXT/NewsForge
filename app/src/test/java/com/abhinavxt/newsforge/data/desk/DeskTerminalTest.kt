package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.data.DeskRepository
import com.abhinavxt.newsforge.data.FakeDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DeskTerminalTest {

    private val dao = FakeDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val handlers = HashMap<DeskCommand, DeskHandler>()
    private val warnings = ArrayList<String>()
    private var limitMillis = 5_000L
    private val terminal = DeskTerminal(
        DeskRepository(dao, clock = { 1_000L }), scope, { handlers }, { 1_000L }, { warnings += it }, { limitMillis },
    )

    @After
    fun stop() = scope.cancel()

    private suspend fun settle(millis: Long = 5_000) =
        withTimeout(millis) { scope.coroutineContext.job.children.toList().joinAll() }

    private fun answers() = synchronized(dao.rows) { dao.rows.values.filter { it.topic == "Answer" }.map { it.body } }

    private fun ask(line: String): String = runBlocking {
        terminal.send(line)
        settle()
        answers().last()
    }

    @Test
    fun `an answer is filed under its line with its names`() {
        handlers[DeskCommand.PRICE] = { DeskReply.Say(DeskAnswer("BEL 410", listOf("BEL"), "BEL")) }
        assertEquals("BEL 410", ask(" price BEL "))
        val answer = dao.rows.values.single { it.topic == "Answer" }
        assertEquals("price BEL", answer.title)
        assertEquals("BEL;chart=BEL", answer.tags)
        assertTrue(terminal.running.value.isEmpty())
    }

    @Test
    fun `help, unfinished, unknown and refused lines are answered`() {
        assertTrue(ask("help").startsWith("The app: help"))
        assertEquals("`price` is not ready yet.", ask("price BEL"))
        assertTrue(ask("pric BEL").contains("Did you mean `price`?"))
        assertTrue(ask("buy BEL").startsWith("NewsForge cannot place"))
    }

    @Test
    fun `plain English is offered to Ask, a typo is corrected, and help says how to ask`() {
        val plain = "That is not a command. Type `help` for the list, or ask it in Ask NewsForge."
        assertEquals(plain, ask("why is BEL falling"))
        assertEquals(plain, ask("ask find cheap bank stocks"))
        assertEquals("Unknown command \"prcie\". Did you mean `price`? Type `help` for the list.", ask("prcie BEL"))
        assertEquals("Unknown command \"bel\". Type `help` for the list.", ask("bel"))
        assertTrue(ask("which stocks rose today").contains("Did you mean `follow`?"))
        assertTrue(ask("help").endsWith("\nFor a question in plain English, start with `ask`."))
    }

    @Test
    fun `a handler's own words are shown, any other error is general and names no argument`() {
        handlers[DeskCommand.PRICE] = { throw DeskProblem("Which stock?") }
        assertEquals("Which stock?", ask("price"))
        handlers[DeskCommand.PRICE] = { error("secret BEL") }
        assertEquals("`price` did not work. Try again.", ask("price BEL"))
        assertEquals(listOf("price failed: IllegalStateException"), warnings)
    }

    @Test
    fun `a slow command is stopped and changes nothing`() {
        limitMillis = 1_000
        var made = false
        handlers[DeskCommand.FOLLOW] = { delay(60_000); DeskReply.Change { made = true; DeskAnswer("done") } }
        assertEquals("`follow`: no answer after 1 seconds, so it was stopped. Nothing was changed.", ask("follow BEL"))
        assertFalse(made)
    }

    @Test
    fun `a batch over held stocks is never stored, however it ends`() = runBlocking {
        fun stored() = dao.rows.values.joinToString { "${it.body} ${it.tags}" }
        val outcomes: List<DeskHandler> = listOf(
            { DeskReply.Say(DeskAnswer("HELDCO +1%", listOf("HELDCO"))) },
            { throw DeskProblem("HELDCO could not be read") },
            { error("HELDCO") },
        )
        for (outcome in outcomes) {
            handlers[DeskCommand.BATCH] = outcome
            ask("batch supertrend Held")
        }
        limitMillis = 200
        handlers[DeskCommand.BATCH] = { currentCoroutineContext()[DeskProgress]!!.report("HELDCO"); delay(60_000); error("unreached") }
        ask("batch supertrend held")
        limitMillis = 60_000
        val started = CompletableDeferred<Unit>()
        handlers[DeskCommand.BATCH] = { started.complete(Unit); delay(60_000); error("unreached") }
        terminal.send("batch supertrend held")
        started.await()
        terminal.cancel(terminal.running.value.single().key)
        settle()
        assertFalse(stored(), "HELDCO" in stored())
        assertEquals(5, terminal.unstored.value.size)
        assertEquals(5, answers().count { it.startsWith("Shown while the app was open") })
        // A typed list is kept as any other answer.
        handlers[DeskCommand.BATCH] = { DeskReply.Say(DeskAnswer("TYPEDCO +1%")) }
        ask("batch supertrend TYPEDCO")
        assertTrue("TYPEDCO +1%" in stored())
    }

    @Test
    fun `an answer that turns out to be private is not stored`() {
        handlers[DeskCommand.BATCH] = { DeskReply.Say(DeskAnswer("HELDCO +1%", listOf("HELDCO"), private = true)) }
        assertTrue(ask("batch supertrend").startsWith("Shown while the app was open"))
        assertFalse(dao.rows.values.any { "HELDCO" in it.body || "HELDCO" in it.tags })
        assertEquals("HELDCO +1%", terminal.unstored.value.values.single().text)
    }

    @Test
    fun `a long command says how far it has got`() = runBlocking {
        val reported = CompletableDeferred<Unit>()
        handlers[DeskCommand.BATCH] = {
            currentCoroutineContext()[DeskProgress]!!.report("Testing: 1 of 2")
            reported.complete(Unit)
            delay(60_000)
            DeskReply.Say(DeskAnswer("done"))
        }
        terminal.send("batch supertrend")
        reported.await()
        assertEquals("Testing: 1 of 2", terminal.running.value.single().progress)
        terminal.cancel(terminal.running.value.single().key)
        settle()
    }

    private fun scheduled(line: String) = runBlocking { terminal.runScheduled(line) }

    private fun rows() = dao.rows.values.map { Triple(it.topic, it.body, it.read) }

    @Test
    fun `a scheduled line is filed as scheduled and unread`() {
        handlers[DeskCommand.PRICE] = { DeskReply.Say(DeskAnswer("BEL 410")) }
        assertEquals("BEL 410", scheduled("price BEL")!!.text)
        assertEquals(listOf(Triple("Scheduled", "price BEL", false), Triple("Answer", "BEL 410", false)), rows())
        assertTrue(terminal.running.value.isEmpty())
    }

    @Test
    fun `a scheduled line never makes a change, whatever its handler returns`() {
        var made = false
        var asked = false
        handlers[DeskCommand.PRICE] = { DeskReply.Change { made = true; DeskAnswer("done") } }
        handlers[DeskCommand.FOLLOW] = { asked = true; DeskReply.Change { made = true; DeskAnswer("done") } }
        assertTrue(scheduled("price BEL")!!.text.contains("was not run"))
        assertEquals("`follow` can change your data, so it cannot be scheduled.", scheduled("follow BEL")!!.text)
        assertFalse(made)
        assertFalse(asked)
    }

    @Test
    fun `a scheduled line asks for nothing private`() {
        var asked = false
        handlers[DeskCommand.PORTFOLIO] = { asked = true; DeskReply.Say(DeskAnswer("12 lakh")) }
        scheduled("portfolio")
        assertFalse(asked)
    }

    @Test
    fun `a scheduled answer that turns out private is not stored`() {
        handlers[DeskCommand.PRICE] = { DeskReply.Say(DeskAnswer("HELDCO", private = true)) }
        assertEquals("HELDCO", scheduled("price")!!.text)
        assertTrue(dao.rows.values.none { "HELDCO" in it.body })
        assertEquals("HELDCO", terminal.unstored.value.values.single().text)
    }

    @Test
    fun `a scheduled line is timed out as a typed one is`() {
        limitMillis = 200
        handlers[DeskCommand.PRICE] = { delay(60_000); error("unreached") }
        assertTrue(scheduled("price BEL")!!.text.startsWith("`price`: no answer"))
    }

    @Test
    fun `cancel stops a scheduled line without failing its caller`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        handlers[DeskCommand.PRICE] = { started.complete(Unit); delay(60_000); error("unreached") }
        val run = scope.async { terminal.runScheduled("price BEL") }
        started.await()
        terminal.cancel(terminal.running.value.single().key)
        assertEquals(null, withTimeout(5_000) { run.await() })
        assertEquals(listOf("Stopped. Nothing was changed."), answers())
    }

    @Test
    fun `stopping the caller stops a scheduled command`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var stopped = false
        handlers[DeskCommand.PRICE] = {
            try { started.complete(Unit); delay(60_000) } finally { stopped = true }
            error("unreached")
        }
        val run = scope.launch { terminal.runScheduled("price BEL") }
        started.await()
        withTimeout(5_000) { run.cancelAndJoin() }
        assertTrue(stopped)
        assertTrue(answers().isEmpty())
        assertTrue(terminal.running.value.isEmpty())
    }

    @Test
    fun `cancel stops a command that is reading`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var made = false
        handlers[DeskCommand.FOLLOW] = {
            // Swallowed as some repositories do: the change must still not happen.
            runCatching { started.complete(Unit); delay(60_000) }
            DeskReply.Change { made = true; DeskAnswer("done") }
        }
        terminal.send("follow BEL")
        started.await()
        terminal.cancel(terminal.running.value.single().key)
        settle()
        assertEquals(listOf("Stopped. Nothing was changed."), answers())
        assertFalse(made)
        assertTrue(terminal.running.value.isEmpty())
    }

    @Test
    fun `a change under way ignores cancel and is answered`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        handlers[DeskCommand.FOLLOW] = { DeskReply.Change { started.complete(Unit); finish.await(); DeskAnswer("done") } }
        terminal.send("follow BEL")
        started.await()
        val job = terminal.running.value.single()
        assertTrue(job.changing)
        terminal.cancel(job.key)
        finish.complete(Unit)
        settle()
        assertEquals(listOf("done"), answers())
    }

    @Test
    fun `changes never overlap, and one still queued can be cancelled`() = runBlocking {
        var inside = 0
        var most = 0
        var made = 0
        val first = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        handlers[DeskCommand.FOLLOW] = {
            DeskReply.Change {
                most = maxOf(most, ++inside)
                first.complete(Unit)
                finish.await()
                inside--
                made++
                DeskAnswer("done")
            }
        }
        terminal.send("follow BEL")
        first.await()
        terminal.send("follow TCS")
        terminal.send("follow ITC")
        withTimeout(5_000) { while (terminal.running.value.size < 3) delay(5) }
        delay(50)
        terminal.cancel(terminal.running.value.single { it.line == "follow ITC" }.key)
        finish.complete(Unit)
        settle()
        assertEquals(1, most)
        assertEquals(2, made)
        assertEquals(1, answers().count { it.startsWith("Stopped") })
    }

    @Test
    fun `two lines in the same millisecond are both kept`() = runBlocking {
        terminal.send("help")
        terminal.send("help")
        settle()
        assertEquals(4, dao.rows.size)
    }

    @Test
    fun `a private answer is shown but not stored`() {
        handlers[DeskCommand.PORTFOLIO] = { DeskReply.Say(DeskAnswer("Value 12 lakh")) }
        assertTrue(ask("portfolio").startsWith("Shown while the app was open"))
        assertEquals("Value 12 lakh", terminal.unstored.value.values.single().text)
        assertTrue(dao.rows.values.none { "lakh" in it.body })
    }

    @Test
    fun `a failure after a change began says it may have happened`() {
        var written = false
        handlers[DeskCommand.FOLLOW] = { DeskReply.Change { written = true; error("secret") } }
        assertEquals(
            "`follow` failed partway, so the change may have been made. " +
                "Check `alerts`, `journal`, `paper` or `watchlist` before sending it again.",
            ask("follow BEL"),
        )
        assertTrue(written)
        assertEquals(listOf("follow failed while changing: IllegalStateException"), warnings)
    }

    @Test
    fun `a change's own refusal is shown as it is`() {
        handlers[DeskCommand.FOLLOW] = { DeskReply.Change { throw DeskProblem("Already followed.") } }
        assertEquals("Already followed.", ask("follow BEL"))
    }

    @Test
    fun `a cancel or an error that is not ours is still answered`() {
        handlers[DeskCommand.PRICE] = { throw CancellationException() }
        assertEquals("`price` did not work. Try again.", ask("price BEL"))
        handlers[DeskCommand.PRICE] = { withTimeout(1) { delay(60_000) }; DeskReply.Say(DeskAnswer("no")) }
        assertEquals("`price` did not work. Try again.", ask("price BEL"))
        handlers[DeskCommand.PRICE] = { throw OutOfMemoryError() }
        assertEquals("`price` did not work. Try again.", ask("price BEL"))
        assertEquals(3, answers().size)
    }

    @Test
    fun `a cancel racing a change always leaves one true answer`() = runBlocking {
        val made = AtomicInteger()
        handlers[DeskCommand.FOLLOW] = { DeskReply.Change { made.incrementAndGet(); DeskAnswer("done") } }
        repeat(300) {
            terminal.send("follow BEL")
            while (terminal.running.value.isEmpty() && answers().size <= it) Thread.onSpinWait()
            terminal.running.value.firstOrNull()?.let { job -> terminal.cancel(job.key) }
            settle()
        }
        assertEquals(300, answers().size)
        assertEquals(made.get(), answers().count { it == "done" })
        assertEquals(300 - made.get(), answers().count { it.startsWith("Stopped") })
    }

    @Test
    fun `changes are logged and made in the order they were sent`() = runBlocking {
        val made = java.util.Collections.synchronizedList(ArrayList<String>())
        handlers[DeskCommand.FOLLOW] = { line ->
            // The first is the slowest to read.
            if (line.rest == "A") delay(200)
            DeskReply.Change { made += line.rest; DeskAnswer(line.rest) }
        }
        listOf("A", "B", "C").forEach { terminal.send("follow $it") }
        settle()
        assertEquals(listOf("A", "B", "C"), made.toList())
        val asked = synchronized(dao.rows) { dao.rows.values.filter { it.topic == "You" }.sortedBy { it.receivedAt }.map { it.body } }
        assertEquals(listOf("follow A", "follow B", "follow C"), asked)
    }

    @Test
    fun `a cancelled caller can leave a last answer under its question`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        handlers[DeskCommand.PRICE] = { started.complete(Unit); delay(60_000); error("unreached") }
        val run = scope.launch { terminal.runScheduled("price BEL") { DeskAnswer("Stopped: the schedule was changed.") } }
        started.await()
        withTimeout(5_000) { run.cancelAndJoin() }
        assertEquals(listOf("Stopped: the schedule was changed."), answers())
    }
}
