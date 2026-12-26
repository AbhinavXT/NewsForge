package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.DayFile
import com.abhinavxt.newsforge.data.DeliveryRepository
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.PriceEventRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.scanWhenIdle
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.zip.GZIPOutputStream

class ScanPreviewTest {

    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val network = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val days = generateSequence(LocalDate.of(2026, 3, 10)) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(250).toList().reversed()
    private val now = MarketClock.closeMillis(days.last()) + 3_600_000

    private fun bars(step: Double) = days.mapIndexed { i, day ->
        val close = 100 + step * i + i % 7
        Candle(MarketClock.closeMillis(day) - 3_600_000, close, close + 1, close - 1, close, 1e6)
    }

    private var stocks = HeldStocks(setOf("SBIN", "TCS", "GONE"), mapOf("SBIN" to bars(1.0), "TCS" to bars(0.5)))
    private lateinit var facts: FactsRepository
    private lateinit var events: PriceEventRepository

    @Before fun sources() {
        // Any request is noted and fails.
        val fetcher = FeedFetcher(OkHttpClient.Builder().addInterceptor { network += it.request().url.toString(); throw IOException() }.build())
        // Only search reads it, and it needs a Context that the JVM has none of.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        val pages = File(folder.root, "screener").apply { mkdirs() }
        for (symbol in listOf("SBIN", "TCS")) {
            val html = javaClass.getResource("/research/screener-${symbol.lowercase()}.html")!!.readBytes()
            val file = File(pages, "$symbol.html.gz")
            GZIPOutputStream(file.outputStream()).use { it.write(html) }
            file.setLastModified(now)
        }
        val delivery = DeliveryRepository({ network += "delivery $it"; DayFile.Failed }, folder.root, scope) { now }
        File(folder.root, "delivery").mkdirs()
        for (day in days.takeLast(22)) {
            File(folder.root, "delivery/$day.csv").writeText("SYMBOL,SERIES,DELIV_QTY,DELIV_PER,CLOSE_PRICE,PREV_CLOSE\nSBIN,EQ,10,60,100,99\nTCS,EQ,10,20,100,99\n")
        }
        facts = FactsRepository(
            ResearchRepository(fetcher, directory, folder.root) { now },
            MarketDataRepository(fetcher, ScanPreferences(FakePreferences())) { now },
            delivery,
        ) { now }
        events = PriceEventRepository({ _, _ -> network += "events"; null }, folder.root, { now })
    }

    @After fun stop() = scope.cancel()

    private fun rule(formula: String) = ScanRule("custom:draft", "Draft", emptyList(), custom = true, formula = (Formula.parse(formula) as Formula.Parsed.Ok).query)

    private val arrived = kotlinx.coroutines.flow.MutableStateFlow(0)

    private val loading = kotlinx.coroutines.flow.MutableStateFlow(com.abhinavxt.newsforge.core.scan.Loading())

    /** The screen collecting the count. */
    private var shown: Job? = null

    private var sessions: Int? = null

    private fun preview(held: suspend () -> HeldStocks = { stocks }) =
        ScanPreview(scope, facts, events::held, held, { now }, changes = arrived, loading = loading, loadedSessions = { sessions })
            .also { p -> shown = scope.launch { p.count.collect {} } }

    private suspend fun ScanPreview.counted(formula: String): PreviewCount {
        ask(null)
        count.first { it == PreviewCount.None }
        ask(rule(formula))
        return withTimeout(60_000) { count.first { it != PreviewCount.None && it != PreviewCount.Counting } }
    }

    @Test fun `price, company, rs, beta and delivery rules ask no server`() = runBlocking {
        val preview = preview()
        val price = preview.counted("close > 1") as PreviewCount.Counted
        assertEquals("2 match · 2 of 3 checked · Recent prices for 1 not on the phone.", price.line)
        val company = preview.counted("roe > -1000") as PreviewCount.Counted
        assertEquals(2 to 2, company.matches to company.checked)
        for (formula in listOf("rs > 50", "beta(100) > 0")) {
            val none = preview.counted(formula)
            assertTrue("$formula: $none", none is PreviewCount.NotAvailable)
            assertTrue(none.line, "can be counted after the page has loaded" in none.line)
        }
        val delivery = preview.counted("delivery > 40")
        assertEquals(delivery.line, 1, (delivery as PreviewCount.Counted).matches)
        assertEquals(emptyList<String>(), network.toList())
    }

    @Test fun `data that arrives is counted, not every piece of it`() = runBlocking {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val preview = preview { calls.incrementAndGet(); stocks }
        assertEquals(2, (preview.counted("close > 1") as PreviewCount.Counted).matches)
        stocks = HeldStocks(stocks.symbols, stocks.bars + ("GONE" to bars(1.0)))
        repeat(100) { arrived.value++; kotlinx.coroutines.delay(5) }
        withTimeout(10_000) { preview.count.first { it is PreviewCount.Counted && it.matches == 3 } }
        assertTrue("counted ${calls.get()} times", calls.get() <= 3)
        assertEquals(emptyList<String>(), network.toList())
    }

