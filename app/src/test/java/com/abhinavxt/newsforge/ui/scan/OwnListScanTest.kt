package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import com.abhinavxt.newsforge.data.evaluateScans
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.ui.feed.listChipDescription
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.util.zip.GZIPOutputStream

class OwnListScanTest {

    @get:Rule val folder = TemporaryFolder()

    private val now = 1_780_000_000_000L
    private val network = java.util.Collections.synchronizedList(ArrayList<String>())
    private lateinit var facts: FactsRepository
    private val symbols = (1..199).mapTo(LinkedHashSet()) { "S$it" }.apply { add("TCS") }
    private val rule = ScanRule(
        "custom:roe", "Returns", emptyList(), custom = true,
        formula = (Formula.parse("roe > -1000") as Formula.Parsed.Ok).query,
    )

    @Before fun sources() {
        // Any request is noted and fails.
        val fetcher = FeedFetcher(OkHttpClient.Builder().addInterceptor { network += it.request().url.toString(); throw IOException() }.build())
        // Only search reads it, and it needs a Context that the JVM has none of.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        val file = File(File(folder.root, "screener").apply { mkdirs() }, "TCS.html.gz")
        GZIPOutputStream(file.outputStream()).use { it.write(javaClass.getResource("/research/screener-tcs.html")!!.readBytes()) }
        file.setLastModified(now)
        facts = FactsRepository(
            ResearchRepository(fetcher, directory, folder.root) { now },
            MarketDataRepository(fetcher, ScanPreferences(FakePreferences())) { now },
        ) { now }
    }

    @Test fun `a list of 200 asks Screener for nothing and says whose figures it has`() = runBlocking {
        val listed = Listed(ScanUniverse.FOLLOWED, symbols, named = "mine")
        val (_, wanted) = pagesWanted(flowOf(ScanUniverse.FOLLOWED), flowOf(listed)).first()
        facts.fill(listOf(rule), wanted) {}
        val stocks = HeldStocks(symbols, emptyMap(), list = ScanUniverse.FOLLOWED, named = "mine")
        val found = evaluateScans(symbols, stocks.bars, listOf(rule), facts, { null }, now)
            .copy(ownList = ownListHeld(stocks, facts))
        assertEquals(emptyList<String>(), network.toList())
        assertEquals(1, found.hits[rule.id]?.size)
        assertEquals("Checked 1 of 200 stocks. Company figures for 1 of 200: they come from pages you opened.", found.checkedNote(rule))
        assertEquals("Prices held for 0 of 200 stocks in this list. Open a stock to load its prices.", found.ownList!!.priceNote(found.universe))
    }

    @Test fun `the same stocks followed are asked for, so the count above means something`() = runBlocking {
        val (_, wanted) = pagesWanted(flowOf(ScanUniverse.FOLLOWED), flowOf(Listed(ScanUniverse.FOLLOWED, setOf("INFY")))).first()
        // The failed request is logged, which the JVM has no logger for.
        runCatching { facts.fill(listOf(rule), wanted) {} }
        assertTrue(network.isNotEmpty())
    }

    @Test fun `nothing is said of prices or pages when all are held`() {
        val all = com.abhinavxt.newsforge.core.scan.ScanResults.OwnList(prices = 3, pages = 3)
        assertNull(all.priceNote(3))
        assertNull(all.pageNote(3))
    }

    @Test fun `a list's bars stop loading when the page is left`() = runBlocking {
        val listed = MutableStateFlow(Listed(ScanUniverse.FOLLOWED, setOf("A"), named = "mine"))
        val started = CompletableDeferred<List<String>>()
        val stopped = CompletableDeferred<Unit>()
        val shown = launch {
            warmOwnList(listed) {
                started.complete(it)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
        }
        withTimeout(10_000) {
            assertEquals(listOf("A"), started.await())
            shown.cancel()
            stopped.await()
        }
    }

    @Test fun `only an own list is loaded that way`() = runBlocking {
        val asked = ArrayList<List<String>>()
        warmOwnList(flowOf(Listed(ScanUniverse.NIFTY_50, setOf("A")))) { asked += it }
        assertEquals(emptyList<List<String>>(), asked)
    }

    @Test fun `a feed chip says the list and its count`() {
        assertEquals("Stocks in your list Banks, 1 stock", listChipDescription(NamedList("a", "Banks", listOf("SBIN"))))
        assertEquals("Stocks in your list Banks, 0 stocks", listChipDescription(NamedList("a", "Banks")))
    }
}
