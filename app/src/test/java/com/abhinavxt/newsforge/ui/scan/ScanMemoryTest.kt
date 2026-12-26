package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.market.SessionFile
import com.abhinavxt.newsforge.core.market.SessionRow
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.PriceLoad
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.DayFile
import com.abhinavxt.newsforge.data.DeliveryRepository
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.ScanFiles
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.SessionFileRepository
import com.abhinavxt.newsforge.data.evaluateScans
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.over
import com.abhinavxt.newsforge.data.scanAlone
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** The page, the preview, a load and the worker over the whole market, in a process with the heap of a small phone. */
class ScanMemoryTest {

    @get:Rule val folder = TemporaryFolder()

    @Test fun `2,500 stocks over a year fit in 128 MB with all of them at once`() {
        val out = File(folder.root, "out.txt")
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "-Xmx128m", "-XX:+UseSerialGC",
            "-cp", System.getProperty("java.class.path"), ScanMemory::class.java.name, folder.newFolder().path,
        ).redirectErrorStream(true).redirectOutput(out).start()
        if (!process.waitFor(10, TimeUnit.MINUTES)) process.destroyForcibly().waitFor()
        assertEquals(out.readText(), 0, process.exitValue())
        assertTrue(out.readText(), "scanned $STOCKS" in out.readText())
    }

    @Test fun `too many stocks for a small heap are refused before they are read`() = runBlocking {
        val day = LocalDate.of(2026, 9, 1)
        val sessions = SessionFileRepository(folder.newFolder(), folder.newFolder(), { DayFile.Failed })
        sessions.write(SessionFile(day, listOf(SessionRow("X", "EQ", 98.0, 101.0, 97.0, 100.0, 1000.0, 10.0, 40.0, 99.0))))
        val small = ScanFiles(sessions, memory = 100_000) { null }
        assertEquals(1, small.read(setOf("X")).symbols.size)
        val failure = runCatching { small.read((1..5_000).map { "S$it" }.toSet()) }.exceptionOrNull()
        assertTrue("$failure", failure is NotEnoughMemory)
        assertTrue(runCatching { scanAlone { throw OutOfMemoryError() } }.exceptionOrNull() is NotEnoughMemory)
        // The turn was given back.
        assertEquals(1, scanAlone { 1 })
    }
}

private const val STOCKS = 2_500

object ScanMemory {
    @JvmStatic fun main(args: Array<String>) {
        val ok = runBlocking { run(File(args[0])) }
        exitProcess(if (ok) 0 else 1)
    }

    private suspend fun run(root: File): Boolean {
        val today = LocalDate.of(2026, 12, 24)
        val now = today.atTime(20, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        val names = (0 until STOCKS).map { "STOCK$it" }.toSet()
        val days = generateSequence(today) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(PriceLoad.ALL).toList().reversed()
        fun rows(day: LocalDate): List<SessionRow> {
            val random = Random(day.toEpochDay())
            fun closes(of: LocalDate) = Random(-of.toEpochDay()).let { r -> List(STOCKS) { 95 + 10 * r.nextDouble() } }
            val before = closes(generateSequence(day.minusDays(1)) { it.minusDays(1) }.first(MarketClock::isTradingDay))
            return names.zip(closes(day)).mapIndexed { i, (name, close) ->
                SessionRow(name, "EQ", 100 + random.nextDouble(), 110 + random.nextDouble(), 90 + random.nextDouble(), close, 1e6 + random.nextInt(1_000_000), 5e5, 40.0, before[i])
            }
        }
        fun csv(day: LocalDate) = buildString {
            append("SYMBOL, SERIES, DATE1, PREV_CLOSE, OPEN_PRICE, HIGH_PRICE, LOW_PRICE, CLOSE_PRICE, TTL_TRD_QNTY, DELIV_QTY, DELIV_PER\n")
            val date = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH).format(day)
            for (r in rows(day)) append("${r.symbol}, EQ, $date, ${r.previousClose}, ${r.open}, ${r.high}, ${r.low}, ${r.close}, ${r.volume}, 500000, 40\n")
        }
        val sessions = SessionFileRepository(File(root, "sessions"), File(root, "old"), { DayFile.Csv(csv(it)) }, { now }, {})
        for (day in days.drop(40)) sessions.write(SessionFile(day, rows(day)))

        val scope = CoroutineScope(Job() + Dispatchers.Default)
        val fetcher = FeedFetcher(OkHttpClient.Builder().addInterceptor { throw IOException() }.build())
        // Only search reads it, and it needs a Context that the JVM has none of.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        val facts = FactsRepository(
            ResearchRepository(fetcher, directory, root) { now },
            MarketDataRepository(fetcher, ScanPreferences(FakePreferences())) { now },
            DeliveryRepository({ DayFile.Failed }, root, scope, sessions) { now },
        ) { now }
        // As if NSE had just answered.
        FactsRepository::class.java.getDeclaredField("nifty").apply { isAccessible = true }.set(facts, now to days.associateWith { 25_000.0 + it.dayOfYear })

        val files = ScanFiles(sessions) { names }
        fun rule(formula: String) = ScanRule("custom:$formula", formula, emptyList(), custom = true, formula = (Formula.parse(formula) as Formula.Parsed.Ok).query)
        val rules = ScanRule.BUILT_IN + ScanRule.MOVES + rule("delivery(20) > 30 and rs > 20 and lead > -100 and rsi(14) > 14")

        val page = PageBars(scope, flowOf(Listed(ScanUniverse.ALL, names)), sessions.version, files::read, { flowOf(emptyMap()) }, { null }, { now })
        val results = page.stocks.scanned(flowOf(rules), MutableStateFlow(0)) { stocks, all ->
            stocks.problem?.let { ScanResults(problem = it) } ?: evaluateScans(stocks.symbols, stocks.bars, all, facts, { null }, now)
        }.stateIn(scope, SharingStarted.Eagerly, ScanResults())
        val preview = ScanPreview(scope, facts, { null }, { page.held ?: HeldStocks(names, files.read(names).over(names, emptyMap(), null, now)) }, { now })

        fun problem(what: String, line: String?): Boolean = (line != null).also { if (it) println("$what: $line") }
        results.first { it.fresh.isNotEmpty() || it.problem != null }.let { if (problem("page", it.problem)) return false }
        val load = scope.async { sessions.load(PriceLoad.ALL) }
        val worker = scope.async { evaluateScans(names, files.read(names).over(names, emptyMap(), null, now), rules, facts, { null }, now).fresh.size }
        preview.ask(rule("delivery(20) > 30 and rs > 20"))
        val counted = preview.count.first { it is PreviewCount.Counted || it is PreviewCount.NotAvailable }
        if (counted !is PreviewCount.Counted) return !problem("preview", counted.line)
        println("worker ${worker.await()}, preview ${counted.line}, loaded ${load.await()}")
        // The page's run over the full year, with the earlier bars still held when it was read.
        val last = results.first { it.problem != null || it.fresh.values.firstOrNull()?.bars == PriceLoad.ALL }
        if (problem("page", last.problem)) return false
        println("scanned ${last.fresh.size}")
        return last.hits.isNotEmpty()
    }
}
