package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.market.SessionFile
import com.abhinavxt.newsforge.core.market.SessionRow
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.DayFile
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.ScanFiles
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.SessionFileRepository
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.scanSymbols
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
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

/** The closing digest of the whole market from the files on disk to the notification, with the clock and the phone faked. */
class ScanDigestsTest {

    @get:Rule val folder = TemporaryFolder()

    private val today = LocalDate.of(2026, 3, 10)
    private val days = generateSequence(today) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(253).toList().reversed()
    private val names = (0 until 120).map { "S$it" }
    private var now = 0L
    private fun clock(hour: Int, minute: Int = 0) { now = today.atTime(hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli() }

    /** All rise slowly for a year, then S7 and S8 jump to a new high on great volume on the last two days. */
    private fun close(stock: Int, i: Int) = 100 + stock + i * 0.1 + if (stock in 7..8 && i >= 251) 15.0 * (i - 250) else 0.0
    private fun row(stock: Int, i: Int): SessionRow {
        val close = close(stock, i)
        return SessionRow(names[stock], "EQ", close - 0.05, close + 0.1, close - 0.2, close, if (stock in 7..8 && i >= 251) 9e6 * (i - 250) else 1e6, 1e5, 40.0, close(stock, i - 1))
    }

    private val sessions by lazy { SessionFileRepository(File(folder.root, "sessions"), File(folder.root, "old"), { DayFile.Failed }, { now }, {}) }
    private fun hold(range: IntRange) = range.forEach { i -> assertTrue(sessions.write(SessionFile(days[i], names.indices.map { row(it, i) }))) }

    private val saved = FakePreferences()
    private val told = ArrayList<List<String>>()
    private val logged = ArrayList<String>()
    private var followedUp = 0
    private val kept = HashSet<String>()
    private var shown = true
    private val rang = HashSet<String>()
    /** What the reader does while the digest runs. */
    private var meanwhile: (ScanPreferences) -> Unit = {}

    private suspend fun sync(memory: Long = Long.MAX_VALUE, universe: ScanUniverse = ScanUniverse.ALL) {
        // As after a restart: only what was saved is remembered.
        val preferences = ScanPreferences(saved).apply { setUniverse(universe); setMorningDigest(false) }
        val fetcher = FeedFetcher(OkHttpClient.Builder().addInterceptor { throw IOException() }.build())
        // Only search reads it, and it needs a Context that the JVM has none of.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        val files = ScanFiles(sessions, memory) { names.toSet() }
        // S8 is followed, and its own history has today's bar already.
        val own = days.indices.filter { it > 0 }.map { i -> row(8, i).let { Candle(SessionFile.openTime(days[i]), it.open, it.high, it.low, it.close, it.volume) } }
        postScanDigests(
            DigestSteps(
                preferences, files, FactsRepository(ResearchRepository(fetcher, directory, folder.root) { now }, MarketDataRepository(fetcher, preferences) { now }) { now },
                followed = { setOf("S8") },
                symbols = { scanSymbols(universe, setOf("S8"), { emptyList() }, files) },
                stored = { meanwhile(preferences); mapOf("S8" to own) },
                events = { null },
                closed = { hits, _, _ -> followedUp++; kept += hits.map { it.rule.name }; assertEquals(setOf("S8"), hits.map { it.symbol }.toSet()) },
                screens = {},
                log = { logged += it.body.toString() },
                notify = { _, lines, _ -> told += lines; shown },
                alertsOn = { true },
                clock = { now },
                rung = { rang },
            ),
        )
    }

    @Test fun `it waits for the day's file, then runs once, also after a restart`() = runBlocking {
        hold(1..251)
        clock(17)
        sync()
        assertEquals(0, followedUp)
        hold(252..252)
        // Even when the phone does not let it be shown.
        shown = false
        clock(18, 30)
        sync()
        clock(18, 45)
        sync()
        assertEquals(1, followedUp)
        val lines = told.single()
        assertTrue("$lines", lines.any { it.startsWith("S7 · ") } && lines.any { it.startsWith("S8 · ") })
        assertTrue("$lines", lines.none { "10 Mar" in it || "9 Mar" in it || "sessions" in it })
    }

    @Test fun `past its evening wait it names the session and the stocks`() = runBlocking {
        hold(1..251)
        clock(20, 30)
        sync()
        val lines = told.single()
        assertEquals("The prices of 10 Mar are not on this phone for 119 stocks you do not follow: judged on the session of 9 Mar.", lines.first())
        assertTrue("$lines", lines.single { it.startsWith("S7 · ") }.endsWith("prices of 9 Mar"))
        assertTrue("$lines", "prices of" !in lines.single { it.startsWith("S8 · ") })
    }

    @Test fun `today's file behind a hole is not the day done`() = runBlocking {
        hold(1..248)
        hold(252..252)
        clock(18)
        sync()
        assertEquals(0, followedUp)
        clock(20, 30)
        sync()
        assertTrue("${told.single()}", told.single().first().startsWith("Only 1 session in a row of the market's daily prices is on this phone and these scans need up to "))
        assertTrue("${told.single()}", told.single().none { it.startsWith("S7 · ") })
    }

    @Test fun `a scan edited or deleted while the digest runs is not told of or kept`() = runBlocking {
        hold(1..252)
        clock(18)
        fun rule(id: String, formula: String) = ScanRule("custom:$id", "Mine $id", emptyList(), custom = true, formula = (Formula.parse(formula) as Formula.Parsed.Ok).query)
        ScanPreferences(saved).apply { for (id in listOf("same", "edited", "deleted")) addCustom(rule(id, "close > 1")) }
        meanwhile = { it.replaceCustom(rule("edited", "close > 2")); it.removeCustom("custom:deleted") }
        sync()
        assertTrue("$kept", "Mine same" in kept && "Mine edited" !in kept && "Mine deleted" !in kept)
        assertTrue("$told", "Mine same" in "$told" && "Mine edited" !in "$told$logged" && "Mine deleted" !in "$told$logged")
    }

    @Test fun `what a scan alert rang is left out of the summary and kept in the log`() = runBlocking {
        hold(1..252)
        clock(18)
        val rule = ScanRule("custom:up", "Up", emptyList(), custom = true, formula = (Formula.parse("volume > 10000000") as Formula.Parsed.Ok).query)
        ScanPreferences(saved).apply { addCustom(rule) }
        saved.edit().putStringSet("digest_rules", setOf(rule.id)).apply()
        rang += com.abhinavxt.newsforge.core.scan.Intraday.scanAlertKey(today, "S7", rule.id)
        // Both cross on the last day alone, so both are fresh.
        sync()
        assertTrue("$told", told.single().any { it.startsWith("S7 · ") })
        saved.edit().remove("last_close_day").apply()
        told.clear()
        logged.clear()
        ScanPreferences(saved).setAlert(rule.id, ScanUniverse.ALL)
        sync()
        assertTrue("$told", told.single().none { it.startsWith("S7 · ") } && told.single().any { it.startsWith("S8 · ") })
        assertTrue("$logged", logged.single().contains("S7 · "))
    }

    @Test fun `too little memory is said once`() = runBlocking {
        hold(1..252)
        clock(18)
        sync(memory = 1_000)
        sync(memory = 1_000)
        assertEquals(listOf(listOf(NotEnoughMemory().message)), told)
        assertEquals(1, logged.size)
    }

    @Test fun `the other lists still run at five and try again when not shown`() = runBlocking {
        shown = false
        clock(17)
        sync(universe = ScanUniverse.FOLLOWED)
        sync(universe = ScanUniverse.FOLLOWED)
        assertEquals(2, told.size)
        assertTrue("${told.first()}", told.first().first().startsWith("S8 · "))
    }
}
