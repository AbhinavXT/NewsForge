package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.core.scan.ScanValues
import com.abhinavxt.newsforge.data.net.FeedFetcher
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

    @Before fun sources() {
        val directoryClass = SymbolDirectory::class.java
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, directoryClass) as SymbolDirectory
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

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
