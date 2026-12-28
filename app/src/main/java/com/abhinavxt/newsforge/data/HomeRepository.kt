package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.MarketDates
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.home.AccountSummary
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomeList
import com.abhinavxt.newsforge.core.home.HomeListResult
import com.abhinavxt.newsforge.core.home.HomeLists
import com.abhinavxt.newsforge.core.home.HomePrice
import com.abhinavxt.newsforge.core.home.HomeUniverse
import com.abhinavxt.newsforge.core.home.PriorDay
import com.abhinavxt.newsforge.core.home.SparkBars
import com.abhinavxt.newsforge.core.home.Sparkline
import com.abhinavxt.newsforge.core.kite.KiteQuote
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.rank.PollingPolicy
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

/** One index of the header; [last] is null until a price has arrived. */
data class HomeIndex(val name: String, val last: Double? = null, val changePercent: Double? = null, val atMillis: Long = 0L)

/**
 * The account card. [summary] carries where its figures are from. [atMillis] is when Zerodha was
 * read, null for figures from the phone. [error] is why the last read of Zerodha failed.
 */
data class HomeAccount(val summary: AccountSummary, val signedIn: Boolean, val atMillis: Long? = null, val error: String? = null)

/** A stock on a list. [figure] is what ordered it, see HomeEntry; [spark] is null when no honest line can be drawn. */
data class HomeRow(val symbol: String, val last: Double?, val changePercent: Double?, val figure: Double?, val spark: Sparkline?)

/**
 * One list tab. [considered] of [universe] stocks had what it takes to be judged. [asOfMillis] is
 * the newest price among them, null when none has arrived.
 */
data class HomeListState(
    val list: HomeList,
    val rows: List<HomeRow>,
    val considered: Int,
    val universe: Int,
    val tooFewPages: Boolean,
    val asOfMillis: Long?,
)

/** Everything [HomeRepository] reads, so that tests can stand in for it. None of the reads places an order. */
interface HomeSources {
    val signedIn: Flow<Boolean>
    /** Whether today's Zerodha login still holds. */
    fun checkLogin(): Boolean
    val account: StateFlow<KiteAccount?>
    /** Reads Zerodha again; what went wrong, or null. */
    suspend fun readAccount(): String?
    suspend fun kiteQuotes(keys: List<String>, into: MutableMap<String, KiteQuote>): String?

    val headline: StateFlow<Headline>
    suspend fun refreshIndices()

    /** The index rows held while the home page is visible. */
    val rows: StateFlow<Map<String, DeskPayload>>
    val quotes: StateFlow<Map<String, DeskPayload>>
    /** The app's own quote refresh, with its own minimum gap. */
    suspend fun refreshRows()
    suspend fun refreshQuotes(symbols: List<String>)

    suspend fun members(index: String): List<String>
    val followed: Flow<List<String>>
    val named: Flow<List<NamedList>>
    val holdings: StateFlow<List<Holding>>
    val paper: Flow<List<PaperTrade>>

    /** Goes up as NSE's daily files arrive. */
    val sessionVersion: Flow<Int>
    /** From the files on the phone; none is asked for. */
    suspend fun sessionBars(count: Int, symbols: Set<String>): SessionBars
    /** Stored daily bars, finished sessions only; none is asked for. */
    suspend fun storedBars(symbols: List<String>): Map<String, List<Candle>>
    /** The ex-dates as last saved; none is asked for. */
    suspend fun priceEvents(): PriceEvents?

    /** Goes up as company pages are saved. */
    val pagesWritten: Flow<Int>
    /** Figures from saved company pages only. */
    suspend fun savedFigures(rules: List<ScanRule>, symbols: Set<String>): Map<String, Map<Formula.Fact, Double>>

    fun cachedIpos(): IpoBoardResult?
    suspend fun ipos(): IpoBoardResult?
    val events: Flow<List<UpcomingEvent>>
}

/** Company figures from the pages already on the phone, up to a week old; no page or price is fetched. */
suspend fun savedFigures(facts: FactsRepository, rules: List<ScanRule>, symbols: Set<String>): Map<String, Map<Formula.Fact, Double>> {
    val sources = facts.sources(rules, heldOnly = true)
    return facts.of(
        rules, symbols.associateWith { emptyList() }, emptyMap(), sources,
        pageMaxAge = ResearchRepository.ALERT_PAGE_MAX_AGE_MS,
    )
}

