package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.notify.WordAlerts
import com.abhinavxt.newsforge.core.notify.WordMatch
import com.abhinavxt.newsforge.work.ringWordAlerts
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId

class WordAlertRepositoryTest {

    @get:Rule val folder = TemporaryFolder()

    private fun at(time: String) = LocalDateTime.parse(time).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()

    private var now = at("2026-12-28T12:00:00")
    private val stored = HashMap<String, Any?>()
    private val notified = HashSet<String>()
    private val posted = ArrayList<List<WordMatch>>()

    private fun repository(mine: Set<String> = setOf("TCS")) =
        WordAlertRepository(FakePreferences(stored), folder.root.resolve("word_matches"), { mine }, { now })

    private fun row(text: String, symbol: String = "TCS", filed: String = "28-Dec-2026 12:05:00") =
        mapOf("symbol" to symbol, "desc" to "Updates", "attchmntText" to text, "an_dt" to filed)

    private suspend fun ring(words: WordAlertRepository, muted: Set<String> = emptySet()) = ringWordAlerts(
        words, AlertSettings(), now,
        rung = { notified },
        hears = { { match -> match.symbol !in muted } },
        post = { posted.add(it) },
        mark = { notified.addAll(it) },
    )

    private fun read(words: WordAlertRepository, vararg rows: Map<String, String?>) =
        runBlocking { words.read(FeedKind.NSE_ANNOUNCEMENT, rows.toList()) }

    @Test fun `rings once, also after a restart`() = runBlocking {
        val first = repository()
        assertNull(first.add("buyback", false))
        now = at("2026-12-28T12:10:00")
        read(first, row("A buyback was approved."))
        ring(first)
        ring(first)
        val again = repository()
        assertEquals(1, again.matches.value.size)
        read(again, row("A buyback was approved."))
        ring(again)
        assertEquals(1, posted.size)
        assertEquals(setOf("word:${again.matches.value.single().id}"), notified)
    }

    @Test fun `one notification for all that a sync found`() = runBlocking {
        val words = repository()
        words.add("buyback", true)
        read(words, row("A buyback.", "TCS"), row("A buyback.", "ITC"))
        ring(words)
        assertEquals(2, posted.single().size)
    }

    @Test fun `held through quiet hours and rung in the morning`() = runBlocking {
        now = at("2026-12-28T22:30:00")
        val words = repository()
        words.add("buyback", false)
        read(words, row("A buyback.", filed = "28-Dec-2026 23:00:00"))
        now = at("2026-12-28T23:10:00")
        ring(words)
        assertTrue(posted.isEmpty())
        assertTrue(notified.isEmpty())
        now = at("2026-12-29T06:45:00")
        ring(words)
        assertEquals(1, posted.size)
    }

    @Test fun `a muted stock is silent and stays so`() = runBlocking {
        val words = repository()
        words.add("buyback", false)
        read(words, row("A buyback."))
        ring(words, muted = setOf("TCS"))
        ring(words)
        assertTrue(posted.isEmpty())
        assertEquals(1, words.matches.value.size)
    }

    @Test fun `a word made after the filing lists it without ringing`() = runBlocking {
        val words = repository()
        words.add("buyback", false)
        read(words, row("A buyback.", filed = "28-Dec-2026 09:00:00"))
        ring(words)
        assertTrue(posted.isEmpty())
        assertEquals(1, words.matches.value.size)
    }

    @Test fun `a notification that could not be posted is tried again`() = runBlocking {
        val words = repository()
        words.add("buyback", false)
        read(words, row("A buyback."))
        ringWordAlerts(words, AlertSettings(), now, { notified }, { { true } }, { false }, { notified.addAll(it) })
        assertTrue(notified.isEmpty())
        ring(words)
        assertEquals(1, posted.size)
    }

    @Test fun `scope is followed and held unless every stock`() {
        val words = repository()
        words.add("buyback", false)
        read(words, row("A buyback.", "ITC"))
        assertTrue(words.matches.value.isEmpty())
        words.add("merger", true)
        read(words, row("A merger.", "ITC"))
        assertEquals("ITC", words.matches.value.single().symbol)
    }

    @Test fun `only the last two hundred are kept`() {
        val words = repository()
        words.add("buyback", true)
        read(words, *Array(250) { row("A buyback.", "S$it") })
        assertEquals(WordAlerts.KEPT_MATCHES, repository().matches.value.size)
    }

    @Test fun `one pushed off the list is not found again and rung`() = runBlocking {
        val words = repository()
        words.add("dividend", true)
        val rows = List(250) { mapOf("symbol" to "S$it", "subject" to "Dividend", "exDate" to "05-Jan-2027") }
        words.read(FeedKind.NSE_CORP_ACTION, rows)
        words.read(FeedKind.NSE_CORP_ACTION, rows)
        repository().read(FeedKind.NSE_CORP_ACTION, rows)
        ring(repository())
        assertTrue(posted.isEmpty())
    }

    private fun action(symbol: String, exDate: String) = mapOf("symbol" to symbol, "subject" to "Dividend", "exDate" to exDate)

