package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.NseHistory
import com.abhinavxt.newsforge.core.quote.NseSeries
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.db.CandleEntity
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.NseJson
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A stock NSE has moved between its series EQ and BE, and how many requests its history and quote take. */
class TradeToTradeTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val friday = LocalDate.of(2026, 9, 25)
    private var today = friday
    private var hour = 20
    private var minutes = 0L
    private val now = { today.atTime(hour, 0).plusMinutes(minutes).atZone(MarketClock.ZONE).toInstant().toEpochMilli() }

    /** One session as NSE has it. */
    private data class Row(val day: LocalDate, val series: String, val open: Double, val close: Double, val previous: Double)

    private var rows = emptyList<Row>()
    private var quote: (series: String) -> String = { error("no quote") }
    private val asked = ArrayList<String>()
    private var failAt = 0
    private var failing: (String) -> Boolean = { false }

    private val dmy = DateTimeFormatter.ofPattern("dd-MM-yyyy")
    private val dMy = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US)

    private val fetcher = FeedFetcher(
        OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val series = url.queryParameter("series")
            fun date(name: String) = LocalDate.parse(url.queryParameter(name), dmy)
            val body = when (url.queryParameter("functionName")) {
                "getHistoricalTradeData" -> {
                    val from = date("fromDate")
                    val to = date("toDate")
                    asked += "$series $from $to"
                    if (failing(series!!) || asked.size == failAt) "{}" else rows.filter { it.series == series && it.day in from..to }.reversed().joinToString(",", "[", "]") {
                        """{"mtimestamp":"${dMy.format(it.day)}","chSeries":"$series","chOpeningPrice":${it.open},"chTradeHighPrice":${it.open + 9},""" +
                            """"chTradeLowPrice":${it.close - 9},"chClosingPrice":${it.close},"chPreviousClsPrice":${it.previous},"chTotTradedQty":10}"""
                    }
                }
                "getSymbolData" -> quote(series!!).also { asked += series }
                "getSymbolgraphData" -> "{}".also { asked += url.queryParameter("identifier")!! }
                else -> "[]".also { if ("historical" in url.encodedPath) asked += "old route" }
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build(),
    )

    /** A new one over the same file is the app after its process ended. */
    private fun market() = MarketDataRepository(fetcher, ScanPreferences(FakePreferences()), folder.root.resolve("series")) { now() }

    private fun sessions(from: LocalDate, to: LocalDate = today) =
        generateSequence(from) { it.plusDays(1) }.takeWhile { it <= to }.filter(MarketClock::isTradingDay).toList()

    /** A close that moves every day, from [from] on, in the series [series] gives. */
    private fun trading(from: LocalDate, series: (LocalDate) -> String): List<Row> {
        var previous = 99.5
        return sessions(from).mapIndexed { i, day -> Row(day, series(day), previous, 100.0 + i, previous).also { previous = 100.0 + i } }
    }

    private fun inBe(from: LocalDate, to: LocalDate) = { day: LocalDate -> if (day in from..to) "BE" else "EQ" }

    private fun days(bars: List<Candle>?) = bars.orEmpty().map { java.time.Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() }

    /** How often each series was asked since the last look. */
    private fun requests(): Map<String, Int> = asked.groupingBy { it.substringBefore(' ') }.eachCount().also { asked.clear() }

    private val longAgo = friday.minusYears(3)

    @Test
    fun `a stock always in EQ costs nothing extra, and its windows tile the year`() = runBlocking {
        rows = trading(longAgo) { "EQ" }
        assertEquals(sessions(friday.minusDays(363)), days(market().rawHistory("ABC")))
        val windows = asked.map { it.split(' ') }
        for ((newer, older) in windows.zipWithNext()) assertEquals(LocalDate.parse(newer[1]), LocalDate.parse(older[2]).plusDays(1))
        assertEquals(mapOf("EQ" to 4), requests())
        market().rawHistory("ABC", 10)
        assertEquals(mapOf("EQ" to 1), requests())
    }

    @Test
    fun `a stay in BE inside one window takes one request, and a top-up none after its first`() = runBlocking {
        rows = trading(longAgo, inBe(friday.minusDays(60), friday.minusDays(30)))
        assertEquals(sessions(friday.minusDays(363)), days(market().rawHistory("ABC")))
        assertEquals(mapOf("EQ" to 4, "BE" to 1), requests())
        repeat(2) { assertEquals(sessions(friday.minusDays(90)), days(market().fetched("ABC", 10).bars)) }
        assertEquals(mapOf("EQ" to 2, "BE" to 2), requests())
        // Once written down it is not asked for again, nor is what lies before it given without it.
        market().fetched("ABC", 10).stored()
        requests()
        assertEquals(sessions(friday.minusDays(29)), days(market().fetched("ABC", 10).bars))
        assertEquals(mapOf("EQ" to 1), requests())
        // A full read, which may not be stored, still gets all of it.
        assertEquals(sessions(friday.minusDays(363)), days(market().rawHistory("ABC")))
    }

    @Test
    fun `a stay in BE across windows does not end the walk`() = runBlocking {
        // 124 sessions, with an EQ window between that is empty.
        rows = trading(longAgo, inBe(friday.minusDays(220), friday.minusDays(47)))
        val bars = market().rawHistory("ABC")
        assertEquals(sessions(friday.minusDays(363)), days(bars).filter { it >= friday.minusDays(363) })
        assertEquals(bars!!.size, days(bars).distinct().size)
        val took = requests()
        assertTrue("$took", took.values.sum() <= 7)
    }

    @Test
    fun `every stay in BE is found, wherever its ends lie`() = runBlocking {
        for (end in 2L..300L step 7) for (length in listOf(1L, 6L, 40L, 91L, 150L)) {
            rows = trading(longAgo, inBe(friday.minusDays(end + length), friday.minusDays(end)))
            folder.root.resolve("series").delete()
            val got = days(market().rawHistory("ABC", 480)).filter { it >= friday.minusDays(363) }
            assertEquals("$end $length", sessions(friday.minusDays(363)), got)
            val took = requests().values.sum()
            assertTrue("$end $length took $took", took <= 9 + 4)
        }
    }

    @Test
    fun `a stock now in BE is read to the end, and then in one request a day`() = runBlocking {
        rows = trading(longAgo, inBe(friday.minusDays(25), LocalDate.MAX))
        assertEquals(sessions(friday.minusDays(363)), days(market().rawHistory("ABC")))
        assertEquals(mapOf("EQ" to 4, "BE" to 1), requests())
        // The first top-up looks once at what came before BE.
        market().fetched("ABC", 10).also { assertEquals(sessions(friday.minusDays(90)), days(it.bars)) }.stored()
        assertEquals(mapOf("BE" to 1, "EQ" to 1), requests())
        today = friday.plusDays(3)
        rows = trading(longAgo, inBe(friday.minusDays(25), LocalDate.MAX))
        assertEquals(today, days(market().rawHistory("ABC", 10)).last())
        assertEquals(mapOf("BE" to 1), requests())
        // Back in EQ on Tuesday.
        today = friday.plusDays(6)
        rows = trading(longAgo, inBe(friday.minusDays(25), friday.plusDays(3)))
        assertEquals(today, days(market().rawHistory("ABC", 10)).last())
        requests()
        market().rawHistory("ABC", 10)
        assertEquals(1, requests()["EQ"])
    }

    @Test
    fun `a listing later than the window is asked for once in BE, and again after a month`() = runBlocking {
        rows = trading(friday.minusDays(30)) { "EQ" }
        assertEquals(rows.size, market().rawHistory("NEW")!!.size)
        assertEquals(mapOf("EQ" to 2, "BE" to 1), requests())
        repeat(2) { market().rawHistory("NEW") }
        market().rawHistory("NEW", 10)
        assertEquals(mapOf("EQ" to 5), requests())
        today = friday.plusDays(31)
        rows = trading(friday.minusDays(30)) { "EQ" }
        market().rawHistory("NEW")
        assertEquals(1, requests()["BE"])
    }

    @Test
    fun `a listing whose first days were in BE is read from its first day`() = runBlocking {
        rows = trading(friday.minusDays(40), inBe(friday.minusDays(40), friday.minusDays(27)))
        assertEquals(rows.map { it.day }, days(market().rawHistory("NEW")))
    }

    @Test
    fun `an illiquid stock costs nothing extra`() = runBlocking {
        var previous = 100.0
        rows = sessions(longAgo).filterIndexed { i, _ -> i % 4 == 0 }.mapIndexed { i, day -> Row(day, "EQ", previous, 100.0 + i % 9, previous).also { previous = it.close } }
        today = rows.last().day
        assertEquals(rows.count { it.day >= today.minusDays(363) }, market().rawHistory("SLOW")!!.size)
        assertEquals(mapOf("EQ" to 4), requests())
    }

    @Test
    fun `a stock that has stopped trading is looked for in BE once a week`() = runBlocking {
        rows = trading(longAgo) { "EQ" }.filter { it.day < friday.minusDays(20) }
        repeat(3) { market().rawHistory("STOP", 10) }
        assertEquals(mapOf("EQ" to 3, "BE" to 1), requests())
        today = friday.plusDays(7)
        market().rawHistory("STOP", 10)
        assertEquals(mapOf("EQ" to 1, "BE" to 1), requests())
    }

    @Test
    fun `a split does not ask for BE, and one on the day of the move is adjusted once`() = runBlocking {
        val move = friday.minusDays(30)
        fun split(series: (LocalDate) -> String) = trading(longAgo, series).map {
            if (it.day < move) it.copy(open = it.open * 2, close = it.close * 2, previous = it.previous * 2) else it
        }
        rows = split { "EQ" }
        market().rawHistory("ABC")
        assertEquals(mapOf("EQ" to 4), requests())
        rows = split(inBe(move, LocalDate.MAX))
        val adjusted = market().history("ABC")!!
        assertEquals(mapOf("EQ" to 4, "BE" to 1), requests())
        assertEquals(trading(longAgo) { "EQ" }.takeLast(adjusted.size).map { it.close }, adjusted.map { it.close })
    }

    @Test
    fun `a day in both keeps EQ, and BE not answering says so`() = runBlocking {
        rows = trading(longAgo, inBe(friday.minusDays(60), friday.minusDays(30)))
        val day = NseHistory.Day(friday, Candle(0, 1.0, 1.0, 1.0, 1.0, 1.0), 1.0, "EQ")
        val both = NseSeries.walk(friday, 1, "BE", { true }, { _, _ -> }, {}) { series, _, _ ->
            if (series == "BE") listOf(NseHistory.Day(friday, day.bar.copy(close = 2.0), 1.0, "BE")) else listOf(day)
        }
        assertEquals("EQ", both.single().series)
        failing = { it == "BE" }
        val part = market().fetched("ABC", 300)
        assertTrue(part.bars.isNotEmpty())
        assertTrue(!part.complete)
    }

    @Test
    fun `NSE's own rows give the series and the close before`() {
        val got = NseHistory.days(NseJson.rows(fixture("history-be.json").toByteArray()))
        assertEquals(5, got.size)
        assertTrue(got.all { it.series == "BE" })
        for ((a, b) in got.zipWithNext()) assertEquals(a.bar.close, b.previousClose!!, 1e-9)
    }

    @Test
    fun `NSE leaves the previous close as traded on an ex-date, so a split is read over a holiday not known`() {
        // BOSCHLTD, split 10 to 2 with a bonus of 3 to 1, ex 23 Dec 2026.
        val rows = NseJson.rows(fixture("history-split.json").toByteArray())
        val traded = NseHistory.days(rows)
        val ex = traded.indexOfFirst { it.day == LocalDate.of(2026, 12, 23) }
        assertEquals(54735.0, traded[ex].previousClose!!, 0.0)
        assertEquals(54735.0, traded[ex - 1].bar.close, 0.0)
        assertEquals(2815.0, com.abhinavxt.newsforge.core.quote.CorporateActions.adjustDays(traded)[ex - 1].close, 1e-6)
        // As if the session before had been on the 18th, with the 21st and 22nd off.
        val off = NseHistory.days(rows.filter { it["mtimestamp"] !in setOf("18-Dec-2026", "21-Dec-2026") }.map { if (it["mtimestamp"] == "22-Dec-2026") it + ("mtimestamp" to "18-Dec-2026") else it })
        assertEquals(2, NseSeries.sessionsBetween(off[1].day, off[2].day))
        val bars = com.abhinavxt.newsforge.core.quote.CorporateActions.adjustDays(off)
        assertEquals(2815.0, bars[1].close, 1e-6)
        assertTrue(bars.all { it.close in 2700.0..3300.0 })
    }

    // Stored histories

    private val dao = FinalBarsTest.Dao()

    private fun candles(market: MarketDataRepository = market()) = CandleRepository(
        dao, clock = { now() },
        fallback = { s, bars -> market.history(s, bars) },
        whole = market::fetched,
        log = {}, warmFile = folder.root.resolve("warm"),
    )

    private fun stored(symbol: String) = dao.rows.value.values.filter { it.symbol == symbol }.map { it.openTimeMillis }.sorted()
        .map { java.time.Instant.ofEpochMilli(it).atZone(MarketClock.ZONE).toLocalDate() }

    /** Stores what the version that knew only EQ did, and that it loaded it whole. */
    private suspend fun old(symbol: String, days: (LocalDate) -> Boolean) {
        dao.upsertAll(rows.filter { it.series == "EQ" && days(it.day) }.map {
            CandleEntity(symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.DAY.wireName, it.day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), it.open, it.open + 9, it.close - 9, it.close, 10.0)
        })
        // With today's bar held, nothing is due for a top-up.
        hour = 10
        folder.root.resolve("warm").appendText("${now()} ${now()} 0 $symbol\n")
    }

    @Test
    fun `a hole in a stored history is mended once, one stock a run`() = runBlocking {
        rows = trading(longAgo, inBe(friday.minusDays(220), friday.minusDays(47)))
        old("AAA") { it >= friday.minusDays(363) }
        // The walk used to end at the first window without EQ.
        old("BBB") { it >= friday.minusDays(47) }
        val names = listOf("AAA", "BBB")
        candles().warm(names, max = 4)
        assertEquals(sessions(friday.minusDays(362), friday), stored("AAA").filter { it >= friday.minusDays(362) })
        assertTrue("$asked", asked.size in 5..7)
        asked.clear()
        candles().warm(names, max = 4)
        assertEquals(sessions(friday.minusDays(362), friday), stored("BBB").filter { it >= friday.minusDays(362) })
        assertTrue("$asked", asked.size in 5..7)
        asked.clear()
        repeat(3) { candles().warm(names, max = 4) }
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun `opening a stock mends its stored history`() = runBlocking {
        rows = trading(longAgo, inBe(friday.minusDays(110), friday.minusDays(47)))
        old("AAA") { it >= friday.minusDays(363) }
        repeat(2) { candles().request("AAA", com.abhinavxt.newsforge.core.quote.CandleInterval.DAY) }
        assertEquals(sessions(friday.minusDays(363)), stored("AAA").filter { it >= friday.minusDays(363) })
        assertTrue("$asked", asked.size in 5..7)
    }

    @Test
    fun `whole histories are not asked for, and a new or slow stock once`() = runBlocking {
        rows = trading(longAgo) { "EQ" }
        val names = (1..20).map { "S$it" }
        for (name in names) old(name) { it >= friday.minusDays(363) }
        repeat(3) { candles().warm(names) }
        assertEquals(emptyList<String>(), asked)

        rows = rows.filter { it.day >= friday.minusDays(30) }
        old("NEW") { true }
        repeat(3) { candles().warm(names + "NEW") }
        assertEquals(mapOf("EQ" to 2, "BE" to 1), requests())

        rows = trading(longAgo) { "EQ" }.reversed().filterIndexed { i, _ -> i % 8 == 0 }.reversed().map { it.copy(open = 100.0, close = 100.0, previous = 100.0) }
        old("SLOW") { it >= friday.minusDays(363) }
        repeat(3) { candles().warm(names + "SLOW") }
        assertEquals(4, requests()["EQ"])
    }

    @Test
    fun `a mend NSE does not answer waits a day`() = runBlocking {
        rows = trading(longAgo, inBe(friday.minusDays(220), friday.minusDays(47)))
        old("AAA") { it >= friday.minusDays(363) }
        failing = { true }
        candles().warm(listOf("AAA"))
        val once = asked.size
        assertTrue(once > 0)
        repeat(3) { candles().warm(listOf("AAA")) }
        assertEquals(once, asked.size)
    }

    // One scale

    private fun closes(symbol: String) = dao.rows.value.values.filter { it.symbol == symbol }.sortedBy { it.openTimeMillis }.map { it.close }

    /** At 100, falling to 60 while in BE from [from] to [to] days ago, and then at 60. */
    private fun fallen(from: Long, to: Long): List<Row> {
        var previous = 100.0
        val stay = sessions(friday.minusDays(from), friday.minusDays(to))
        return sessions(longAgo).map { day ->
            val at = stay.indexOf(day)
            val close = if (at >= 0) 100.0 - 40.0 * (at + 1) / stay.size else if (day < stay.first()) 100.0 else 60.0
            Row(day, if (at >= 0) "BE" else "EQ", previous, close, previous).also { previous = close }
        }
    }

    private fun wholeYears() = rows.filter { it.day >= friday.minusDays(729) }.map { it.close }

    @Test
    fun `a fall in BE is not read as a split by later top-ups`() = runBlocking {
        rows = fallen(60, 30)
        candles().topUp("ABC")
        val first = closes("ABC")
        assertEquals(100.0, first.first(), 0.0)
        repeat(3) {
            assertEquals(friday, java.time.Instant.ofEpochMilli(candles().topUp("ABC")!!).atZone(MarketClock.ZONE).toLocalDate())
            assertEquals(first, closes("ABC"))
        }
    }

    @Test
    fun `a fall across sessions neither series has is not a split, one between neighbours is`() = runBlocking {
        rows = fallen(60, 30).filter { it.series == "EQ" }
        assertEquals(rows.filter { it.day >= friday.minusDays(363) }.map { it.close }, market().history("ABC")!!.map { it.close })
        // As it is between days without trades, each row carrying the last close over.
        rows = trading(longAgo) { "EQ" }.map { if (it.day < friday.minusDays(20)) it.copy(open = 200.0, close = 200.0, previous = 200.0) else it.copy(open = 100.0, close = 100.0, previous = 100.0) }
            .filter { it.day !in friday.minusDays(35)..friday.minusDays(20) }
        val at = rows.indexOfFirst { it.close == 100.0 }
        rows = rows.toMutableList().also { it[at] = it[at].copy(previous = 200.0) }
        assertEquals(listOf(100.0), market().history("ABC")!!.map { it.close }.distinct())
    }

    /** What the old version kept: the fall across the hole read as a split by each load of [reach] days. */
    private suspend fun misread(symbol: String, held: Long, reach: Long) {
        val hole = rows.first { it.series == "BE" }.day
        old(symbol) { it >= friday.minusDays(held) }
        dao.upsertAll(dao.rows.value.values.filter { it.symbol == symbol && it.openTimeMillis < hole.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli() && it.openTimeMillis >= friday.minusDays(reach).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli() }
            .map { it.copy(open = it.open * .6, high = it.high * .6, low = it.low * .6, close = it.close * .6) })
    }

    @Test
    fun `after a repair all that is stored is on one scale`() = runBlocking {
        for ((held, reach) in listOf(363L to 90L, 729L to 90L, 729L to 363L)) for (how in 0..2) {
            rows = fallen(60, 30)
            dao.rows.value = emptyMap()
            folder.root.listFiles()!!.forEach { it.delete() }
            misread("ABC", held, reach)
            asked.clear()
            when (how) {
                0 -> candles().warm(listOf("ABC"))
                1 -> candles().topUp("ABC")
                else -> { hour = 20; candles().warm(listOf("ABC"), mend = false) }
            }
            val want = rows.filter { it.day >= friday.minusDays(held) }.map { it.close }
            assertEquals("$held $reach $how", want, closes("ABC").takeLast(want.size))
            val once = asked.size
            assertTrue("$once", once <= 14)
            candles().topUp("ABC")
            assertTrue("${asked.drop(once)}", asked.size - once <= 2)
        }
    }

    @Test
    fun `a repair cut anywhere leaves the old history or the whole new one, and is completed later`() = runBlocking {
        // The last stay begins where a top-up's reach does, so that nothing in it is held already.
        for ((from, to) in listOf(60L to 30L, 130L to 40L, 90L to 40L)) for (how in 0..3) for (kind in 0..2) for (at in 1..16) {
            rows = fallen(from, to)
            today = friday
            dao.rows.value = emptyMap()
            folder.root.listFiles()!!.forEach { it.delete() }
            misread("ABC", 729, if (from > 90) 200 else 100)
            asked.clear()
            val before = closes("ABC")
            // Today's bar is held already, and is not final before the evening.
            hour = 20
            suspend fun run(c: CandleRepository) {
                when (how) {
                    0 -> c.warm(listOf("ABC"), max = 4)
                    1 -> c.topUp("ABC")
                    2 -> c.warm(listOf("ABC"), max = 4, mend = false)
                    else -> c.topUp("ABC", full = true)
                }
            }
            val market = market()
            var reads = 0
            var writes = 0
            val cutting = object : com.abhinavxt.newsforge.data.db.CandleDao by dao {
                override suspend fun upsertAll(candles: List<CandleEntity>) {
                    if (kind == 2 && ++writes == at) throw kotlinx.coroutines.CancellationException()
                    dao.upsertAll(candles)
                }
            }
            if (kind == 0) failAt = at
            runCatching {
                run(CandleRepository(cutting, clock = { now() }, log = {}, warmFile = folder.root.resolve("warm"), whole = { s, n ->
                    if (kind == 1 && ++reads == at) throw kotlinx.coroutines.CancellationException()
                    market.fetched(s, n)
                }))
            }
            failAt = 0
            val name = "stay $from to $to, way $how, cut $kind at $at"
            val want = rows.filter { it.day >= friday.minusDays(729) }.map { it.close }
            assertTrue(name, closes("ABC") == before || closes("ABC").takeLast(want.size) == want)
            // The app is started again the next day.
            today = friday.plusDays(1)
            repeat(2) { run(candles()) }
            assertEquals(name, want, closes("ABC").takeLast(want.size))
        }
    }

    @Test
    fun `a real split inside a stay in BE is on one scale, and stays so`() = runBlocking {
        val split = friday.minusDays(45)
        rows = trading(longAgo, inBe(friday.minusDays(60), friday.minusDays(30))).map { it.copy(open = 100.0, close = 100.0, previous = 100.0) }.map {
            if (it.day < split) it.copy(open = 200.0, close = 200.0, previous = 200.0) else it
        }.let { all -> val at = all.indexOfFirst { it.close == 100.0 }; all.toMutableList().also { it[at] = it[at].copy(previous = 200.0) } }
        old("ABC") { it >= friday.minusDays(729) }
        candles().warm(listOf("ABC"))
        assertEquals(listOf(100.0), closes("ABC").distinct())
        asked.clear()
        repeat(3) { candles().topUp("ABC") }
        assertEquals(listOf(100.0), closes("ABC").distinct())
        assertEquals(mapOf("EQ" to 3), requests())
    }

    @Test
    fun `a renamed stock keeps what NSE has no more, on the scale of the rest`() = runBlocking {
        rows = trading(longAgo) { "EQ" }.map { it.copy(open = 200.0, close = 200.0, previous = 200.0) }
        old("NEWNAME") { it >= friday.minusDays(729) }
        val held = closes("NEWNAME").size
        // Under the new name since 100 days, and split 10 days ago.
        rows = rows.filter { it.day >= friday.minusDays(100) }.map { if (it.day >= friday.minusDays(10)) it.copy(open = 100.0, close = 100.0, previous = 100.0) else it }
            .toMutableList().also { all -> val at = all.indexOfFirst { it.close == 100.0 }; all[at] = all[at].copy(previous = 200.0) }
        hour = 20
        candles().topUp("NEWNAME")
        assertEquals(List(held) { 100.0 }, closes("NEWNAME"))
        requests()
        candles().topUp("NEWNAME")
        assertEquals(1, requests()["EQ"])
    }

    @Test
    fun `Kite's bars are not written over by NSE's`() = runBlocking {
        rows = trading(longAgo) { "EQ" }.map { it.copy(open = 125.0, close = 125.0, previous = 125.0) }
            .filter { it.day >= friday.minusDays(100) }
        // A 1:4 bonus 20 days ago: Kite has restated what came before, which NSE's rows and gaps under 1.45 do not.
        val ex = friday.minusDays(20)
        rows = rows.map { if (it.day >= ex) it.copy(open = 100.0, close = 100.0, previous = 100.0) else it }
            .let { all -> val at = all.indexOfFirst { it.close == 100.0 }; all.toMutableList().also { it[at] = it[at].copy(previous = 125.0) } }
        fun kite(day: LocalDate) = Candle(day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), 100.0, 101.0, 99.0, 100.0, 777.0)
        val all = rows.map { kite(it.day) }
        candles().keep("ABC", all.dropLast(3))
        // Logged out: only the sessions Kite did not give are taken.
        candles().topUp("ABC")
        val stored = dao.rows.value.values.filter { it.symbol == "ABC" }.sortedBy { it.openTimeMillis }
        assertEquals(all.size, stored.size)
        assertEquals(listOf(100.0), stored.map { it.close }.distinct())
        assertTrue(stored.filter { it.openTimeMillis < kite(ex).openTimeMillis }.all { it.volume == 777.0 })
        // Logged in: a hole is filled by Kite, and NSE is not asked.
        asked.clear()
        dao.rows.value = emptyMap()
        val years = sessions(friday.minusDays(729)).map(::kite)
        candles().keep("XYZ", years.filter { it.openTimeMillis !in kite(friday.minusDays(90)).openTimeMillis..kite(friday.minusDays(40)).openTimeMillis })
        hour = 10
        CandleRepository(dao, clock = { now() }, whole = market()::fetched, broker = { _, _, _ -> years }, log = {}).warm(listOf("XYZ"))
        assertEquals(years.size - 1, dao.rows.value.values.count { it.symbol == "XYZ" && it.openTimeMillis < kite(friday).openTimeMillis })
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun `a top-up cut off before it is stored asks again`() = runBlocking {
        rows = trading(longAgo, inBe(friday.minusDays(50), friday.minusDays(30)))
        old("ABC") { it >= friday.minusDays(729) && it < friday.minusDays(50) }
        hour = 20
        val market = market()
        val cut = CandleRepository(
            dao, clock = { now() },
            fallback = { s, n -> market.fetched(s, n); throw kotlinx.coroutines.CancellationException() },
            whole = { s, n -> market.fetched(s, n); throw kotlinx.coroutines.CancellationException() },
            log = {}, warmFile = folder.root.resolve("warm"),
        )
        runCatching { cut.topUp("ABC") }
        candles().topUp("ABC")
        assertEquals(sessions(friday.minusDays(729)), stored("ABC"))
    }

    @Test
    fun `a look for holes that is cut off is not taken for one that found none`() = runBlocking {
        rows = trading(longAgo, inBe(friday.minusDays(220), friday.minusDays(47)))
        old("AAA") { it >= friday.minusDays(363) }
        var failing = true
        val once = object : com.abhinavxt.newsforge.data.db.CandleDao by dao {
            override suspend fun openTimesWithVolume(symbol: String, interval: String, since: Long): List<Long> =
                if (failing) throw kotlinx.coroutines.CancellationException() else dao.openTimesWithVolume(symbol, interval, since)
        }
        val candles = CandleRepository(once, clock = { now() }, whole = market()::fetched, log = {}, warmFile = folder.root.resolve("warm"))
        runCatching { candles.warm(listOf("AAA")) }
        failing = false
        candles.warm(listOf("AAA"))
        assertEquals(sessions(friday.minusDays(363)), stored("AAA").filter { it >= friday.minusDays(363) })
    }

    // Quotes

    private fun fixture(name: String) = javaClass.classLoader!!.getResource("nse/$name")!!.readText()

    @Test
    fun `a quote empty in EQ is asked in BE, which then goes first for the day`() = runBlocking {
        quote = { fixture(if (it == "BE") "symbol-data-be.json" else "symbol-data-eq-of-be.json") }
        val market = market()
        val got = market.symbolQuote("a2zinfra")!!
        assertEquals(13.93, got.ltp, 1e-9)
        assertEquals("BE", got.series)
        assertEquals(12.61, got.bandLow!!, 1e-9)
        assertEquals(listOf("EQ", "BE"), asked)
        repeat(2) { market.symbolQuote("A2ZINFRA") }
        market.intraday("A2ZINFRA", 5)
        assertEquals(listOf("BE", "BE", "A2ZINFRABEN"), asked.drop(2))
        // The next day it is back in EQ, and BE is not asked.
        asked.clear()
        today = friday.plusDays(3)
        quote = { fixture(if (it == "EQ") "symbol-data.json" else "symbol-data-eq-of-be.json") }
        assertEquals("EQ", market.symbolQuote("A2ZINFRA")!!.series)
        assertEquals(listOf("EQ"), asked)
    }

    @Test
    fun `a moment without a quote in either series does not cost the day's`() = runBlocking {
        quote = { fixture("symbol-data-eq-of-be.json") }
        val market = market()
        repeat(3) { assertNull(market.symbolQuote("A2ZINFRA")) }
        assertEquals(listOf("EQ", "BE", "EQ", "EQ"), asked)
        quote = { fixture(if (it == "BE") "symbol-data-be.json" else "symbol-data-eq-of-be.json") }
        minutes = 10
        assertEquals("BE", market.symbolQuote("A2ZINFRA")!!.series)
        // And known to be in BE, it is asked there again at once.
        quote = { fixture("symbol-data-eq-of-be.json") }
        assertNull(market.symbolQuote("A2ZINFRA"))
        quote = { fixture(if (it == "BE") "symbol-data-be.json" else "symbol-data-eq-of-be.json") }
        assertEquals("BE", market.symbolQuote("A2ZINFRA")!!.series)
    }

    @Test
    fun `the delivery of a quote of BE is not given`() = runBlocking {
        quote = { fixture(if (it == "BE") "symbol-data-be.json" else "symbol-data-eq-of-be.json") }
        assertNull(market().symbolQuote("A2ZINFRA")!!.deliveryPercent)
    }

    @Test
    fun `a stock whose quote is of BE has its history read there without waiting for a second missing session`() = runBlocking {
        rows = trading(longAgo, inBe(friday.minusDays(1), LocalDate.MAX))
        quote = { fixture(if (it == "BE") "symbol-data-be.json" else "symbol-data-eq-of-be.json") }
        val market = market()
        market.symbolQuote("A2ZINFRA")
        assertEquals(friday, days(market.rawHistory("A2ZINFRA", 10)).last())
    }
}
