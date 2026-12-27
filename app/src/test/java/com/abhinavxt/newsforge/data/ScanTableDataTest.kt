package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.core.scan.ScanValues
import com.abhinavxt.newsforge.data.net.FeedFetcher
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import com.abhinavxt.newsforge.core.research.ScreenerParser
import com.abhinavxt.newsforge.core.research.Quarter
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.scan.ScanInput
import com.abhinavxt.newsforge.core.scan.ScanBars
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
import java.time.ZoneOffset
import java.util.zip.GZIPOutputStream
import kotlin.math.sin

/** A column against the scan that filters on the same value, over generated bars and the saved pages. */
class ScanTableDataTest {

    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val network = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val days = generateSequence(LocalDate.of(2026, 3, 10)) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(300).toList().reversed()
    private val now = MarketClock.closeMillis(days.last()) + 3_600_000

    private fun bars(n: Int) = days.mapIndexed { i, day ->
        val close = 100 + n * 0.1 * i + 5 * sin(i * (0.3 + n * 0.1))
        Candle(MarketClock.closeMillis(day) - 3_600_000, close - 0.5, close + 1 + i % 3, close - 1 - i % 2, close, 1e6 + 1e4 * ((i * (n + 1)) % 11))
    }

    // Three of one sector, for a middle P/E; a lender; one with a page and no history; one with history and no page.
    private val bars = listOf("TCS", "INFY", "WIPRO", "SBIN", "NOPAGE").mapIndexed { n, s -> s to bars(n) }.toMap()
    private val symbols = bars.keys + "PAGED"
    private lateinit var facts: FactsRepository
    private lateinit var directory: SymbolDirectory