    @Test fun `a row with no filing time rings only when new and inside the dates listed`() = runBlocking {
        val words = repository()
        words.add("dividend", true)
        suspend fun sync(vararg rows: Map<String, String?>) {
            // A new process each time, as between two syncs.
            repository().read(FeedKind.NSE_CORP_ACTION, rows.toList())
            ring(repository())
        }
        val first = action("A", "05-Jan-2027")
        val last = action("B", "20-Jan-2027")
        sync(first, last)
        // Slid in at the far end of the window.
        sync(first, last, action("C", "21-Jan-2027"))
        // Gone from one answer and back again.
        sync(last)
        sync(first, last)
        assertTrue(posted.isEmpty())
        sync(first, last, action("D", "10-Jan-2027"))
        assertEquals("D", posted.single().single().symbol)
    }

    @Test fun `a row seen before the word was made stays silent`() = runBlocking {
        val words = repository()
        words.add("buyback", true)
        val rows = listOf(action("A", "05-Jan-2027"), action("B", "20-Jan-2027"))
        words.read(FeedKind.NSE_CORP_ACTION, rows)
        words.add("dividend", true)
        words.read(FeedKind.NSE_CORP_ACTION, rows)
        words.read(FeedKind.NSE_CORP_ACTION, rows)
        ring(words)
        assertEquals(2, words.matches.value.size)
        assertTrue(posted.isEmpty())
    }

    @Test fun `a filing is looked at again only when the words, stocks or text change`() = runBlocking {
        var looked = 0
        var mine = setOf("TCS")
        val words = WordAlertRepository(FakePreferences(stored), folder.root.resolve("word_matches"), { mine }, { now }) { kind, filing, asked, own, at, fresh ->
            looked++
            WordAlerts.match(kind, filing, asked, own, at, fresh)
        }
        words.add("buyback", false)
        read(words, row("Nothing."))
        read(words, row("Nothing."))
        assertEquals(1, looked)
        mine = setOf("TCS", "ITC")
        read(words, row("Nothing."))
        words.add("merger", false)
        read(words, row("Nothing."))
        read(words, row("A merger."))
        assertEquals(4, looked)
        assertEquals("merger", words.matches.value.single().phrase)
    }

    @Test fun `words can be made and removed while a sync is matching`() {
        val matching = CountDownLatch(1)
        val release = CountDownLatch(1)
        val words = WordAlertRepository(FakePreferences(stored), folder.root.resolve("word_matches"), { setOf("TCS") }, { now }) { kind, filing, asked, own, at, fresh ->
            matching.countDown()
            release.await(30, TimeUnit.SECONDS)
            WordAlerts.match(kind, filing, asked, own, at, fresh)
        }
        words.add("buyback", false)
        val sync = thread { read(words, row("A buyback and a merger.")) }
        assertTrue(matching.await(30, TimeUnit.SECONDS))
        val edits = thread {
            words.add("merger", false)
            words.remove("buyback")
        }
        edits.join(10_000)
        val waited = edits.isAlive
        release.countDown()
        sync.join(30_000)
        edits.join(30_000)
        assertFalse(waited)
        // The removed word's match is not kept, and the new word has not read the list yet.
        assertTrue(words.matches.value.isEmpty())
        assertEquals(listOf("merger" to emptySet<FeedKind>()), words.alerts.value.map { it.phrase to it.read })
        read(words, row("A buyback and a merger."))
        assertEquals("merger", words.matches.value.single().phrase)
    }

    @Test fun `what was found with Alerts off is listed and never rung`() = runBlocking {
        val words = repository()
        words.add("buyback", false)
        read(words, row("A buyback."))
        val armedAt = now + 60_000
        now += 120_000
        ringWordAlerts(words, AlertSettings(), now, { notified }, { { true } }, { posted.add(it) }, { notified.addAll(it) }, armedAt)
        assertTrue(posted.isEmpty())
        assertEquals(1, words.matches.value.size)
    }

    @Test fun `two syncs ringing at once post a filing once`() = runBlocking {
        val words = repository()
        words.add("buyback", false)
        read(words, row("A buyback."))
        suspend fun sync() = ringWordAlerts(
            words, AlertSettings(), now,
            // Both would be past this before either marked, were they not taken in turn.
            rung = { notified.toSet().also { yield() } },
            hears = { { true } },
            post = { posted.add(it) },
            mark = { notified.addAll(it) },
        )
        listOf(launch { sync() }, launch { sync() }).joinAll()
        assertEquals(1, posted.size)
    }

    @Test fun `twenty words at most, none twice`() {
        val words = repository()
        repeat(20) { assertNull(words.add("word$it", false)) }
        assertNotNull(words.add("one more", false))
        words.remove("word0")
        assertNotNull(words.add("WORD1", true))
        assertEquals(19, repository().alerts.value.size)
    }

    @Test fun `words survive the backup, made at the restore, and an unreadable line is kept`() {
        val old = repository()
        old.add("order win", true)
        old.add("buyback", false)
        val file = old.export() + "\nnot a word"
        stored.clear()
        now += 60_000
        val new = repository()
        new.add("Buyback", true)
        assertEquals(1, new.restore(file))
        assertEquals(listOf("Buyback" to true, "order win" to true), new.alerts.value.map { it.phrase to it.everyStock })
        assertEquals(now, new.alerts.value.last().madeAt)
        assertTrue("not a word" in repository().export())
        assertEquals(0, new.restore(file))
    }
}
