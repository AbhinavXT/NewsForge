package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.home.AccountSource
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.home.HomeList
import com.abhinavxt.newsforge.core.home.HomeUniverse
import com.abhinavxt.newsforge.core.home.SparkDirection
import com.abhinavxt.newsforge.core.kite.KitePosition
import com.abhinavxt.newsforge.core.kite.KiteQuote
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.core.market.HeadlineIndex
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream

class HomeRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun at(date: LocalDate, hour: Int, minute: Int = 0) = date.atTime(hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private val friday = LocalDate.of(2026, 3, 13)
    @Volatile private var now = at(friday, 11)

    private class Fake : HomeSources {
        override val signedIn = MutableStateFlow(false)
        override fun checkLogin() = signedIn.value
        override val account = MutableStateFlow<KiteAccount?>(null)
        val accountReads = CopyOnWriteArrayList<Long>()
        var onRead: () -> Unit = {}
        var readGate: CompletableDeferred<Unit>? = null
        override suspend fun readAccount(): String? { accountReads += 1; readGate?.await(); onRead(); return null }
        val kiteAsked = CopyOnWriteArrayList<List<String>>()
        var kiteAnswers = emptyMap<String, KiteQuote>()
        override suspend fun kiteQuotes(keys: List<String>, into: MutableMap<String, KiteQuote>): String? {
            kiteAsked += keys
            into += kiteAnswers
            return null
        }
        override val headline = MutableStateFlow(Headline())
        val indexReads = CopyOnWriteArrayList<Long>()
        var onIndices: () -> Unit = {}
        override suspend fun refreshIndices() { indexReads += 1; onIndices() }
        override val rows = MutableStateFlow<Map<String, DeskPayload>>(emptyMap())
        override val quotes = MutableStateFlow<Map<String, DeskPayload>>(emptyMap())
        val rowReads = CopyOnWriteArrayList<Long>()
        var rowsBroken = false
        var onRows: () -> Unit = {}
        override suspend fun refreshRows() { rowReads += 1; onRows() }
        override fun rowsFailed() = rowsBroken
        val priced = CopyOnWriteArrayList<String>()
        var onPrice: () -> Unit = {}
        override suspend fun refreshQuotes(symbols: List<String>) { priced += symbols; onPrice() }
        var memberList = emptyList<String>()
        override suspend fun members(index: String) = memberList
        override val followed: Flow<List<String>> = flowOf(emptyList())
        override val named: Flow<List<NamedList>> = flowOf(emptyList())
        override val holdings = MutableStateFlow<List<Holding>>(emptyList())
        var onPaper: () -> Unit = {}
        override val paper: Flow<List<PaperTrade>> = flow { onPaper(); emit(emptyList()) }
        override val sessionVersion = MutableStateFlow(0)
        var bars = SessionBars(emptyList(), emptyMap())
        var onBars: () -> Unit = {}
        var onStored: () -> Unit = {}
        var onFigures: () -> Unit = {}
        var onEvents: () -> Unit = {}
        override suspend fun sessionBars(count: Int, symbols: Set<String>): SessionBars { onBars(); return bars }
        override suspend fun storedBars(symbols: List<String>): Map<String, List<com.abhinavxt.newsforge.core.quote.Candle>> { onStored(); return emptyMap() }
        var events_ = emptyList<PriceEvent>()
        override suspend fun priceEvents(): PriceEvents { onEvents(); return PriceEvents(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 13), events_) }
        override val pagesWritten = MutableStateFlow(0)
        override suspend fun savedFigures(rules: List<ScanRule>, symbols: Set<String>): Map<String, Map<Formula.Fact, Double>> { onFigures(); return emptyMap() }
        override fun cachedIpos(): IpoBoardResult? = null
        var board: () -> IpoBoardResult? = { null }
        override suspend fun ipos(): IpoBoardResult? = board()
        override val events: Flow<List<UpcomingEvent>> = flowOf(emptyList())
    }

    private val fake = Fake()
    private var layout = HomeLayout.default(HomePreferences.LIST_IDS)

    private fun repository() = HomeRepository(fake, flowOf(layout), { now }, Dispatchers.Default, tickMillis = 2)

    /** Collects [flow] for long enough to tick many times. */
    private fun <T> watch(flow: Flow<T>, during: suspend () -> Unit = { delay(60) }) = runBlocking {
        val job = launch(Dispatchers.Default) { flow.collect { } }
        during()
        job.cancelAndJoin()
    }

    private fun row(symbol: String, last: Double, previous: Double = last, at: Long = now) = symbol to DeskPayload(
        symbol, DeskPayload.KIND_EXCHANGE, at, ltp = last, previousClose = previous, dayOpen = previous,
        dayHigh = maxOf(last, previous), dayLow = minOf(last, previous), volume = 100,
    )

    @Test fun `nothing is asked until a flow is collected, nor after`() = runBlocking {
        val repository = repository()
        repository.indices()
        repository.account()
        repository.list(HomeList.MOST_ACTIVE)
        delay(40)
        assertEquals(0, fake.indexReads.size + fake.rowReads.size + fake.accountReads.size)
        assertFalse(repository.visible)

        watch(repository.indices()) {
            delay(40)
            assertTrue(repository.visible)
        }
        assertFalse(repository.visible)
        val asked = fake.indexReads.size
        now += 10 * 60_000L
        delay(40)
        assertEquals(asked, fake.indexReads.size)
    }

    @Test fun `a pinned stock outside the index rows is priced by itself, and only while watched`() {
        layout = layout.copy(pins = listOf(HomePin.Stock("INFY"), HomePin.Stock("SMALL")))
        fake.rows.value = mapOf(row("INFY", 1500.0, 1000.0))
        val pinned = repository().pinned()
        assertEquals(0, fake.priced.size)
        watch(pinned)
        assertEquals(listOf("SMALL"), fake.priced.toList())
        val prices = runBlocking { pinned.first() }
        assertEquals(HomePinQuote(1500.0, 50.0), prices["INFY"])
        assertEquals(HomePinQuote(null, null), prices["SMALL"])
    }

    @Test fun `pinned and held stocks take turns from one queue, one quote at a time`() {
        layout = layout.copy(pins = listOf(HomePin.Stock("SMALL")))
        fake.holdings.value = (1..30).map { Holding("H$it", 1.0, 10.0) }
        fake.rows.value = mapOf(row("INFY", 1500.0))
        val repository = repository()
        runBlocking {
            val jobs = listOf(repository.account(), repository.pinned()).map { launch(Dispatchers.Default) { it.collect { } } }
            repeat(3) {
                delay(60)
                assertEquals(it + 1, fake.priced.size)
                now += 25_000
            }
            jobs.forEach { it.cancelAndJoin() }
        }
        assertTrue("SMALL" in fake.priced)
    }

    @Test fun `indices are asked two minutes apart while the market trades`() {
        fake.onIndices = { fake.headline.value = Headline(layout.indices.map { HeadlineIndex(it, 1.0, null, null, null, null, null, null, null) }, now) }
        watch(repository().indices()) {
            delay(60)
            assertEquals(1, fake.indexReads.size)
            now += 119_000
            delay(60)
            assertEquals(1, fake.indexReads.size)
            now += 1_000
            delay(60)
            assertEquals(2, fake.indexReads.size)
        }
    }

    @Test fun `out of market hours indices are asked once`() {
        now = at(friday.plusDays(1), 11)
        fake.onIndices = { fake.headline.value = Headline(layout.indices.map { HeadlineIndex(it, 1.0, null, null, null, null, null, null, null) }, now) }
        watch(repository().indices()) {
            delay(40)
            now += 60 * 60_000L
            delay(60)
        }
        assertEquals(1, fake.indexReads.size)
    }

    @Test fun `signed in, Kite answers for the indices and NSE is not asked`() {
        fake.signedIn.value = true
        fake.kiteAnswers = layout.indices.associate { "NSE:$it" to KiteQuote(110.0, 100.0, null, null) }
        val repository = repository()
        val shown = runBlocking { withTimeout(5_000) { repository.indices().first { it.all { i -> i.last != null } } } }
        assertEquals(10.0, shown.first().changePercent!!, 1e-9)
        assertEquals(listOf("NSE:NIFTY 50", "NSE:NIFTY BANK"), fake.kiteAsked.first())
        assertEquals(0, fake.indexReads.size)
    }

    @Test fun `the account is the phone's when signed out and Zerodha's when signed in`() = runBlocking {
        fake.holdings.value = listOf(Holding("A", 2.0, 90.0))
        fake.rows.value = mapOf(row("A", 100.0))
        val repository = repository()
        val out = withTimeout(5_000) { repository.account().first() }
        assertEquals(AccountSource.PHONE, out.summary.holdings!!.source)
        assertEquals(200.0, out.summary.holdings!!.current!!, 1e-9)
        assertEquals(0, fake.accountReads.size)

        fake.signedIn.value = true
        fake.onRead = { fake.account.value = KiteAccount(holdings = listOf(KitePosition("B", 1, 10.0, 12.0, pnl = 2.0)), free = 5.0, atMillis = now + 1) }
        val signedIn = withTimeout(5_000) { repository.account().first { it.atMillis != null } }
        assertEquals(AccountSource.ZERODHA, signedIn.summary.holdings!!.source)
        assertEquals(5.0, signedIn.summary.funds!!, 1e-9)
    }

    @Test fun `Zerodha is read at most every five minutes, and at once on a pull`() {
        fake.signedIn.value = true
        fake.onRead = { fake.account.value = KiteAccount(atMillis = now) }
        val repository = repository()
        watch(repository.account()) {
            delay(60)
            now += 5 * 60_000L - 1
            delay(60)
            assertEquals(1, fake.accountReads.size)
            now += 1
            delay(60)
            assertEquals(2, fake.accountReads.size)
        }
        runBlocking { repository.refresh() }
        assertEquals(3, fake.accountReads.size)
    }

    @Test fun `gaps and sparklines are read against the rows' day, not today`() = runBlocking {
        // Saturday; the rows are Friday's.
        now = at(friday.plusDays(1), 11)
        val days = (9..13).map { LocalDate.of(2026, 3, it) }
        fun bars(vararg closes: Double) = DoubleArray(closes.size * 5) { if (it % 5 == 4) 1.0 else closes[it / 5] }
        // A trades at half from the 11th, by a listed split; B halves with nothing listed.
        fake.bars = SessionBars(days, mapOf("A" to bars(100.0, 100.0, 50.0, 50.0, 55.0), "B" to bars(100.0, 100.0, 50.0, 50.0, 55.0)))
        fake.events_ = listOf(PriceEvent("A", days[2], PriceAction.SPLIT, 0.5))
        fake.rows.value = mapOf(row("A", 55.0, 50.0, at(friday, 15, 30)), row("B", 55.0, 50.0, at(friday, 15, 30)))
        val state = withTimeout(5_000) { repository().list(HomeList.MOST_ACTIVE).first() }
        val spark = state.rows.associate { it.symbol to it.spark }
        // Friday's own bar is not drawn twice.
        assertEquals(listOf(50.0, 50.0, 50.0, 50.0, 55.0), spark["A"]!!.points)
        assertEquals(SparkDirection.UP, spark["A"]!!.direction)
        assertNull(spark["B"])
        // Against Thursday's high of 50 the open of 50 is no gap; against Friday's bar it would be judged otherwise.
        val gaps = withTimeout(5_000) { repository().list(HomeList.GAP_UP).first() }
        assertEquals(2, gaps.considered)
        assertTrue(gaps.rows.isEmpty())
    }

    @Test fun `a company list reads saved pages and asks no server`() {
        val asked = CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            asked += chain.request().url.toString()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("x")
                .body("".toResponseBody("text/html".toMediaType())).build()
        }.build()
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        val saved = File(folder.root, "screener/TCS.html.gz").apply { parentFile!!.mkdirs() }
        GZIPOutputStream(saved.outputStream()).use { it.write(javaClass.getResource("/research/screener-tcs.html")!!.readBytes()) }
        // Older than a scan takes it, within the week the home page allows.
        saved.setLastModified(System.currentTimeMillis() - 3 * ResearchRepository.PAGE_MAX_AGE_MS)
        val fetcher = FeedFetcher(client)
        val facts = FactsRepository(
            ResearchRepository(fetcher, directory, folder.root),
            MarketDataRepository(fetcher, ScanPreferences(FakePreferences())),
        )

        val figures = runBlocking { savedFigures(facts, HomeList.MARKET_CAP.rules, setOf("TCS", "INFY")) }
        assertNotNull(figures["TCS"]?.get(Formula.Fact.MARKET_CAP))
        assertNull(figures["INFY"]?.get(Formula.Fact.MARKET_CAP))
        HomeList.entries.filter { it.fromPages }.forEach { runBlocking { savedFigures(facts, it.rules, setOf("TCS", "INFY")) } }
        assertEquals(emptyList<String>(), asked.toList())
    }

    @Test fun `indices alone cost one index call, two minutes apart`() {
        val asked = CopyOnWriteArrayList<String>()
        val body = javaClass.getResource("/nse/index-data.json")!!.readBytes()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            asked += chain.request().url.toString()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val market = MarketDataRepository(FeedFetcher(client), ScanPreferences(FakePreferences()), clock = { now })
        fun calls() = asked.count { "functionName=getIndexData" in it }
        runBlocking {
            market.refreshIndices()
            assertTrue(market.headline.value.indices.isNotEmpty())
            now += 119_000
            market.refreshIndices()
            assertEquals(1, calls())
            now += 1_000
            market.refreshIndices()
        }
        assertEquals(2, calls())
        assertTrue(asked.none { "getMarketStatistics" in it })
    }

    @Test fun `the layout is saved and read back`() = runBlocking {
        val prefs = FakePreferences()
        val changed = HomeLayout.default(HomePreferences.LIST_IDS).copy(chartButton = false, indices = listOf("NIFTY IT"))
        HomePreferences({ prefs }, Dispatchers.Unconfined).save(changed)
        assertEquals(changed, HomePreferences({ prefs }).layout.first())
    }

    @Test fun `a save before any collection opens the file off the caller's thread`() = runBlocking {
        val opened = CompletableDeferred<Thread>()
        val preferences = HomePreferences({ opened.complete(Thread.currentThread()); FakePreferences() })
        preferences.save(HomeLayout.default(HomePreferences.LIST_IDS))
        assertTrue(withTimeout(5_000) { opened.await() } !== Thread.currentThread())
    }

    /** Lets the ticks run, then moves the clock on, for [minutes] in steps of [step] milliseconds. */
    private suspend fun pass(minutes: Int, step: Long) = repeat((minutes * 60_000L / step).toInt()) {
        delay(12)
        now += step
    }

    @Test fun `thirty held stocks cost at most twelve quote pages in five minutes`() {
        fake.holdings.value = (1..30).map { Holding("H$it", 1.0, 10.0) }
        fake.rows.value = mapOf(row("A", 100.0))
        val repository = repository()
        val at = CopyOnWriteArrayList<Long>()
        val start = now
        // Every read fails: each has still had its turn.
        fake.onPrice = { at += now; throw IOException("refused") }
        runBlocking {
            val jobs = List(2) { launch(Dispatchers.Default) { repository.account().collect { } } }
            pass(10, 5_000)
            jobs.forEach { it.cancelAndJoin() }
        }
        // The tenth minute's own instant is the next window's.
        val within = at.count { it < start + 600_000 }
        assertTrue("$within", within in 20..24)
        assertEquals(at.size, fake.priced.size)
        assertTrue(at.zipWithNext().all { (a, b) -> b - a >= 25_000 })
        assertTrue(at.all { from -> at.count { it >= from && it < from + 300_000 } <= 12 })
        assertEquals(at.size, fake.priced.toSet().size)
    }

    private fun failing() {
        throw IllegalStateException("5 TCS at 3000")
    }

    @Test fun `a list outlives a failing read and recovers`() {
        fake.rows.value = mapOf(row("A", 55.0, 50.0))
        fun recovers(list: HomeList, set: (() -> Unit) -> Unit) = runBlocking {
            set { failing() }
            val seen = CopyOnWriteArrayList<HomeListState>()
            val repository = repository()
            val job = launch(Dispatchers.Default) { repository.list(list).collect { seen += it } }
            withTimeout(5_000) { while (seen.none { it.failed }) delay(2) }
            delay(20)
            set {}
            withTimeout(5_000) { while (seen.last().failed) delay(2) }
            assertTrue(job.isActive)
            job.cancelAndJoin()
        }
        recovers(HomeList.MOST_ACTIVE) { fake.onBars = it }
        recovers(HomeList.GAP_UP) { fake.onBars = it }
        recovers(HomeList.MOST_ACTIVE) { fake.onStored = it }
        recovers(HomeList.MOST_ACTIVE) { fake.onEvents = it }
        recovers(HomeList.MARKET_CAP) { fake.onFigures = it }
    }

    @Test fun `the account outlives failing paper trades and recovers`() = runBlocking {
        fake.onPaper = { failing() }
        val seen = CopyOnWriteArrayList<HomeAccount>()
        val repository = repository()
        val job = launch(Dispatchers.Default) { repository.account().collect { seen += it } }
        withTimeout(5_000) { while (seen.none { it.error != null }) delay(2) }
        fake.onPaper = {}
        withTimeout(5_000) { while (seen.last().error != null) delay(2) }
        job.cancelAndJoin()
    }

    @Test fun `IPOs outlive a failing read and recover`() = runBlocking {
        var reads = 0
        val board = IpoBoardResult(emptyList(), "x", now)
        fake.board = { if (reads++ < 3) failing(); board }
        assertEquals(board, withTimeout(5_000) { repository().ipos().first { it.value != null }.value })
    }

    @Test fun `a pull answers any failure with a message that quotes none of it`() = runBlocking {
        fake.signedIn.value = true
        fake.onRead = { failing() }
        assertEquals("Could not read Zerodha", repository().refresh())
    }

    @Test fun `prices that cannot be fetched are said so, and a pull recovers`() = runBlocking {
        fake.rowsBroken = true
        val repository = repository()
        val none = withTimeout(5_000) { repository.list(HomeList.MOST_ACTIVE).first { it.unreachable } }
        assertEquals(0, none.universe)
        assertEquals("Could not update. Check the connection.", repository.refresh())

        fake.onRows = { fake.rowsBroken = false; fake.rows.value = mapOf(row("A", 100.0)) }
        assertNull(repository.refresh())
        val read = withTimeout(5_000) { repository.list(HomeList.MOST_ACTIVE).first { it.universe == 1 } }
        assertFalse(read.unreachable)
    }

    @Test fun `a member list that did not arrive is asked for again on a pull`() = runBlocking {
        layout = layout.copy(universe = HomeUniverse.Index("NIFTY 100"))
        fake.rows.value = mapOf(row("A", 100.0))
        val repository = repository()
        val seen = CopyOnWriteArrayList<HomeListState>()
        val job = launch(Dispatchers.Default) { repository.list(HomeList.MOST_ACTIVE).collect { seen += it } }
        withTimeout(5_000) { while (seen.lastOrNull()?.unreachable != true) delay(5) }
        fake.memberList = listOf("A")
        repository.refresh()
        withTimeout(5_000) { while (seen.last().universe != 1) delay(5) }
        assertFalse(seen.last().unreachable)
        job.cancelAndJoin()
    }

    @Test fun `a deleted list gives way to the default index and says so`() = runBlocking {
        layout = layout.copy(universe = HomeUniverse.Named("gone"))
        fake.rows.value = mapOf(row("A", 100.0))
        val state = withTimeout(5_000) { repository().list(HomeList.MOST_ACTIVE).first() }
        assertTrue(state.listDeleted)
        assertEquals(1, state.universe)
    }

    @Test fun `a tick and two pulls at once read Zerodha once`() = runBlocking {
        fake.signedIn.value = true
        fake.onRead = { fake.account.value = KiteAccount(atMillis = now) }
        val gate = CompletableDeferred<Unit>()
        fake.readGate = gate
        val repository = repository()
        val job = launch(Dispatchers.Default) { repository.account().collect { } }
        withTimeout(5_000) { while (fake.accountReads.isEmpty()) delay(2) }
        val pulls = List(2) { launch(Dispatchers.Default) { repository.refresh() } }
        delay(50)
        gate.complete(Unit)
        pulls.forEach { it.join() }
        job.cancelAndJoin()
        assertEquals(1, fake.accountReads.size)
    }

    @Test fun `with the market shut one read after the close is enough`() {
        fake.signedIn.value = true
        fake.onRead = { fake.account.value = KiteAccount(atMillis = now) }
        // Read in the session, then left until the evening.
        fake.account.value = KiteAccount(atMillis = at(friday, 14))
        now = at(friday, 20)
        watch(repository().account()) {
            delay(40)
            now += 60 * 60_000L
            delay(60)
        }
        assertEquals(1, fake.accountReads.size)
    }

    @Test fun `the indices are read again fifteen minutes after the close, not at it`() {
        now = at(friday, 15, 29)
        fake.onIndices = { fake.headline.value = Headline(layout.indices.map { HeadlineIndex(it, 1.0, null, null, null, null, null, null, null) }, now) }
        watch(repository().indices()) {
            delay(40)
            now = at(friday, 15, 44)
            delay(60)
            assertEquals(1, fake.indexReads.size)
            now = at(friday, 15, 45)
            delay(60)
            assertEquals(2, fake.indexReads.size)
            now = at(friday, 18)
            delay(60)
        }
        assertEquals(2, fake.indexReads.size)
    }
}