    @Before fun sources() {
        val directoryClass = SymbolDirectory::class.java
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, directoryClass) as SymbolDirectory
        val pages = File(folder.root, "screener").apply { mkdirs() }
        for ((symbol, like) in listOf("TCS" to "tcs", "INFY" to "tcs", "WIPRO" to "tcs", "SBIN" to "sbin", "PAGED" to "tcs")) {
            val file = File(pages, "$symbol.html.gz")
            GZIPOutputStream(file.outputStream()).use { it.write(javaClass.getResource("/research/screener-$like.html")!!.readBytes()) }
            file.setLastModified(now)
        }
        File(folder.root, "delivery").mkdirs()
        for (day in days.takeLast(22)) {
            File(folder.root, "delivery/$day.csv").writeText("SYMBOL,SERIES,DELIV_QTY,DELIV_PER,CLOSE_PRICE,PREV_CLOSE\n" + bars.keys.joinToString("") { "$it,EQ,10,${20 + it.length},100,99\n" })
        }
        val nifty = days.mapIndexed { i, d -> "[${d.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()},${20000 + 3 * i + 100 * sin(i * 0.2)}]" }
        val fetcher = FeedFetcher(
            OkHttpClient.Builder().addInterceptor { chain ->
                network += chain.request().url.toString()
                if ("getIndexChart" !in chain.request().url.toString()) throw IOException()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"grapthData":$nifty}""".toResponseBody("application/json".toMediaType())).build()
            }.build(),
        )
        facts = FactsRepository(
            ResearchRepository(fetcher, directory, folder.root) { now },
            MarketDataRepository(fetcher, ScanPreferences(FakePreferences())) { now },
            DeliveryRepository({ DayFile.Failed }, folder.root, scope) { now },
            meetings = flowOf(mapOf("TCS" to listOf(ResultsMeeting(now - 40 * DAY, now - 50 * DAY), ResultsMeeting(now + 9 * DAY, now - DAY)))),
        ) { now }
        runBlocking {
            assertTrue(facts.nifty().isNotEmpty())
            // What the screen's scan has loaded before the reader can switch to the table.
            facts.sources(listOf(ScanTable.rule(ScanTable.columns(listOf("delivery")))), filesMillis = 60_000)
        }
        network.clear()
    }

    @After fun stop() = scope.cancel()

    @Test fun `every column is what the scan's own filter reads, with no request`() = runBlocking {
        for (value in ScanValues.all) {
            val text = Formula.format(value.operand())
            val parsed = Formula.parse("$text > -999999999999999 sort by $text")
            val rule = ScanRule("custom:t", "T", emptyList(), custom = true, formula = (parsed as? Formula.Parsed.Ok ?: error("$text: $parsed")).query)
            val results = evaluateScans(symbols, bars, listOf(rule), facts, { null }, now, heldOnly = true)
            val hits = results.hits[rule.id].orEmpty().associateBy { it.symbol }
            val table = scanTable(symbols.toList(), listOf(value), bars, facts, null, results.paged)
            for (row in table.rows) {
                val cell = row.cells.single()
                if (cell.notForLender) {
                    assertEquals("SBIN", row.symbol)
                    continue
                }
                val hit = hits[row.symbol]
                // A stock with only a page's price is judged by the scan on company figures alone.
                if (row.symbol == "PAGED" && !rule.accountsOnly) continue
                assertEquals("$text ${row.symbol}", hit?.sortValue, cell.value)
            }
            // Company lines go stale by the real date, so only the rest are sure to stay known.
            if (value.operand() !is Formula.Operand.Line) assertTrue("$text is known for no stock", table.rows.any { it.cells.single().value != null })
        }
        assertEquals(emptyList<String>(), network.toList())
    }

    @Test fun `the screen's table has the cards' stocks, close, change and the reader's order, with no request`() = runBlocking {
        val rule = ScanRule("custom:t", "T", emptyList(), custom = true, formula = (Formula.parse("close > 0 sort by rsi(14)") as Formula.Parsed.Ok).query)
        val results = evaluateScans(symbols, bars, listOf(rule), facts, { null }, now, heldOnly = true)
        val hits = results.hits[rule.id].orEmpty()
        assertTrue(hits.size > 1)
        val table = com.abhinavxt.newsforge.ui.scan.hitTable(hits.map { it.symbol }, results.paged, listOf("pe", "rsi"), bars, facts, null)
        assertEquals(hits.map { it.symbol }, table.rows.map { it.symbol })
        assertEquals(listOf("close", "change", "pe", "rsi"), table.columns.map { it.word })
        assertEquals(hits.map { it.close }, table.rows.map { it.cells[0].value })
        assertEquals(hits.map { it.changePercent }, table.rows.map { it.cells[1].value })
        assertEquals(emptyList<String>(), network.toList())
    }

    @Test fun `rows follow the hits, with industry, figures and a rank among all scanned`() = runBlocking {
        val columns = ScanTable.columns(ScanTable.FIXED + "rs")
        val table = scanTable(listOf("NOPAGE", "TCS"), columns, bars, facts, null)
        assertEquals(listOf("NOPAGE", "TCS"), table.rows.map { it.symbol })
        assertEquals(1, table.withFigures)
        assertEquals(null, table.rows[0].industry)
        assertTrue(table.rows[1].industry != null)
        assertEquals(bars.getValue("TCS").last().close, table.rows[1].cells[0].value)
        // Among the five scanned, not among the hits: TCS alone would be first of one.
        assertEquals(0.0, scanTable(listOf("TCS"), columns, bars, facts, null).rows.single().cells[2].value!!, 0.0)
        assertEquals(100.0, table.rows[0].cells[2].value!!, 0.0)
        assertEquals(0.0, table.rows[1].cells[2].value!!, 0.0)
        assertEquals(emptyList<String>(), network.toList())
    }

    @Test fun `one stock's figures have no rank`() = runBlocking {
        val table = stockFigures("TCS", listOf("pe", "rs", "lead"), bars.getValue("TCS"), facts, null)
        val cells = table.rows.single().cells
        assertTrue(cells[0].value != null && cells[0].period!!.startsWith("page of "))
        assertEquals(null, cells[1].value)
        assertTrue(cells[2].value != null)
        // No history on the phone: what the page gives.
        val paged = stockFigures("PAGED", listOf("close", "pe", "rsi"), emptyList(), facts, null).rows.single().cells
        assertEquals(listOf(true, true, false), paged.map { it.value != null })
        assertEquals(emptyList<String>(), network.toList())
    }

    @Test fun `a page over a day old is not used, and is counted as older`() = runBlocking {
        // Read by no one yet, so not in memory.
        File(folder.root, "screener/WIPRO.html.gz").setLastModified(now - 2 * DAY)
        val table = scanTable(listOf("TCS", "WIPRO", "NOPAGE"), ScanTable.columns(listOf("pe")), bars, facts, null)
        assertEquals(1 to 1, table.withFigures to table.withOlderPages)
        assertEquals(listOf(false, true, false), table.rows.map { it.olderPage })
        assertEquals(null, table.rows[1].cells.single().value)
        assertEquals(emptyList<String>(), network.toList())
    }

    @Test fun `from one bar up a column is unknown where the filter says so`() = runBlocking {
        val long = bars(1)
        val short = ((1..60) + listOf(64, 150, 221, 242, 243, 253)).associate { "L$it" to long.takeLast(it) }
        for (value in ScanValues.all) {
            val text = Formula.format(value.operand())
            val rule = ScanRule("custom:t", "T", emptyList(), custom = true, formula = (Formula.parse("$text > -999999999999999 sort by $text") as Formula.Parsed.Ok).query)
            if (rule.needsAccounts) continue
            val hits = evaluateScans(short.keys, short, listOf(rule), facts, { null }, now, heldOnly = true).hits[rule.id].orEmpty().associateBy { it.symbol }
            for (row in scanTable(short.keys.toList(), listOf(value), short, facts, null).rows) {
                assertEquals("$text ${row.symbol}", hits[row.symbol]?.sortValue, row.cells.single().value)
            }
        }
    }

    @Test fun `a group figure holds no more than a few stocks' bars at once`() = runBlocking {
        val long = bars(1)
        val live = ArrayList<java.lang.ref.WeakReference<List<Candle>>>()
        var most = 0
        val lazy = ScanBars.made((1..60).mapTo(LinkedHashSet()) { "M$it" }) { _ ->
            System.gc()
            live.removeAll { it.get() == null }
            ArrayList(long).also { live += java.lang.ref.WeakReference<List<Candle>>(it); most = maxOf(most, live.size) }
        }
        val table = scanTable(listOf("M7"), ScanTable.columns(listOf("rs")), lazy, facts, null)
        assertTrue(table.rows.single().cells.single().value != null)
        assertTrue("$most held", most <= 6)
    }

    @Test fun `periods name the figure's own year, and a half year as one`() {
        fun row(page: Fundamentals) = ScanTable.row("X", ScanTable.columns(listOf("debtequity", "intcover", "salesyoy")), ScanInput(bars(1).takeLast(1), mapOf(Formula.Fact.DEBT_EQUITY to 1.0, Formula.Fact.INTEREST_COVER to 2.0, Formula.Fact.SALES_YOY to 3.0)), page, paged = false)
        val years = mapOf("Mar 2024" to 1.0, "Mar 2025" to 2.0)
        val older = mapOf("Mar 2024" to 1.0)
        val page = ScreenerParser.parse("TCS", javaClass.getResource("/research/screener-tcs.html")!!.readText(), now)!!.copy(
            statements = mapOf("Net Profit" to years, "Borrowings" to older, "Interest" to older),
            quarters = listOf("Sep 2024", "Mar 2025", "Sep 2025").map { Quarter(it, 1.0, 1.0) },
        )
        assertEquals(listOf("year to Mar 2024", "year to Mar 2024", "half year to Sep 2025"), row(page).cells.map { it.period })
    }

    @Test fun `an unknown cell says why, and a row where its price is from`() = runBlocking {
        val words = listOf("rsi", "pe", "roe")
        val short = mapOf("NOPAGE" to bars(1).takeLast(3), "TCS" to bars(2))
        val table = scanTable(listOf("NOPAGE", "TCS", "PAGED"), ScanTable.columns(words), short, facts, null)
        assertEquals(listOf("too few sessions", ScanTable.NO_PAGE, ScanTable.NO_PAGE), table.rows[0].cells.map { it.why })
        assertEquals(ScanTable.NO_HISTORY, table.rows[2].cells[0].why)
        assertEquals(listOf(false, false, true), table.rows.map { it.priceFromPage })
        val cold = FactsRepository(
            ResearchRepository(FeedFetcher(OkHttpClient()), directory, folder.root) { now },
            MarketDataRepository(FeedFetcher(OkHttpClient()), ScanPreferences(FakePreferences())) { now },
        ) { now }
        assertEquals(ScanTable.NO_NIFTY, scanTable(listOf("TCS"), ScanTable.columns(listOf("rs")), short, cold, null).rows.single().cells.single().why)
    }

    @Test fun `figures that give no ratio are not said to be missing`() {
        val page = ScreenerParser.parse("TCS", javaClass.getResource("/research/screener-tcs.html")!!.readText(), now)!!
        val words = ScanTable.columns(listOf("intcover", "debtequity", "salesyoy", "profityoy", "cashprofit", "pb", "margin", "pe"))
        fun why(p: Fundamentals) = ScanTable.row("X", words, ScanInput(bars(1).takeLast(1)), p, paged = false).cells.map { it.why }
        val year = mapOf("Mar 2025" to 1.0)
        val odd = page.copy(
            statements = mapOf("Net Profit" to mapOf("Mar 2025" to -1.0), "Interest" to mapOf("Mar 2025" to 0.0), "Borrowings" to year, "Reserves" to mapOf("Mar 2025" to -5.0)),
            quarters = listOf("Sep 2024", "Dec 2024", "Mar 2025", "Jun 2025", "Sep 2025").map { Quarter(it, -1.0, -1.0) },
            bookValue = -2.0,
        )
        assertEquals(
            listOf("no interest to cover", "no positive net worth", "no sales a year ago", "a loss a year ago", "a loss last year", "no positive book value", ScanTable.NO_RATIO, ScanTable.NOT_ON_PAGE),
            why(odd),
        )
        val empty = page.copy(statements = emptyMap(), quarters = emptyList(), bookValue = null)
        assertEquals(List(6) { ScanTable.NOT_ON_PAGE }, why(empty).take(6))
    }

    @Test fun `delivery and page-only unknowns say what is missing`() = runBlocking {
        val columns = ScanTable.columns(listOf("delivery", "rs"))
        val none = bars + ("NODLV" to bars(2))
        val cells = scanTable(listOf("NODLV", "PAGED"), columns, none, facts, null).rows
        assertEquals("no delivery figures for this stock", cells[0].cells[0].why)
        assertEquals(listOf(ScanTable.NO_HISTORY, ScanTable.NO_HISTORY), cells[1].cells.map { it.why })
        val unread = FactsRepository(
            ResearchRepository(FeedFetcher(OkHttpClient()), directory, folder.root) { now },
            MarketDataRepository(FeedFetcher(OkHttpClient()), ScanPreferences(FakePreferences())) { now },
        ) { now }
        assertEquals("delivery files not loaded", scanTable(listOf("NODLV"), columns, none, unread, null).rows.single().cells[0].why)
    }

    @Test fun `a bonus that may be there marks the row, and a known one says why`() {
        val flat = days.map { Candle(MarketClock.closeMillis(it), 100.0, 101.0, 99.0, 100.0, 1.0) }
        val halved = flat.mapIndexed { i, c -> if (i < flat.size - 3) c else c.copy(open = 50.0, high = 51.0, low = 49.0, close = 50.0) }
        val columns = ScanTable.columns(listOf("ret"))
        val at = halved.size - 3
        val doubtful = ScanTable.row("X", columns, ScanInput(halved), null, paged = false, doubtful = setOf(at))
        assertTrue(doubtful.bonusUnchecked && doubtful.cells.single().value != null)
        assertEquals(false, ScanTable.row("X", columns, ScanInput(halved), null, paged = false).bonusUnchecked)
        val known = ScanTable.row("X", columns, ScanInput(halved, breaks = setOf(at)), null, paged = false).cells.single()
        assertEquals(null to ScanTable.BONUS, known.value to known.why)
    }

    @Test fun `one stock's figures do not wait for a running scan`() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        val running = CompletableDeferred<Unit>()
        val scan = launch(Dispatchers.Default) { scanAlone { running.complete(Unit); release.await() } }
        running.await()
        try {
            withTimeout(20_000) { stockFigures("TCS", listOf("pe"), bars.getValue("TCS"), facts, null) }
        } finally {
            release.complete(Unit)
            scan.join()
        }
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