/**
 * What the home page shows.
 *
 * Every flow here is cold and does its asking only while collected, so the screen must collect
 * with the lifecycle (`collectAsStateWithLifecycle`, or `stateIn(WhileSubscribed)`) and only the
 * sections and the one list tab that are shown. All work is off the main thread.
 *
 * - [layout] from [HomePreferences]; save through that.
 * - [indices]: the header, in the layout's order.
 * - [account]: the account card.
 * - [list]: one list tab's rows; collect the selected tab alone.
 * - [ipos], [earnings], [economy]: the calendar tabs; [economy] has expected dates and no figures.
 * - [refresh]: pull to refresh.
 *
 * A list with a [HomeListState.universe] of nought is still waiting for its stocks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeRepository(
    private val sources: HomeSources,
    val layout: Flow<HomeLayout>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    /** How often a collected flow looks whether anything is due. */
    private val tickMillis: Long = TICK_MS,
) {
    private val watching = AtomicInteger()

    /** True while the header, the account or a list is being collected: the quote rows are kept meanwhile. */
    val visible: Boolean get() = watching.get() > 0

    private val kiteIndices = MutableStateFlow<Map<String, HomeIndex>>(emptyMap())
    private val accountError = MutableStateFlow<String?>(null)
    @Volatile private var indicesAskedAt = 0L
    @Volatile private var indicesAskedFor = emptyList<String>()
    @Volatile private var accountAskedAt = 0L
    @Volatile private var rowsAskedAt = 0L
    @Volatile private var rowsAsked = 0

    fun indices(): Flow<List<HomeIndex>> {
        val wanted = layout.map { it.indices }.distinctUntilChanged()
        return shown(
            work = { readIndices(wanted.first(), force = false) },
            data = combine(wanted, sources.headline, kiteIndices, sources.signedIn) { names, nse, kite, signedIn ->
                names.map { name ->
                    val exchange = nse.indices.firstOrNull { it.name.equals(name, true) }
                        ?.let { HomeIndex(name, it.last, it.changePercent, nse.atMillis) }
                    val broker = kite[name].takeIf { signedIn }
                    listOfNotNull(broker, exchange).maxByOrNull { it.atMillis } ?: HomeIndex(name)
                }
            },
        )
    }

    fun account(): Flow<HomeAccount> {
        val prices = combine(sources.rows, sources.quotes, ::merged)
        val book = combine(sources.holdings, sources.paper) { held, paper -> held to paper }
        return shown(
            work = {
                if (sources.checkLogin()) readAccount(force = false) else priceHeld()
            },
            data = combine(sources.signedIn, sources.account, book, prices, accountError) { signedIn, account, (held, paper), rows, error ->
                val session = lastSession()
                fun price(row: DeskPayload) = row.ltp?.takeIf { it > 0 }
                    ?.let { HomePrice(it, row.timestampMillis?.let { at -> dayOf(at) >= session } == true) }
                if (signedIn && account != null) {
                    // Only what is newer than the account read: Zerodha's own price is better than an older quote.
                    val newer = rows.filterValues { (it.timestampMillis ?: 0L) > account.atMillis }
                        .mapNotNull { (s, row) -> price(row)?.let { s to it } }.toMap()
                    HomeAccount(AccountSummary.zerodha(account.holdings, account.positions, account.free, newer), true, account.atMillis, error)
                } else {
                    val known = rows.mapNotNull { (s, row) -> price(row)?.let { s to it } }.toMap()
                    HomeAccount(AccountSummary.phone(held, paper, known), signedIn, error = error.takeIf { signedIn })
                }
            },
        )
    }

    fun list(list: HomeList): Flow<HomeListState> {
        val universe = universe()
        // The files' and the saved pages' versions.
        val changed = combine(sources.sessionVersion, if (list.fromPages) sources.pagesWritten else flowOf(0), ::Pair)
        val prices = combine(sources.rows, sources.quotes, ::merged)
        // Kept for as long as this flow is collected: parsing saved pages or six files on every tick of a price is too much.
        var figures: Pair<Any, Map<String, Map<Formula.Fact, Double>>>? = null
        var files: Pair<Any, SessionBars>? = null
        var history: Pair<Any, History>? = null
        suspend fun sessions(symbols: Set<String>, version: Int): SessionBars {
            val key = symbols to version
            return files?.takeIf { it.first == key }?.second ?: sources.sessionBars(BARS, symbols).also { files = key to it }
        }
        return shown(
            work = { readRows() },
            data = combine(universe, prices, changed) { symbols, rows, versions -> Triple(symbols, rows, versions) }.conflate().map { (symbols, rows, versions) ->
                val (fileVersion, pageVersion) = versions
                val times = symbols.mapNotNull { s -> rows[s]?.takeIf { it.timeKnown }?.timestampMillis }
                val asOf = times.maxOrNull()
                // The trading day the rows are of, which at a weekend is not today.
                val day = asOf?.let(::dayOf) ?: lastSession()
                val result: HomeListResult = if (list.fromPages) {
                    val key = listOf(symbols, pageVersion, dayOf(clock()))
                    val own = figures?.takeIf { it.first == key }?.second
                        ?: sources.savedFigures(list.rules, symbols).also { figures = key to it }
                    HomeLists.fromPages(list, symbols, own, clock())
                } else {
                    val prior = if (list != HomeList.GAP_UP && list != HomeList.GAP_DOWN) emptyMap() else {
                        val bars = sessions(symbols, fileVersion)
                        symbols.mapNotNull { s -> PriorDay.before(bars.bars(s), day)?.let { s to it } }.toMap()
                    }
                    HomeLists.fromRows(list, symbols, rows, prior, day = day)
                }
                val names = result.entries.map { it.symbol }
                val sparks = if (names.isEmpty()) emptyMap() else {
                    val read = sessions(symbols, fileVersion)
                    // Read once for the same stocks: prices move far more often than these.
                    val key = listOf(names.toSet(), fileVersion, day)
                    val saved = history?.takeIf { it.first == key }?.second
                        ?: History(sources.priceEvents(), sources.storedBars(names)).also { history = key to it }
                    sparklines(names, rows, day, read, saved)
                }
                HomeListState(
                    list,
                    result.entries.map { e ->
                        val row = rows[e.symbol]
                        HomeRow(e.symbol, row?.ltp, row?.changePercent, e.figure, sparks[e.symbol])
                    },
                    result.considered,
                    result.universe,
                    list.fromPages && result.tooFewPages,
                    asOf,
                )
            },
        )
    }

    fun ipos(): Flow<IpoBoardResult?> = flow {
        emit(sources.cachedIpos())
        while (true) {
            // The repository holds the board for a while and keeps the last good one.
            emit(sources.ipos())
            delay(IPO_LOOK_MS)
        }
    }.distinctUntilChanged()

    fun earnings(): Flow<List<UpcomingEvent>> = sources.events.map { all -> all.filter { it.type == EventType.RESULTS } }.flowOn(compute)

    fun economy(): Flow<List<UpcomingEvent>> = flow {
        while (true) {
            emit(MarketDates.upcoming(clock()).filter { it.type == EventType.ECONOMY })
            delay(IPO_LOOK_MS)
        }
    }.distinctUntilChanged().flowOn(compute)

    /**
     * Pull to refresh: the account now, when signed in; the indices and the quotes subject to their
     * own minimum gaps. Returns why Zerodha could not be read, or null.
     */
    suspend fun refresh(): String? {
        val problem = if (sources.checkLogin()) readAccount(force = true) else null
        quietly { readIndices(layout.first().indices, force = true) }
        quietly { sources.refreshRows() }
        return problem
    }

    private suspend fun readIndices(names: List<String>, force: Boolean) {
        val now = clock()
        val none = kiteIndices.value.isEmpty() && sources.headline.value.indices.isEmpty()
        // Out of market hours only what has not been asked since the close, for these names, or not at all.
        val due = force || MarketClock.phase(now) == MarketPhase.OPEN || none || names != indicesAskedFor ||
            indicesAskedAt < MarketClock.lastCloseMillis(now)
        if (!due || indicesAskedAt != 0L && now - indicesAskedAt < Headline.GAP_MS) return
        indicesAskedAt = now
        indicesAskedFor = names
        if (sources.checkLogin()) {
            val answered = HashMap<String, KiteQuote>()
            sources.kiteQuotes(names.map { "NSE:$it" }, answered)
            val read = names.mapNotNull { name ->
                val q = answered["NSE:$name"] ?: return@mapNotNull null
                val change = q.previousClose?.takeIf { it > 0 }?.let { (q.last - it) / it * 100 }
                name to HomeIndex(name, q.last, change, clock())
            }
            kiteIndices.update { it + read }
            if (read.size == names.size) return
        }
        sources.refreshIndices()
    }

    private suspend fun readAccount(force: Boolean): String? {
        val now = clock()
        if (!force) {
            val last = maxOf(accountAskedAt, sources.account.value?.atMillis ?: 0L)
            if (last != 0L && now - last < ACCOUNT_GAP_MS) return accountError.value
            if (MarketClock.phase(now) == MarketPhase.WEEKEND && sources.account.value != null) return accountError.value
        }
        accountAskedAt = now
        return sources.readAccount().also { accountError.value = it }
    }

    /** Signed out, holdings and paper trades outside the index rows are priced one by one. */
    private suspend fun priceHeld() {
        readRows()
        val rows = sources.rows.value
        if (rows.isEmpty()) return
        val wanted = (sources.holdings.value.map { it.symbol } + sources.paper.first().filter { it.open && !it.pending }.map { it.symbol })
            .distinct().filter { it !in rows }
        val unpriced = wanted.filter { it !in sources.quotes.value }
        val due = if (MarketClock.phase(clock()) == MarketPhase.OPEN) wanted else unpriced
        if (due.isNotEmpty()) sources.refreshQuotes(due)
    }

    /** The app's own polling keeps the rows fresh; this only fills them when the page finds none. */
    private suspend fun readRows() {
        if (sources.rows.value.isNotEmpty()) {
            rowsAsked = 0
            return
        }
        val now = clock()
        // Soon once more, since a refresh just made for others holds the first one back; then at the app's own pace.
        val gap = if (rowsAsked < 2) ROWS_RETRY_MS else PollingPolicy.intervalMillisAt(now) ?: IDLE_ROWS_GAP_MS
        if (rowsAskedAt != 0L && now - rowsAskedAt < gap) return
        rowsAskedAt = now
        rowsAsked++
        sources.refreshRows()
    }

    private fun universe(): Flow<Set<String>> = layout.map { it.shownUniverse }.distinctUntilChanged().flatMapLatest { chosen ->
        when (chosen) {
            HomeUniverse.Followed -> sources.followed.map { it.toSet() }
            is HomeUniverse.Named -> sources.named.map { all -> all.firstOrNull { it.id == chosen.id }?.symbols.orEmpty().toSet() }
            is HomeUniverse.Index -> if (chosen.name == ROWS_INDEX) {
                // The index's own row is among its stocks, under a name with spaces.
                sources.rows.map { rows -> rows.keys.filterTo(HashSet()) { ' ' !in it } }
            } else flow {
                while (true) {
                    val members = sources.members(chosen.name).toSet()
                    emit(members)
                    if (members.isNotEmpty()) break
                    delay(IDLE_ROWS_GAP_MS)
                }
            }
            // Never: shownUniverse has replaced it.
            is HomeUniverse.Unknown -> flowOf(emptySet())
        }
    }.distinctUntilChanged()

    private class History(val events: PriceEvents?, val stored: Map<String, List<Candle>>)

    private fun sparklines(
        names: List<String>,
        rows: Map<String, DeskPayload>,
        day: LocalDate,
        sessions: SessionBars,
        history: History,
    ): Map<String, Sparkline> {
        fun usable(symbol: String, bars: List<Candle>, asTraded: Boolean) =
            SparkBars.of(bars, asTraded, rows[symbol], day) { from, to -> history.events?.between(symbol, from, to) }
        return names.mapNotNull { symbol ->
            val files = usable(symbol, sessions.bars(symbol), asTraded = true)
            val other = history.stored[symbol]?.let { usable(symbol, it, asTraded = false) }
            // A short run of files gives way to a longer stored history.
            val bars = listOfNotNull(files, other).maxByOrNull { it.size } ?: return@mapNotNull null
            Sparkline.of(bars, rows[symbol]?.ltp, day)?.let { symbol to it }
        }.toMap()
    }

    /** The index rows, with any newer price of the same stock laid over them; the year's range and volume stay. */
    private fun merged(rows: Map<String, DeskPayload>, quotes: Map<String, DeskPayload>): Map<String, DeskPayload> {
        val out = HashMap(rows)
        for ((symbol, quote) in quotes) {
            val row = out[symbol]
            out[symbol] = when {
                row == null -> quote
                (quote.timestampMillis ?: 0L) <= (row.timestampMillis ?: 0L) -> row
                else -> row.copy(
                    ltp = quote.ltp ?: row.ltp,
                    previousClose = quote.previousClose ?: row.previousClose,
                    dayOpen = quote.dayOpen ?: row.dayOpen,
                    dayHigh = quote.dayHigh ?: row.dayHigh,
                    dayLow = quote.dayLow ?: row.dayLow,
                    volume = quote.volume ?: row.volume,
                    timestampMillis = quote.timestampMillis,
                    timeKnown = quote.timeKnown,
                )
            }
        }
        return out
    }

    /** [data], with [work] run every tick beside it, both only while collected. */
    private fun <T> shown(work: suspend () -> Unit, data: Flow<T>): Flow<T> = channelFlow {
        launch {
            while (true) {
                quietly { work() }
                delay(tickMillis)
            }
        }
        data.collect { send(it) }
    }
        .onStart { watching.incrementAndGet() }
        .onCompletion { watching.decrementAndGet() }
        .distinctUntilChanged()
        .buffer(kotlinx.coroutines.channels.Channel.CONFLATED)
        .flowOn(compute)

    /** A failed read leaves what was shown; nothing is logged, as a message could name a holding. */
    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    /** The session that is trading, or that last traded. */
    private fun lastSession(): LocalDate {
        val now = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE)
        var day = now.toLocalDate()
        if (now.toLocalTime() < MarketClock.OPEN_TIME) day = day.minusDays(1)
        while (!MarketClock.isTradingDay(day)) day = day.minusDays(1)
        return day
    }

    private companion object {
        /** The index whose rows the app polls, so that its stocks need no member list. */
        const val ROWS_INDEX = "NIFTY 500"
        const val TICK_MS = 30_000L
        const val ACCOUNT_GAP_MS = 5L * 60 * 1000
        const val IDLE_ROWS_GAP_MS = 5L * 60 * 1000
        const val ROWS_RETRY_MS = 60_000L
        const val IPO_LOOK_MS = 15L * 60 * 1000
        /** Five closes to draw, and one more in case the newest is of the day itself. */
        const val BARS = 6
    }
}

