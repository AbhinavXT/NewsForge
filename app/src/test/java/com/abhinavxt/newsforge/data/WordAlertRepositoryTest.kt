package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.notify.WordAlerts
import com.abhinavxt.newsforge.core.notify.WordMatch
import com.abhinavxt.newsforge.work.ringWordAlerts
import kotlinx.coroutines.runBlocking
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
