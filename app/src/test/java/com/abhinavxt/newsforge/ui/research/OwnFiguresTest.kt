package com.abhinavxt.newsforge.ui.research

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.data.ColumnChoices
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.zip.GZIPOutputStream

class OwnFiguresTest {

    @get:Rule val folder = TemporaryFolder()

    private val network = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val days = generateSequence(LocalDate.of(2026, 3, 10)) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(60).toList().reversed()
    private val now = MarketClock.closeMillis(days.last()) + 3_600_000
    private val bars = days.mapIndexed { i, day -> Candle(MarketClock.closeMillis(day) - 3_600_000, 100.0 + i, 102.0 + i, 99.0 + i, 101.0 + i, 1e6) }
    private lateinit var research: ResearchRepository
    private lateinit var facts: FactsRepository

    @Before fun sources() {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        val pages = File(folder.root, "screener").apply { mkdirs() }
        // A week old: a scan would not take these, and the strip must not fetch newer ones.
        for (name in listOf("TCS" to "tcs", "SBIN" to "sbin")) {
            val file = File(pages, "${name.first}.html.gz")
            GZIPOutputStream(file.outputStream()).use { it.write(javaClass.getResource("/research/screener-${name.second}.html")!!.readBytes()) }
            file.setLastModified(now - 7L * 24 * 60 * 60 * 1000)
        }
        val fetcher = FeedFetcher(
            OkHttpClient.Builder().addInterceptor { chain ->
                network += chain.request().url.toString()
                throw IOException()
            }.build(),
        )
        research = ResearchRepository(fetcher, directory, folder.root) { now }
        facts = FactsRepository(research, MarketDataRepository(fetcher, ScanPreferences(FakePreferences())) { now }) { now }
    }

    private fun figures(symbol: String, words: List<String>, held: List<Candle> = bars) =
        runBlocking { ownFigures(symbol, words, held, facts, research, null) }

    @Test fun `the Overview has the strip only once chosen and saved, and asks for nothing`() {
        assertEquals(false, onOverview(null, research, "TCS"))
        assertEquals(false, onOverview(listOf("pe"), research, "INFY"))
        assertTrue(onOverview(listOf("pe"), research, "TCS"))
        val words = listOf("pe", "close", "rsi", "lead", "beta", "delivery", "resultsin", "sales", "mcap")
        assertTrue(figures("TCS", words).first().value != "not known")
        figures("TCS", words, emptyList())
        figures("INFY", words)
        assertEquals(emptyList<String>(), network.toList())
    }

    @Test fun `figures keep the reader's order, with their periods`() {
        val shown = figures("TCS", listOf("roe", "close", "pe"))
        assertEquals(listOf("roe", "close", "pe").map { com.abhinavxt.newsforge.core.scan.ScanValues.of(it)!!.label }, shown.map { it.label })
        assertEquals("₹160.00", shown[1].value)
        assertEquals("prices of 10 Mar 2026", shown[1].note)
        assertTrue(shown[0].value.endsWith("%"))
        assertTrue(shown[0].note!!.startsWith("page of "))
        assertTrue(shown[2].note!!.startsWith("page of "))
        assertTrue(figures("TCS", listOf("close"), emptyList()).single().note!!.startsWith("company page of "))
    }

    @Test fun `a lender says so instead of losing the figure`() {
        val shown = figures("SBIN", listOf("roce", "pe", "debtequity"))
        assertEquals(listOf(ScanTable.NOT_FOR_LENDER, ScanTable.NOT_FOR_LENDER), listOf(shown[0].value, shown[2].value))
        assertTrue(shown[1].value != "not known")
    }

    @Test fun `unknown is said, never zero, and a rank is left out`() {
        val shown = figures("INFY", listOf("pe", "rsi", "rs"), bars.takeLast(3))
        assertEquals(listOf("not known", "not known"), shown.map { it.value })
        assertEquals(listOf(ScanTable.NO_PAGE, ScanTable.FEW_SESSIONS), shown.map { it.note })
    }

    @Test fun `the chosen figures outlive a restart and a restore`() {
        val disk = HashMap<String, Any?>()
        assertTrue(ColumnChoices(FakePreferences(disk)).setFigures(listOf("roe", "pe", "close")))
        val again = ColumnChoices(FakePreferences(disk))
        assertEquals(listOf("roe", "pe", "close"), again.choices.value.figures)
        val other = ColumnChoices(FakePreferences())
        assertNull(other.choices.value.figures)
        other.restore(again.export())
        assertEquals(again.choices.value.figures, other.choices.value.figures)
    }
}