/** [HomeSources] over the app's repositories, each taken only when first used. */
class LiveHomeSources(private val app: AppContainer) : HomeSources {
    override val signedIn: Flow<Boolean> get() = app.kiteRepository.loggedIn
    override fun checkLogin() = app.kiteRepository.checkLogin()
    override val account get() = app.kiteRepository.account
    override suspend fun readAccount() = app.kiteRepository.readAccount()
    override suspend fun kiteQuotes(keys: List<String>, into: MutableMap<String, KiteQuote>) = app.kiteRepository.quotes(keys, into)
    override val headline get() = app.marketDataRepository.headline
    override suspend fun refreshIndices() = app.marketDataRepository.refreshIndices()
    override val rows get() = app.quoteRepository.rows()
    override val quotes get() = app.quoteRepository.quotes()
    override suspend fun refreshRows() = app.quoteRepository.refresh(app.repository.pricedSymbols())
    override suspend fun refreshQuotes(symbols: List<String>) = app.quoteRepository.refreshLive(symbols, minGapMillis = HELD_GAP_MS)
    override suspend fun members(index: String) = app.marketDataRepository.members(index)
    override val followed get() = app.repository.watchlist()
    override val named get() = app.namedLists.lists
    override val holdings get() = app.holdingsRepository.holdings
    override val paper get() = app.paperRepository.book.map { it.second }
    override val sessionVersion get() = app.sessionFileRepository.version
    override suspend fun sessionBars(count: Int, symbols: Set<String>) = app.sessionFileRepository.bars(count, symbols)
    override suspend fun storedBars(symbols: List<String>) = app.candleRepository.dailySeries(symbols, finalOnly = true).first()
    override suspend fun priceEvents() = app.priceEventRepository.held()
    override val pagesWritten get() = app.researchRepository.written
    override suspend fun savedFigures(rules: List<ScanRule>, symbols: Set<String>) = savedFigures(app.factsRepository, rules, symbols)
    override fun cachedIpos() = app.ipoRepository.cachedBoard()
    override suspend fun ipos() = app.ipoRepository.board()
    override val events get() = app.repository.upcomingEvents()

    private companion object {
        const val HELD_GAP_MS = 5L * 60 * 1000
    }
}
