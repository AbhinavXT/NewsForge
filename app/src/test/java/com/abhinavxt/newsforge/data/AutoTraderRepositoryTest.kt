package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.auto.AutoPage
import com.abhinavxt.newsforge.core.auto.AutoRun
import com.abhinavxt.newsforge.core.auto.AutoSettings
import com.abhinavxt.newsforge.core.auto.AutoState
import com.abhinavxt.newsforge.core.auto.Judged
import com.abhinavxt.newsforge.core.auto.LearnReport
import com.abhinavxt.newsforge.core.auto.StockList
import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlin.random.Random

class AutoTraderRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val days = AutoRun.tradingDays(LocalDate.of(2021, 1, 1).toEpochDay(), LocalDate.of(2026, 6, 1).toEpochDay())

    private fun evening(day: Long) = ZonedDateTime.of(LocalDate.ofEpochDay(day), LocalTime.of(18, 0), MarketClock.ZONE).toInstant().toEpochMilli()

    private fun walk(seed: Int, sessions: List<Long>): List<Candle> {
        val r = Random(seed)
        var price = 100.0
        return sessions.map { day ->
            val open = price
            price *= 1 + (r.nextDouble() - 0.5) * 0.06
            val at = LocalDate.ofEpochDay(day).atTime(9, 15).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
            Candle(at, open, maxOf(open, price) * 1.005, minOf(open, price) * 0.995, price, 100_000.0)
        }
    }

    private class Store(var text: String? = null) : AutoStore {
        var writes = 0
        /** The write that never reaches the disk, as if the app died there. */
        var drop = 0
        val aside = ArrayList<String>()
        override fun read() = text
        override fun write(text: String?) {
            if (++writes != drop) this.text = text
        }
        override fun setAside(text: String) {
            if (text !in aside) aside += text
        }
    }

    private inner class Sources(stocks: Int, val length: Int = 700) : AutoSources {
        val all = (1..stocks).associate { "S$it" to walk(it, days.take(length)) }
        var now = evening(days[length - 1])
        var listed: List<String>? = all.keys.toList()
        var onNifty: () -> Unit = {}
        var longReads = 0
        var starts = 0
        val stored = HashSet<String>()
        val notes = LinkedHashMap<String, DeskNotice>()
        override var hasHistory = false
        var online = true
        var topUps = 0
        /** Stocks whose history never comes, and what a top-up does to the login. */
        val failing = HashSet<String>()
        var loginEnds = false
        override suspend fun symbols(list: StockList) = listed
        override suspend fun bars(symbols: Collection<String>): Map<String, List<Candle>> {
            delay(1)
            val today = AutoRun.lastFinished(now)
            return symbols.mapNotNull { s -> all[s]?.let { bars -> s to bars.filter { ScanDigest.dayOf(it.openTimeMillis) <= today } } }.toMap()
        }
        override suspend fun indexSession(index: String, day: Long) = Unit
        /** The last session stored for each stock, when the test keeps track of it. */
        val has = HashMap<String, Long>()
        /** What a top-up brings: by default nothing answers. */
        var onTopUp: (String) -> Long? = { null }
        /** When NSE stopped answering: closes up to then are still in memory. */
        var niftyUpTo = Long.MAX_VALUE
        override suspend fun topUp(symbol: String, full: Boolean): Long? {
            topUps++
            if (loginEnds) hasHistory = false
            return onTopUp(symbol)
        }
        override suspend fun newestStored(symbol: String): Long? = null
        override suspend fun niftyNow() =
            if (online) days.filter { it <= niftyUpTo }.associate { LocalDate.ofEpochDay(it) to 1000.0 } else emptyMap()
        override fun storedLong(symbol: String, upTo: Long) = all[symbol]?.takeIf { symbol in stored }

        override suspend fun longBars(symbol: String, upTo: Long): List<Candle> {
            longReads++
            if (loginEnds) hasHistory = false
            if (!online || symbol in failing) return emptyList()
            stored += symbol
            return all.getValue(symbol)
        }
        override suspend fun keep(symbol: String, bars: List<Candle>) = Unit
        override suspend fun nifty(): Map<LocalDate, Double> {
            onNifty()
            if (!online) return emptyMap()
            return days.associate { LocalDate.ofEpochDay(it) to 1000.0 }
        }
        override suspend fun shareFactors(symbol: String, from: LocalDate) = emptyList<Pair<LocalDate, Double>>()
        override suspend fun note(notices: List<DeskNotice>) {
            notices.forEach { notes.putIfAbsent(it.key, it) }
        }
        override fun startLearning() {
            starts++
        }
    }

    private fun repo(store: Store, sources: Sources, name: String = "c") =
        AutoTraderRepository(store, sources, folder.root.resolve(name), clock = { sources.now })

    /** A trader that has learned and is trading a quick rule, up to the session [at]. */
    private fun trading(sources: Sources, at: Int): String {
        val rule = Watched(Strategy.PRICE_SMA, listOf(10.0))
        val pick = Judged(rule, null, null)
        return AutoState.start(AutoSettings(), sources.all.keys.sorted(), after = days[at])
            .copy(report = LearnReport(days[at], days[300], listOf(pick), 1), picks = listOf(pick), verified = sources.all.keys.toSet())
            .encode()
    }

    private fun AutoState.outcome() = listOf(trades, days.map { it.copy() }, lastSession, realised, closes, log.map { it.first to it.second.removeSuffix(" (caught up later)") })

    private fun daily(sources: Sources, store: Store, from: Int, to: Int) = runBlocking {
        val repo = repo(store, sources)
        for (i in from..to) {
            sources.now = evening(days[i])
            repo.tick()
        }
        AutoState.decode(store.text)!!
    }

    @Test
    fun aRestartAfterThreeSessionsOfflineEqualsThreeDailyRuns() {
        val sources = Sources(8)
        val start = trading(sources, 600)
        val oneByOne = daily(sources, Store(start), 601, 630)
        val store = Store(daily(sources, Store(start), 601, 627).encode())
        val late = daily(sources, store, 630, 630)
        assertTrue("nothing traded, so this proves nothing", oneByOne.trades.isNotEmpty())
        assertEquals(oneByOne.outcome(), late.outcome())
    }

    @Test
    fun aKillBetweenAnyTwoWritesGivesTheSameEnd() {
        val sources = Sources(8)
        val start = trading(sources, 600)
        val clean = Store(start)
        val expected = daily(sources, clean, 601, 620)
        for (lost in 1..clean.writes) {
            val store = Store(start).apply { drop = lost }
            daily(sources, store, 601, 620)
            // Once more, in case the lost write was the last one.
            assertEquals("write $lost lost", expected.outcome(), daily(sources, store, 620, 620).outcome())
        }
    }

    @Test
    fun twoOverlappingTicksAddNothing() = runBlocking {
        val sources = Sources(8)
        val start = trading(sources, 600)
        sources.now = evening(days[640])
        val alone = Store(start).also { repo(it, sources).tick() }
        val both = Store(start)
        val repo = repo(both, sources, "d")
        listOf(async { repo.tick() }, async { repo.tick() }).awaitAll()
        assertEquals(alone.text, both.text)
    }

    private fun learning(sources: Sources, store: Store, settings: AutoSettings = AutoSettings()): AutoTraderRepository {
        val repo = repo(store, sources)
        runBlocking { repo.start(settings) }
        return repo
    }

    @Test
    fun learningReadsTwoStocksARunAndThenTradesFromTheNextSession() = runBlocking {
        val sources = Sources(5)
        val store = Store()
        val repo = learning(sources, store)
        assertEquals(5, AutoState.decode(store.text)!!.symbols.size)
        assertNotNull(repo.page.value.state)
        assertFalse(repo.learnSome(Long.MAX_VALUE))
        assertEquals(2, sources.longReads)
        assertEquals(2, repo.page.value.learning!!.stocksRead)
        assertFalse(repo.learnSome(Long.MAX_VALUE))
        sources.now = evening(days[705.coerceAtMost(days.lastIndex)])
        assertTrue(repo.learnSome(Long.MAX_VALUE))
        val state = AutoState.decode(store.text)!!
        assertEquals(1, state.report!!.runs)
        assertNull(state.job)
        assertEquals("learned on bars to the start", days[699], state.report!!.learnedThrough)
        assertEquals("but trades only from now", AutoRun.lastFinished(sources.now), state.lastSession)
        assertTrue(state.days.isEmpty())
        assertNull(repo.page.value.learning)
    }

    private fun learnAll(repo: AutoTraderRepository) = runBlocking {
        repeat(5) { if (repo.learnSome(Long.MAX_VALUE)) return@runBlocking }
    }

    @Test
    fun aSettingsChangeDuringLearningIsNotLostAndDoesNotMixUnits() {
        val sources = Sources(2)
        val store = Store()
        val repo = learning(sources, store)
        var judgings = 0
        val changed = AutoSettings(riskPercent = 2.0)
        sources.onNifty = { if (judgings++ == 0) runBlocking { repo.change(changed) } }
        learnAll(repo)
        val state = AutoState.decode(store.text)!!
        assertEquals(changed, state.settings)
        assertNotNull(state.report)
        assertEquals("judged again with the new costs", 2, judgings)
    }

    @Test
    fun aResetDuringLearningDoesNotWriteIntoTheNewTrader() {
        val sources = Sources(2)
        val store = Store()
        val repo = learning(sources, store)
        var once = true
        sources.onNifty = {
            if (once) {
                once = false
                repo.reset()
                sources.now += 1_000
                runBlocking { repo.start(AutoSettings(money = 50_000.0)) }
                // Stop the run here: whatever the new trader holds came from the old learning or from nowhere.
                sources.listed = null
            }
        }
        runBlocking { repo.learnSome(sources.now + 500) }
        val state = AutoState.decode(store.text)!!
        assertEquals(50_000.0, state.settings.money, 0.0)
        assertNull(state.report)
        assertNotNull(state.job)
    }

    @Test
    fun resetCanBeUndoneUntilAnotherIsStarted() = runBlocking {
        val sources = Sources(2)
        val store = Store()
        val repo = learning(sources, store)
        val before = store.text
        repo.reset()
        assertNull(store.text)
        assertTrue(repo.page.value.canUndo)
        repo.undoReset()
        assertEquals(before, store.text)
        repo.reset()
        repo.start(AutoSettings(money = 20_000.0))
        val after = store.text
        repo.undoReset()
        assertEquals(after, store.text)
    }

    @Test
    fun damagedSavedTextIsKeptAside() = runBlocking {
        val sources = Sources(2)
        val store = Store("auto=1\nmoney=12")
        val repo = repo(store, sources)
        assertTrue("nothing is read on the thread that builds it", repo.page.value.loading)
        repo.tick()
        assertFalse("a page with no trader yet must offer the start", repo.page.value.loading)
        repo.tick()
        repo.setPaused(true)
        assertEquals("auto=1\nmoney=12", store.text)
        assertEquals(listOf("auto=1\nmoney=12"), store.aside)
        assertTrue(repo.page.value.problem!!.contains("damaged"))
        assertEquals(1, repo.restore(trading(sources, 600)))
        assertNull(repo.page.value.problem)
    }

    @Test
    fun anEmptyOrUnreadableListStartsNothing() = runBlocking {
        val sources = Sources(2)
        val store = Store()
        val repo = repo(store, sources)
        sources.listed = null
        repo.start(AutoSettings())
        sources.listed = emptyList()
        repo.start(AutoSettings(list = StockList.HELD))
        assertNull(store.text)
        assertTrue(repo.page.value.problem!!.contains("empty"))
    }

    @Test
    fun restoreRefusesToMergeIntoARunningTrader() {
        val sources = Sources(2)
        val backup = trading(sources, 600)
        val running = trading(sources, 610)
        val store = Store(running)
        assertEquals(0, repo(store, sources).restore(backup))
        assertEquals(running, store.text)
        val fresh = Store()
        assertEquals(0, repo(fresh, sources).restore("junk"))
        assertEquals(1, repo(fresh, sources).restore(backup))
        assertEquals(backup, fresh.text)
    }

    @Test
    fun fourDaysOfflineDoNotUseUpALearningsAllowance() = runBlocking {
        val sources = Sources(4)
        sources.failing += "S1"
        val repo = learning(sources, Store())
        suspend fun runOn(day: Int) {
            sources.now = evening(days[day])
            repo.learnSome(Long.MAX_VALUE)
        }
        repeat(3) { runOn(699) }
        sources.online = false
        for (day in 700..703) runOn(day)
        sources.online = true
        runOn(704)
        assertEquals("two days of real tries, however long ago the first", 3, repo.page.value.learning!!.stocksRead)
        runOn(705)
        assertNull("the third gives it up and the learning ends", repo.page.value.learning)
    }

    @Test
    fun aLoginLostOnTheFirstOfFiftyStocksDoesNotSendTheRestToNse() = runBlocking {
        val sources = Sources(50)
        val learner = Sources(50).apply { hasHistory = true; loginEnds = true }
        learning(learner, Store()).learnSome(Long.MAX_VALUE)
        assertEquals(2, learner.longReads)
        sources.hasHistory = true
        sources.loginEnds = true
        val store = Store(trading(sources, 600))
        sources.now = evening(days[700 - 1])
        // Its bars end before the latest session, so every stock is wanted.
        val behind = object : AutoSources by sources {
            override suspend fun bars(symbols: Collection<String>) =
                sources.bars(symbols).mapValues { (_, bars) -> bars.filter { ScanDigest.dayOf(it.openTimeMillis) <= days[600] } }
        }
        AutoTraderRepository(store, behind, folder.root.resolve("e"), clock = { sources.now }).tick()
        assertEquals(4, sources.topUps)
    }

    @Test
    fun theWaitBetweenTriesGrowsAndStartsAgainWithANewSession() = runBlocking {
        val sources = Sources(8, length = 601)
        val store = Store(trading(sources, 600))
        val repo = repo(store, sources)
        val start = evening(days[601])
        for (sync in 0 until 32) {
            sources.now = start + sync * 15 * 60_000L
            repo.tick()
        }
        // Syncs 0, 1, 3, 7, 15 and 31: 15 minutes, doubling, up to four hours.
        assertEquals(6 * 4, sources.topUps)
        sources.now = evening(days[602])
        repo.tick()
        assertEquals(7 * 4, sources.topUps)
    }

    @Test
    fun closesLeftInMemoryDoNotMakeABlockedNseLookAlive() = runBlocking {
        val sources = Sources(6)
        sources.failing += listOf("S5", "S6")
        sources.niftyUpTo = days[699]
        val repo = learning(sources, Store())
        repeat(3) {
            sources.now = evening(days[699])
            repo.learnSome(Long.MAX_VALUE)
        }
        assertEquals(4, repo.page.value.learning!!.stocksRead)
        for (day in 702..712) {
            sources.now = evening(days[day])
            repo.learnSome(Long.MAX_VALUE)
        }
        assertEquals("the other two are still waited for", 4, repo.page.value.learning!!.stocksRead)
    }

    @Test
    fun aLearningThatCannotReadMostOfTheListStopsAndSaysSo() = runBlocking {
        val sources = Sources(6)
        sources.failing += listOf("S1", "S2", "S3", "S4")
        val store = Store()
        val repo = learning(sources, store)
        for (day in 700..760) {
            sources.now = evening(days[day])
            repo.learnSome(Long.MAX_VALUE)
        }
        assertTrue(AutoState.decode(store.text)!!.job!!.stopped)
        assertTrue("${sources.longReads} reads", sources.longReads <= 20)
        assertNull(repo.page.value.learning)
        assertTrue(AutoPage.status(repo.page.value).notes.contains(AutoPage.STUCK))
        sources.failing.clear()
        repo.learnAgain()
        repeat(5) { repo.learnSome(Long.MAX_VALUE) }
        assertNotNull(AutoState.decode(store.text)!!.report)
    }

    @Test
    fun fortyFiveHeldStocksOnlineOnlyFourHoursAnEveningStayWithinTwoSessions() = runBlocking {
        val sources = Sources(45)
        val at = days[600]
        sources.all.keys.forEach { sources.has[it] = at }
        // NSE answers, but has each day's bar only from the next day on.
        sources.onTopUp = { symbol ->
            val last = days[days.indexOf(AutoRun.lastFinished(sources.now)) - 1]
            sources.has[symbol] = last
            sources.all.getValue(symbol).last { ScanDigest.dayOf(it.openTimeMillis) <= last }.openTimeMillis
        }
        val behind = object : AutoSources by sources {
            override suspend fun bars(symbols: Collection<String>) = symbols.associateWith { s ->
                sources.all.getValue(s).filter { ScanDigest.dayOf(it.openTimeMillis) <= sources.has.getValue(s) }
            }
        }
        val held = sources.all.keys.mapIndexed { i, s -> PaperTrade(i + 1L, s, true, 1, 100.0, 1.0, null, evening(at), setup = "PRICE_SMA:10.0", firstStop = 1.0) }
        val store = Store(AutoState.decode(trading(sources, 600))!!.copy(trades = held).encode())
        val repo = AutoTraderRepository(store, behind, folder.root.resolve("f"), clock = { sources.now })
        for (day in 601..606) {
            val from = evening(days[day]) - 2 * 3_600_000L
            for (sync in 0..16) {
                sources.now = from + sync * 15 * 60_000L
                repo.tick()
            }
        }
        val state = AutoState.decode(store.text)!!
        assertTrue("${days[606] - state.lastSession} days behind", state.lastSession >= days[604])
    }

    /** Not a phone, but it says whether fifty stocks over five years is near any limit. */
    @Test
    fun learningFiftyStocksStaysWellInsideAPhonesMemory() = runBlocking {
        val sources = Sources(50, length = 1_250)
        sources.stored += sources.all.keys
        val store = Store()
        val repo = learning(sources, store)
        val heap = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == MemoryType.HEAP }
        fun used() = ManagementFactory.getMemoryMXBean().also { System.gc() }.heapMemoryUsage.used shr 20
        val before = used()
        heap.forEach { it.resetPeakUsage() }
        var peakLive = 0L
        sources.onNifty = { peakLive = used() }
        val began = System.nanoTime()
        assertTrue(repo.learnSome(Long.MAX_VALUE))
        val seconds = (System.nanoTime() - began) / 1e9
        println("learning 50x1250: %.1f s, live heap %d MB above start, peak with garbage %d MB".format(seconds, peakLive - before, heap.sumOf { it.peakUsage.used } shr 20))
        assertTrue(peakLive - before < 200)
    }
}