    @Test fun `nothing is counted once the screen is gone, and it is again when it returns`() = runBlocking {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val preview = preview { calls.incrementAndGet(); stocks }
        preview.counted("close > 1")
        shown!!.cancel()
        kotlinx.coroutines.delay(300)
        val before = calls.get()
        arrived.value++
        kotlinx.coroutines.delay(3_000)
        assertEquals(before, calls.get())
        withTimeout(10_000) { preview.count.first { calls.get() > before && it is PreviewCount.Counted } }
        Unit
    }

    @Test fun `the count says while something it reads is still loading`() = runBlocking {
        loading.value = com.abhinavxt.newsforge.core.scan.Loading(accounts = true)
        val preview = preview()
        assertEquals("2 match · 2 of 3 checked · Recent prices for 1 not on the phone.", preview.counted("close > 1").line)
        assertTrue(preview.counted("roe > -1000").line.endsWith("Still loading."))
        loading.value = com.abhinavxt.newsforge.core.scan.Loading(prices = true)
        assertTrue(withTimeout(10_000) { preview.count.first { "till loading" !in it.line } }.line.startsWith("2 match"))
        assertTrue(preview.counted("close > 1").line.endsWith("Still loading."))
    }

    @Test fun `top does not cut the count, and a failure is not a zero`() = runBlocking {
        assertEquals(2, (preview().counted("close > 1 sort by close top 1") as PreviewCount.Counted).matches)
        assertEquals("Count not available", preview { throw IOException() }.counted("close > 1").line)
        assertEquals("Count not available · no stocks to check", preview { HeldStocks(emptySet(), emptyMap()) }.counted("close > 1").line)
    }

    @Test fun `a newer rule cancels the run before it`() = runBlocking {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val preview = preview {
            if (calls.incrementAndGet() == 1) {
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            }
            stocks
        }
        preview.ask(rule("close > 1"))
        withTimeout(10_000) { started.await() }
        preview.ask(rule("close > 2"))
        preview.ask(rule("close > 100000"))
        withTimeout(10_000) { cancelled.await(); preview.count.first { it is PreviewCount.Counted && it.matches == 0 } }
        // The rule replaced within the quiet time was never counted.
        assertEquals(2, calls.get())
    }

    @Test fun `with too few daily files it is not checked yet, as on the page`() = runBlocking {
        stocks = HeldStocks(setOf("SBIN", "TCS"), mapOf("SBIN" to bars(1.0).takeLast(22), "TCS" to bars(0.5).takeLast(22)))
        sessions = 22
        assertEquals("Count not available · not checked yet. This scan needs 200 sessions; 22 are loaded.", preview().counted("close > sma(200)").line)
        assertEquals(2, (preview().counted("close > sma(20)") as PreviewCount.Counted).checked)
    }

    @Test fun `too little memory is not put down to loading`() = runBlocking {
        loading.value = com.abhinavxt.newsforge.core.scan.Loading(prices = true)
        for (none in listOf<suspend () -> HeldStocks>({ throw NotEnoughMemory() }, { HeldStocks(setOf("SBIN"), emptyMap(), "No memory") })) {
            assertEquals("Count not available · not enough free memory for so many stocks", preview(none).counted("close > 1").line)
        }
    }

    @Test fun `a long page scan gives way to the count, and is done after it`() = runBlocking {
        val preview = preview()
        val started = CompletableDeferred<Unit>()
        val runs = java.util.concurrent.atomic.AtomicInteger()
        val page = scope.async {
            scanWhenIdle(preview.counting) {
                if (runs.incrementAndGet() == 1) { started.complete(Unit); awaitCancellation() }
                "done"
            }
        }
        withTimeout(10_000) { started.await() }
        assertEquals(2, (preview.counted("close > 1") as PreviewCount.Counted).matches)
        assertEquals("done", withTimeout(10_000) { page.await() })
        assertEquals(2, runs.get())
    }

    @Test fun `an editor that was closed or left holds no page scan back`() = runBlocking {
        val preview = preview { awaitCancellation() }
        preview.ask(rule("close > 1"))
        withTimeout(10_000) { preview.counting.first { it } }
        preview.ask(null)
        assertEquals(1, withTimeout(10_000) { scanWhenIdle(preview.counting) { 1 } })
        preview.ask(rule("close > 1"))
        withTimeout(10_000) { preview.counting.first { it } }
        shown!!.cancel()
        assertEquals(1, withTimeout(10_000) { scanWhenIdle(preview.counting) { 1 } })
    }

    @Test fun `time for 500 stocks of 250 bars`() = runBlocking {
        val symbols = (1..500).map { "S$it" }
        stocks = HeldStocks(symbols.toSet(), symbols.associateWith { bars((it.drop(1).toInt() % 9 - 4) / 10.0) })
        val preview = preview()
        repeat(2) { run ->
            val start = System.nanoTime()
            val count = preview.counted("close > sma(200) and rsi(14) > 50 sort by ret(21) top 10")
            println("Preview of 500 stocks, run ${run + 1}: ${(System.nanoTime() - start) / 1_000_000} ms including the 400 ms wait; ${count.line}")
            assertEquals(500, (count as PreviewCount.Counted).checked)
        }
    }
}
