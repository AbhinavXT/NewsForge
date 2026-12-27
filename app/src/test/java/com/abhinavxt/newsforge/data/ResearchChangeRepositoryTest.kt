package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.research.ChangeKind
import com.abhinavxt.newsforge.core.research.ResearchChange
import com.abhinavxt.newsforge.core.research.ResearchChanges
import com.abhinavxt.newsforge.core.research.ScreenerParser
import com.abhinavxt.newsforge.core.research.StockReading
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import com.abhinavxt.newsforge.work.checkStoredPages
import com.abhinavxt.newsforge.core.research.StrengthChange
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.core.research.Pillar
import com.abhinavxt.newsforge.work.readState
import com.abhinavxt.newsforge.work.PagesRead
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.GZIPOutputStream

class ResearchChangeRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val day = 24L * 60 * 60 * 1000
    private var now = 1_000 * day
    private fun repository() = ResearchChangeRepository(folder.root) { now }
    private val file get() = File(folder.root, "changes.jsonl")

    private val html = javaClass.getResource("/research/screener-tcs.html")!!.readText()
    private val tcs = ScreenerParser.parse("TCS", html, 1)!!
    private val older = tcs.copy(quarters = tcs.quarters.dropLast(1))

    private fun line(at: Long, n: Int = 0) = ResearchChanges.encode(ResearchChange("S$n", ChangeKind.SCORE, "t$n", at))

    @Test
    fun whatIsSeenOutlivesTheProcessAndTheSameAgainAddsNothing() = runBlocking {
        repository().see(listOf(StockReading(older)))
        val again = repository()
        again.see(listOf(StockReading(tcs)))
        again.see(listOf(StockReading(tcs)))
        repository().see(listOf(StockReading(tcs)))
        assertEquals(1, repository().load().changes.size)
    }

    @Test
    fun aDamagedLineIsSkippedAndADamagedFileIsEmpty() = runBlocking {
        file.writeText("{\"start\":5,\"checked\":\"\"}\nnot json\n{\"s\":\"A\"}\n${line(now)}\n{\"s\":\"B\",\"k\":\"NEW_KIND\",\"t\":\"x\",\"at\":$now}\n{\"m\":")
        val book = repository().load()
        assertEquals(listOf("t0"), book.changes.map { it.text })
        assertEquals(5L, book.startedAtMillis)
        file.writeBytes(byteArrayOf(0, -1, -2, 10, 7))
        assertEquals(emptyList<ResearchChange>(), repository().load().changes)
    }

    @Test
    fun ninetyDaysAndFiveHundredAreKeptNewestFirst() = runBlocking {
        file.writeText(line(now - 91 * day) + "\n" + (0..600).joinToString("\n") { line(now - it, it) })
        val kept = repository().load().changes
        assertEquals(500, kept.size)
        assertEquals("t0", kept.first().text)
        file.writeText(line(now - 91 * day) + "\n" + line(now - 89 * day, 1))
        assertEquals(listOf("t1"), repository().load().changes.map { it.text })
    }

    @Test
    fun twoWritersAtOnceLoseNothing() = runBlocking {
        val repository = repository()
        repository.see((1..50).map { StockReading(older.copy(symbol = "S$it")) })
        (1..50).map { n -> async(kotlinx.coroutines.Dispatchers.Default) { repository.see(listOf(StockReading(tcs.copy(symbol = "S$n")))) } }.awaitAll()
        assertEquals(50, repository().load().changes.size)
    }

    @Test
    fun aWriteThatFailedIsMadeAtTheNextCheck() = runBlocking {
        val repository = repository()
        repository.see(listOf(StockReading(older)))
        val blocker = File(folder.root, "changes.jsonl.tmp").apply { mkdirs() }
        repository.see(listOf(StockReading(tcs)))
        blocker.delete()
        repository.load()
        assertEquals(1, repository().load().changes.size)
    }

    @Test
    fun aReadThatFailedWritesNothingOverTheHistory() = runBlocking {
        file.writeText(line(now))
        file.setReadable(false)
        val repository = repository()
        repository.see(listOf(StockReading(older)))
        repository.addScores(listOf(change), java.time.LocalDate.parse("2026-12-24"))
        file.setReadable(true)
        assertEquals(line(now), file.readText())
        // What could not be written then is written once the file reads again.
        assertEquals(2, repository.load().changes.size)
        assertEquals(setOf("TCS"), repository().load().memory.keys)
    }

    @Test
    fun aDamagedFileIsSetAsideBeforeStartingAfresh() = runBlocking {
        file.writeText("rubbish\n" + line(now))
        repository().load()
        assertEquals("rubbish\n" + line(now), File(folder.root, "changes.damaged").readText())
        File(folder.root, "changes.damaged").delete()
        repository().load()
        assertEquals(false, File(folder.root, "changes.damaged").exists())
    }

    private val change = StrengthChange("TCS", Verdict.NEUTRAL, Verdict.FAVOURABLE, 55, 66, Pillar.entries.first(), 12, null, false)

    @Test
    fun aScoreChangeFoundAgainAfterAKillIsKeptOnce() = runBlocking {
        val day = java.time.LocalDate.parse("2026-12-24")
        repository().addScores(listOf(change), day)
        repository().addScores(listOf(change), day)
        assertEquals(1, repository().load().changes.size)
    }

    @Test
    fun aFundWithoutAccountsIsNeitherReadNorToBeOpened() {
        val pages = folder.newFolder("pages")
        File(pages, "screener").mkdirs()
        File(pages, "screener/GOLDBEES.none").apply { writeText(""); setLastModified(now) }
        File(pages, "screener/TCS.html.gz").apply { writeText(""); setLastModified(now) }
        val research = ResearchRepository(FeedFetcher(OkHttpClient()), directory(), pages) { now }
        val state = readState(research, setOf("GOLDBEES", "TCS", "INFY"), now)
        assertEquals(PagesRead(read = 1, unread = listOf("INFY"), withoutAccounts = 1), state)
    }

    @Test
    fun anUnwatchedStockLosesItsMemoryButKeepsItsEntries() = runBlocking {
        val repository = repository()
        repository.see(listOf(StockReading(older)))
        repository.see(listOf(StockReading(tcs)))
        repository.retain(emptySet(), "d")
        val book = repository().load()
        assertEquals(emptySet<String>(), book.memory.keys)
        assertEquals(1, book.changes.size)
        assertEquals("d", book.checkedDay)
    }

    /** Only search reads it, and it needs a Context that the JVM has none of. */
    private fun directory(): SymbolDirectory {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
    }

    @Test
    fun theDailyCheckAsksForNoCompanyPage() = runBlocking {
        val requests = ArrayList<String>()
        val fetcher = FeedFetcher(OkHttpClient.Builder().addInterceptor { chain -> requests += chain.request().url.toString(); error("no network") }.build())
        val directory = directory()
        val pages = folder.newFolder("cache")
        // A page opened long ago, and a stock never opened.
        File(pages, "screener").mkdirs()
        val page = File(pages, "screener/TCS.html.gz")
        GZIPOutputStream(page.outputStream()).use { it.write(html.toByteArray()) }
        page.setLastModified(now - 60 * day)
        val changes = repository()
        changes.see(listOf(StockReading(older)))

        val events = PriceEventRepository({ from, _ -> requests += "corporate actions from $from"; null }, folder.newFolder("events"), { now })

        checkStoredPages(changes, ResearchRepository(fetcher, directory, pages) { now }, events, setOf("TCS", "INFY"), emptyMap(), emptyMap<String, List<Candle>>(), now)

        assertEquals(emptyList<String>(), requests)
        assertEquals(listOf(ChangeKind.RESULTS), changes.book.value.changes.map { it.kind })
    }
}
