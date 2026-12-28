package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.market.SessionFile
import com.abhinavxt.newsforge.core.market.SessionRow
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.db.PriceSampleDao
import com.abhinavxt.newsforge.data.db.VolumeSampleDao
import com.abhinavxt.newsforge.data.net.FeedFetcher
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

class ScanAlertBarsTest {

    @get:Rule val folder = TemporaryFolder()

    // A Tuesday.
    private val today = LocalDate.of(2026, 3, 10)
    private fun at(hour: Int, minute: Int = 0, day: LocalDate = today) = day.atTime(LocalTime.of(hour, minute)).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
    private var now = at(11)

    private var holidays = emptySet<LocalDate>()
    @Before fun keep() { holidays = MarketClock.holidays }
    @After fun restore() { MarketClock.holidays = holidays }

    private var stamp = "2026-03-10 11:00:00"
    private var requests = 0
    private fun row(symbol: String, price: Double = 50.0) =
        """{"symbol":"$symbol","lastPrice":$price,"open":$price,"dayHigh":$price,"dayLow":$price,"previousClose":$price,"totalTradedVolume":900,"lastUpdateTime":"$stamp"}"""

    private val fetcher = FeedFetcher(
        OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            val api = "getIndicesData" in url
            if (api) requests++
            val body = if (api) """{"data":{"data":[${row("BEL")},${row("ITC")}]}}""" else "<html></html>"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build(),
    )

    private val recorded = ArrayList<String>()

