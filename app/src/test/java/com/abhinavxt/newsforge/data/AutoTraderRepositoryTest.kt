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
import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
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
import java.time.format.DateTimeFormatter
import java.util.Locale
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
        var all = (1..stocks).associate { "S$it" to walk(it, days.take(length)) }
        var now = evening(days[length - 1])
        var listed: List<String>? = all.keys.toList()
        var onNifty: () -> Unit = {}
        var longReads = 0
        var starts = 0
        val stored = HashSet<String>()
        val notes = LinkedHashMap<String, DeskNotice>()
        override var hasHistory = false
        var online = true
        val inBe = HashSet<String>()
        override suspend fun tradeToTrade(symbols: Collection<String>) = symbols.filterTo(HashSet()) { it in inBe }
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
        /** The market's list of events; null when it is not known. */
        var events: List<PriceEvent>? = null
        override suspend fun priceEvents() = events?.let {
            val today = LocalDate.ofEpochDay(AutoRun.lastFinished(now))
            PriceEvents(today.minusYears(2), today, it)
        }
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
    fun aTradeToTradeStockBoughtDuringACatchUpIsNotSoldThatDay() {
        val sources = Sources(8)
        // Every session dips far past the stop.
        sources.all = sources.all.mapValues { (_, bars) -> bars.map { it.copy(low = it.open * 0.85) } }
        val start = trading(sources, 600)
        fun sameDay(s: AutoState) = s.trades.count { it.exit != null && !it.pending && ScanDigest.dayOf(it.openedAtMillis) == ScanDigest.dayOf(it.closedAtMillis!!) }
        assertTrue("nothing was sold the day it was bought, so this proves nothing", sameDay(daily(sources, Store(start), 630, 630)) > 0)
        sources.inBe += sources.all.keys
        val held = daily(sources, Store(start), 630, 630)
        assertTrue(held.trades.any { it.exit != null })
        assertEquals(0, sameDay(held))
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

    /**
     * S1 trades at 100 until [EX], then opens at 100 / [factor] moved by [move] per cent and stays there;
     * one paper trade holds 100 of it. The other stocks are ordinary. The market's list shows the event,
     * if there is one. A [second] factor, with no move, comes some sessions later.
     */
    private inner class Event(val factor: Double, val move: Double, val stop: Double = 1.0, val second: Pair<Int, Double>? = null) {
        val base = Sources(4).apply {
            events = listOfNotNull(EX.takeIf { factor != 1.0 }, second?.let { EX + it.first })
                .map { PriceEvent("S1", LocalDate.ofEpochDay(days[it]), PriceAction.BONUS) }
        }
        val after = 100 / factor * (1 + move / 100)
        /** What S1's bars before the event are divided by, on the phone and in a full download. */
        var stored = 1.0
        var download: Double? = 1.0
        /** As NSE's own history comes: as traded, but for the gaps wide enough to be seen. */
        var measured = false
        /** What NSE says of S1; null when it is silent. */
        var told: List<Pair<LocalDate, Double>>? =
            listOf(LocalDate.ofEpochDay(days[EX]) to factor) + listOfNotNull(second?.let { LocalDate.ofEpochDay(days[EX + it.first]) to it.second })
        val askedFrom = ArrayList<Long>()
        var downloads = 0
        private val template = AutoState.decode(trading(base, EX - 2))!!
        val store = Store(
            template.copy(
                picks = emptyList(), closes = mapOf("S1" to listOf(days[EX - 2] to 100.0)),
                trades = listOf(PaperTrade(1, "S1", true, 100, 100.0, stop, null, evening(days[EX - 5]), firstStop = stop)),
            ).encode(),
        )

        val sources = object : AutoSources by base {
            override suspend fun bars(symbols: Collection<String>) = base.bars(symbols).mapValues { (symbol, bars) ->
                if (symbol != "S1") bars else bars.map { c ->
                    val day = ScanDigest.dayOf(c.openTimeMillis)
                    val p = if (day < days[EX]) 100 / stored else after / (second?.takeIf { day >= days[EX + it.first] }?.second ?: 1.0)
                    c.copy(open = p, high = p * 1.001, low = p * 0.999, close = p)
                }.let { if (measured) CorporateActions.adjust(it) else it }
            }
            override suspend fun topUp(symbol: String, full: Boolean): Long? {
                if (symbol != "S1" || !full) return null
                downloads++
                stored = download ?: return null
                return base.bars(listOf(symbol)).getValue(symbol).last().openTimeMillis
            }
            override suspend fun shareFactors(symbol: String, from: LocalDate): List<Pair<LocalDate, Double>>? {
                askedFrom += from.toEpochDay()
                return told
            }
        }

        /** One evening, from what is saved and nothing else, as after a restart. */
        fun evening(session: Int): AutoState = runBlocking {
            base.now = evening(days[session])
            AutoTraderRepository(store, sources, folder.root.resolve("event"), clock = { base.now }).tick()
            AutoState.decode(store.text)!!
        }

        /** The trade after two ordinary evenings, the event's and two more, checked against [shares] on each from the event on. */
        fun shares(shares: Int): PaperTrade {
            evening(EX - 1)
            var t: PaperTrade? = null
            for (session in EX..EX + 2) {
                val s = evening(session)
                assertEquals(days[session], s.lastSession)
                t = s.trades.single()
                assertEquals("session $session", shares, t.quantity)
                // What it cost is unchanged, but for the fraction of a share that went back to cash.
                assertEquals(100 / factor, t.entry, 1e-6)
                if (t.open) assertEquals(after, s.closes.getValue("S1").last().second, 1e-9)
                assertTrue("the money adds up", s.realised == (t.realised ?: 0.0))
            }
            return t!!
        }
    }

    @Test
    fun aBonusWithARealFallGivesTheRightSharesFromEitherKindOfBars() {
        for ((factor, move, shares) in listOf(Triple(1.25, -12.0, 125), Triple(1.1, -8.5, 110), Triple(2.0, -12.0, 200))) {
            for (adjusted in listOf(false, true)) {
                val e = Event(factor, move)
                e.evening(EX - 1)
                if (adjusted) { e.stored = factor; e.download = factor }
                assertTrue(e.shares(shares).open)
                assertEquals("one whole history for one new factor", 1, e.downloads)
            }
        }
    }

    @Test
    fun aSplitAdjustedByTheOvernightGapItselfStillGivesTheRightShares() {
        for (move in listOf(-12.0, -1.0, 3.0)) {
            val e = Event(2.0, move)
            e.evening(EX - 1)
            e.stored = 100 / e.after
            e.download = e.stored
            assertTrue("moved $move", e.shares(200).open)
        }
    }

    @Test
    fun aSmallBonusOnADayTheStockRoseIsStillSeen() {
        for (stored in listOf(1.0, 1.1)) {
            val e = Event(1.1, 2.0, stop = 92.0)
            e.evening(EX - 1)
            e.stored = stored
            e.download = stored
            assertTrue(e.shares(110).open)
        }
    }

    @Test
    fun aOneForOneBonusDoesNotHitTheStop() {
        for (stored in listOf(1.0, 2.0)) {
            val e = Event(2.0, 0.0, stop = 92.0)
            e.evening(EX - 1)
            e.stored = stored
            e.download = stored
            val t = e.shares(200)
            assertTrue(t.open)
            assertEquals(46.0, t.stop!!, 1e-9)
        }
    }

    @Test
    fun aRealFallStillHitsTheStopWithAndWithoutABonus() {
        val plain = Event(1.0, -12.0, stop = 92.0).apply { told = emptyList() }
        val sold = plain.shares(100)
        assertEquals("Stop", sold.exitReason)
        assertEquals(88.0, sold.exit!!, 0.1)
        val bonus = Event(1.25, -12.0, stop = 92.0)
        bonus.evening(EX - 1)
        bonus.stored = 1.25
        bonus.download = 1.25
        val t = bonus.shares(125)
        assertEquals("Stop", t.exitReason)
        assertEquals(70.4, t.exit!!, 0.1)
    }

    @Test
    fun threeSilentSessionsSellNothingAndTheAnswerThenGivesTheRightShares() {
        for (adjusted in listOf(false, true)) {
            val e = Event(1.25, -5.5, stop = 92.0)
            val answer = e.told
            e.told = null
            e.evening(EX - 1)
            if (adjusted) { e.stored = 1.25; e.download = 1.25 }
            for (session in EX..EX + 2) {
                val s = e.evening(session)
                val t = s.trades.single()
                assertTrue("session $session", t.open)
                assertEquals(100, t.quantity)
                assertEquals(100.0, s.closes.getValue("S1").last().second, 0.0)
            }
            assertEquals("the others go on after two more sessions", days[EX + 2], AutoState.decode(e.store.text)!!.lastSession)
            e.told = answer
            val s = e.evening(EX + 3)
            assertEquals("asked from the last session it remembers", days[EX - 1], e.askedFrom.last())
            assertEquals(days[EX + 3], s.lastSession)
            assertTrue(s.trades.single().open)
            assertEquals(125, s.trades.single().quantity)
            assertEquals(125, e.evening(EX + 4).trades.single().quantity)
        }
    }

    @Test
    fun aHistoryAdjustedTheMorningOfTheBonusIsNotAdjustedAgainThatEvening() {
        val e = Event(1.25, -12.0)
        // Nothing ran on the evening before; the broker's bars came adjusted before the bonus's own session.
        e.stored = 1.25
        e.download = 1.25
        assertEquals(125, e.evening(EX - 1).trades.single().quantity)
        assertEquals(125, e.evening(EX).trades.single().quantity)
        assertEquals(125, e.evening(EX + 1).trades.single().quantity)
    }

    @Test
    fun aBonusMetWhileCatchingUpAfterDaysOfflineGivesTheRightShares() {
        for (stored in listOf(1.0, 1.25)) {
            val e = Event(1.25, -12.0)
            e.stored = stored
            e.download = stored
            assertEquals(125, e.evening(EX + 2).trades.single().quantity)
            assertEquals(125, e.evening(EX + 3).trades.single().quantity)
        }
    }

    @Test
    fun barsOnNeitherScaleAreWithheldAndTheHistoryIsAskedForAgain() {
        val e = Event(1.25, -12.0, stop = 92.0)
        e.download = 1.1
        e.evening(EX - 1)
        for (session in EX..EX + 2) assertEquals(100, e.evening(session).trades.single { it.open }.quantity)
        e.download = 1.0
        assertEquals(125, e.evening(EX + 3).trades.single().quantity)
    }

    @Test
    fun aHistoryThatDoesNotDownloadIsNotGuessedAt() {
        val e = Event(1.25, -12.0, stop = 92.0)
        e.download = null
        e.evening(EX - 1)
        for (session in EX..EX + 2) assertEquals(100, e.evening(session).trades.single { it.open }.quantity)
        assertTrue(e.downloads > 0)
    }

    @Test
    fun aListedBonusNseNeverSizesIsNeitherSoldNorHoldsUpTheOthers() {
        val e = Event(1.25, 0.0, stop = 92.0)
        val answer = e.told
        e.told = null
        for (session in EX - 1..EX + 42) {
            val s = e.evening(session)
            assertTrue("session $session", s.trades.single().open)
            assertEquals(100, s.trades.single().quantity)
            assertEquals(days[if (session in EX..EX + 1) EX - 1 else session], s.lastSession)
        }
        assertEquals(1, AutoState.decode(e.store.text)!!.log.count { "no ratio" in it.second })
        e.told = answer
        assertEquals(125, e.evening(EX + 43).trades.single().quantity)
    }

    @Test
    fun aSplitAndABonusOfOneSizeOnOneDayBothCount() {
        for (move in listOf(-5.0, 3.0)) {
            val e = Event(4.0, move)
            e.told = List(2) { LocalDate.ofEpochDay(days[EX]) to 2.0 }
            e.measured = true
            assertTrue(e.shares(400).open)
            assertEquals("moved $move", 1, e.downloads)
        }
    }

    @Test
    fun aFallTheListDoesNotExplainIsActedOnTheSameDayWhetherOrNotNseAnswers() {
        for (answer in listOf(null, emptyList<Pair<LocalDate, Double>>())) {
            val e = Event(1.0, -12.0, stop = 92.0).apply { told = answer }
            val t = e.shares(100)
            assertEquals("Stop", t.exitReason)
            assertEquals(87.96, t.exit!!, 0.01)
            assertEquals(evening(days[EX]) / 86_400_000, t.closedAtMillis!! / 86_400_000)
            assertEquals(listOf(days[EX - 1]), e.askedFrom)
        }
    }

    @Test
    fun aBonusTheListHasNoRowForIsStillCountedWhenNseTellsOfIt() {
        for (adjusted in listOf(false, true)) {
            val e = Event(1.1, 0.0, stop = 92.0).apply { base.events = emptyList() }
            e.evening(EX - 1)
            if (adjusted) { e.stored = 1.1; e.download = 1.1 }
            assertTrue(e.shares(110).open)
        }
    }

    @Test
    fun aListedRightsIssueOrDemergerDoesNotDelayTheStopWhileNseIsSilent() {
        for (action in listOf(PriceAction.RIGHTS, PriceAction.DEMERGER)) {
            val e = Event(1.0, -12.0, stop = 92.0).apply {
                told = null
                base.events = listOf(PriceEvent("S1", LocalDate.ofEpochDay(days[EX]), action))
            }
            val t = e.shares(100)
            assertEquals("Stop", t.exitReason)
            assertEquals(87.96, t.exit!!, 0.01)
            assertEquals(evening(days[EX]) / 86_400_000, t.closedAtMillis!! / 86_400_000)
        }
    }

    @Test
    fun aFallNobodyExplainsWaitsTwoSessionsAndIsThenSoldAtItsOwnPrice() {
        val e = Event(1.0, -12.0, stop = 92.0).apply { told = null; base.events = null }
        for (session in EX - 1..EX + 1) {
            val s = e.evening(session)
            assertTrue(s.trades.single().open)
            assertEquals(days[EX - 1], s.lastSession)
        }
        val s = e.evening(EX + 2)
        assertEquals(days[EX + 2], s.lastSession)
        assertEquals("Stop", s.trades.single().exitReason)
        assertEquals(87.96, s.trades.single().exit!!, 0.01)
    }

    @Test
    fun aPlainSplitIsWorkedThroughTheSameDayWithoutNse() {
        for (known in listOf(true, false)) for (adjusted in listOf(false, true)) {
            val e = Event(2.0, 0.0, stop = 92.0).apply { told = null; download = null }
            if (!known) e.base.events = null
            e.evening(EX - 1)
            if (adjusted) e.stored = 2.0
            assertTrue(e.shares(200).open)
        }
    }

    @Test
    fun aBonusOfPreferenceSharesGivesNoOrdinaryOnes() {
        val rows = listOf(mapOf("symbol" to "S1", "subject" to "Bonus Ncrps 4:1", "exDate" to LocalDate.ofEpochDay(days[EX]).format(DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH))))
        val e = Event(1.0, -6.0)
        e.told = Dividends.parse(rows).factors
        e.base.events = Dividends.priceEvents(rows)
        assertEquals(1, e.base.events!!.size)
        assertTrue(e.shares(100).open)
        assertTrue("NSE was asked", e.askedFrom.isNotEmpty())
    }

    @Test
    fun twoBonusesMissedWhileOfflineBothCount() {
        for (nse in listOf(false, true)) for (move in listOf(0.0, 3.0)) {
            val e = Event(1.1, move, second = 2 to 2.0)
            e.measured = nse
            e.evening(EX - 1)
            for (session in listOf(EX + 3, EX + 4)) {
                val s = e.evening(session)
                assertEquals(days[session], s.lastSession)
                assertEquals("nse $nse, session $session", 220, s.trades.single().quantity)
            }
        }
    }

    @Test
    fun aHistoryRestatedBeforeTheReasonWasToldIsNotRestatedAgain() {
        val e = Event(1.25, -12.0)
        val answer = e.told
        val list = e.base.events
        e.told = null
        e.base.events = null
        e.stored = 1.25
        e.download = 1.25
        assertEquals(125, e.evening(EX - 1).trades.single().quantity)
        e.told = answer
        e.base.events = list
        for (session in EX..EX + 2) assertEquals(125, e.evening(session).trades.single().quantity)
    }

    /** Any event that opens 5% or more down, on any kind of history, however late NSE answers. */
    @Test
    fun randomEventsAreCountedOnceAndOnlyOnce() {
        val r = Random(7)
        repeat(300) { n ->
            val factor = listOf(1.1, 1.2, 1.25, 4 / 3.0, 1.5, 2.0, 3.0, 5.0, 10.0).random(r)
            // At least 5.5% down in all, and never beyond a day's 20% price band.
            val most = minOf(18.0, (0.945 * factor - 1) * 100)
            val e = Event(factor, -18 + r.nextDouble() * (most + 18))
            val kind = r.nextInt(3)
            val early = r.nextBoolean()
            // A gap read as a split without NSE is only as exact as the gap, so silence is tried on the others.
            val silent = if (100 / e.after < CorporateActions.MIN_GAP) r.nextInt(3) else 0
            val answer = e.told
            val case = "run $n: $factor moved ${e.move}, history $kind, early $early, silent $silent"
            if (kind == 1) e.download = factor
            if (kind == 1 && early) e.stored = factor
            if (kind == 2) e.measured = true
            if (silent == 0 && r.nextBoolean()) e.base.events = null
            assertEquals(case, if (kind == 1 && early) (100 * factor + 1e-9).toInt() else 100, e.evening(EX - 1).trades.single().quantity)
            if (kind == 1) e.stored = factor
            e.told = answer.takeIf { silent == 0 }
            val from = EX + r.nextInt(3)
            for (session in from until from + silent) e.evening(session)
            e.told = answer
            for (session in from + silent..from + silent + 2) {
                val s = e.evening(session)
                assertEquals(case, days[session], s.lastSession)
                assertEquals(case, (100 * factor + 1e-9).toInt(), s.trades.single().quantity)
                assertEquals(case, 100 / factor, s.trades.single().entry, 1e-6)
            }
        }
    }

    @Test
    fun aStockWhosePricesStillShowASmallBonusIsNotBought() {
        fun bought(events: List<PriceEvent>?, factor: Double = 1.1): Boolean {
            val base = Sources(8)
            base.events = events
            val sources = object : AutoSources by base {
                override suspend fun bars(symbols: Collection<String>) = base.bars(symbols).mapValues { (_, bars) ->
                    bars.map { c -> if (ScanDigest.dayOf(c.openTimeMillis) >= days[590]) c.copy(open = c.open / factor, high = c.high / factor, low = c.low / factor, close = c.close / factor) else c }
                }
            }
            val store = Store(trading(base, 600))
            for (i in 601..630) runBlocking {
                base.now = evening(days[i])
                AutoTraderRepository(store, sources, folder.root.resolve("buy"), clock = { base.now }).tick()
            }
            return AutoState.decode(store.text)!!.trades.isNotEmpty()
        }
        fun all(action: PriceAction, at: Int = 590) = (1..8).map { PriceEvent("S$it", LocalDate.ofEpochDay(days[at]), action) }
        for (action in listOf(PriceAction.BONUS, PriceAction.SPLIT, PriceAction.RIGHTS, PriceAction.DEMERGER)) assertFalse("$action", bought(all(action)))
        assertTrue("an unknown list blocks nothing", bought(null))
        assertTrue("none listed", bought(emptyList()))
        assertTrue("more than a year ago", bought(all(PriceAction.BONUS, at = 300)))
        assertTrue("a history already adjusted", bought(all(PriceAction.BONUS), factor = 1.0))
        assertTrue("one wide enough to be adjusted by itself", bought(all(PriceAction.BONUS), factor = 2.0))
    }

    @Test
    fun pausingWithoutAskingDoesNotRunPastAFallInQuestion() = runBlocking {
        val e = Event(1.25, 0.0, stop = 92.0)
        e.evening(EX - 1)
        e.base.now = evening(days[EX + 3])
        AutoTraderRepository(e.store, e.sources, folder.root.resolve("event"), clock = { e.base.now }).setPaused(true)
        assertEquals(days[EX - 1], AutoState.decode(e.store.text)!!.lastSession)
        assertEquals(125, e.evening(EX + 3).trades.single().quantity)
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

    private companion object {
        /** The session of the bonus or split in the tests of one. */
        const val EX = 610
    }
}