    /** Notes the symbols of every sample written; anything else it is asked returns nothing. */
    private inline fun <reified T> dao(): T = java.lang.reflect.Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        if (method.name.startsWith("insert") || method.name.startsWith("upsert")) {
            (args[0] as List<*>).forEach { sample -> recorded += sample!!.javaClass.getMethod("getSymbol").invoke(sample) as String }
        }
        if (method.name.startsWith("observe")) kotlinx.coroutines.flow.flowOf(emptyList<Any>())
        else if (method.name.startsWith("prune")) 0 else if (method.name.startsWith("at")) emptyList<Any>() else null
    } as T

    private var keep = true
    private fun quotes() = QuoteRepository(
        fetcher,
        history = PriceHistoryRepository(dao<PriceSampleDao>(), { now }),
        volume = VolumeHistoryRepository(dao<VolumeSampleDao>(), { now }),
        clock = { now },
        symbolSource = { error("a request for one stock") },
        keepRows = { keep },
    )

    private fun read(wanted: Set<String> = setOf("BEL")) = quotes().also { repository ->
        // The pass ends in a log line, which the JVM has no Android for; everything is in place by then.
        runCatching { runBlocking { repository.refresh(wanted) } }
            .onFailure { assertTrue(it.message.orEmpty(), "android.util.Log" in it.message.orEmpty()) }
    }

    @Test fun `every row is held from the one request, and only the wanted ones are recorded`() {
        val repository = read()
        assertEquals(setOf("BEL", "ITC"), repository.today().keys)
        assertEquals(setOf("BEL"), repository.quotes().value.keys)
        assertEquals(setOf("BEL"), recorded.toSet())
        assertEquals(1, requests)
    }

    @Test fun `with nothing wanted the rows are held and nothing is recorded`() {
        assertEquals(2, read(emptySet()).today().size)
        assertTrue(recorded.isEmpty())
        keep = false
        requests = 0
        assertTrue(read(emptySet()).today().isEmpty())
        assertEquals(0, requests)
        assertEquals(setOf("BEL"), read().today().keys)
    }

    @Test fun `the home page's rows outlast a poll that nobody was watching`() {
        keep = false
        val repository = read()
        assertEquals(setOf("BEL", "ITC"), repository.rows().value.keys)
        assertTrue("the alerts' rows are still not held", repository.today().keys == setOf("BEL"))
        now += 61_000
        runCatching { runBlocking { repository.refresh(setOf("BEL")) } }
        assertEquals(setOf("BEL", "ITC"), repository.rows().value.keys)
        assertEquals("one request a poll, none for coming back", 2, requests)
    }

    @Test fun `rows of yesterday, a holiday, before the open or a stopped feed are not today's bar`() {
        stamp = "2026-03-09 15:59:00"
        assertTrue(read(emptySet()).today().isEmpty())
        stamp = "2026-03-10 09:08:00"
        now = at(9, 10)
        assertTrue(read(emptySet()).today().isEmpty())
        stamp = "2026-03-10 11:00:00"
        now = at(11)
        val repository = read(emptySet())
        assertEquals(2, repository.today().size)
        now = at(14)
        assertTrue(repository.today().isEmpty())
        // The close is past, and the feed stopped at eleven.
        now = at(17)
        assertTrue(read(emptySet()).today().isEmpty())
        MarketClock.holidays = setOf(today)
        now = at(11)
        assertTrue(read(emptySet()).today().isEmpty())
    }

    private val days = generateSequence(today.minusDays(1)) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(10).toList().reversed()
    private fun candle(day: LocalDate, price: Double) = Candle(SessionFile.openTime(day), price, price, price, price, 1000.0)
    private fun live(symbol: String, price: Double, volume: Long = 900) = symbol to DeskPayload(
        symbol, DeskPayload.KIND_EXCHANGE, at(11), ltp = price, dayOpen = price, dayHigh = price, dayLow = price, volume = volume,
    )

    private fun rule(formula: String) = ScanRule("custom:1", "x", emptyList(), formula = (Formula.parse(formula) as Formula.Parsed.Ok).query)

    private fun answers(
        formula: String, stored: Map<String, List<Candle>>, rows: Map<String, DeskPayload>, files: ScanFiles? = null,
        events: PriceEvents? = null, finished: Boolean = false, session: LocalDate = today,
    ) = runBlocking { alertAnswers(rule(formula), setOf("A", "B"), session, finished, stored, files, events, null, at(11), rows) }

    @Test fun `today's row is the last bar, a stock without one is unknown, and so is one with a session missing`() {
        val whole = days.map { candle(it, 100.0) }
        val rows = mapOf(live("A", 110.0))
        assertEquals(mapOf("A" to true, "B" to null), answers("close > 105", mapOf("A" to whole, "B" to whole), rows))
        assertNull(answers("close > 105", mapOf("A" to whole.dropLast(1)), rows).getValue("A"))
        // A finished check takes no bar that is still forming, and a baseline none of today's.
        assertNull(answers("close > 105", mapOf("A" to whole), rows, finished = true).getValue("A"))
        assertEquals(false, answers("close > 105", mapOf("A" to whole), rows, session = days.last()).getValue("A"))
    }

    @Test fun `the day's volume so far is in the files' unit`() {
        val whole = mapOf("A" to days.map { candle(it, 100.0) })
        assertEquals(true, answers("volume > ago(volume, 1)", whole, mapOf(live("A", 100.0, 1001))).getValue("A"))
        assertEquals(false, answers("volume > ago(volume, 1)", whole, mapOf(live("A", 100.0, 999))).getValue("A"))
    }

    @Test fun `a live bar on a bonus day is read on one scale, or not judged`() {
        val sessions = SessionFileRepository(File(folder.root, "s"), File(folder.root, "o"), { DayFile.Failed }, { at(11) }, {})
        days.forEach { sessions.write(SessionFile(it, listOf(SessionRow("A", "EQ", 100.0, 100.0, 100.0, 100.0, 1000.0, 1.0, 1.0, 100.0)))) }
        val files = ScanFiles(sessions) { setOf("A") }
        val bonus = PriceEvent("A", today, PriceAction.BONUS, 0.5)
        val listed = PriceEvents(days.first().minusDays(30), today.plusDays(30), listOf(bonus))
        val rows = mapOf(live("A", 50.0))
        assertEquals(false, answers("close < 0.9 * ago(close, 1)", emptyMap(), rows, files, listed).getValue("A"))
        assertNull(answers("close < 0.9 * ago(close, 1)", emptyMap(), rows, files).getValue("A"))
    }
}
