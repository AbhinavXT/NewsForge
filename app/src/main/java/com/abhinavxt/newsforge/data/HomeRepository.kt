package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.MarketDates
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.home.AccountSummary
import com.abhinavxt.newsforge.core.home.HomeDividends
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.home.HomeList
import com.abhinavxt.newsforge.core.home.HomeListResult
import com.abhinavxt.newsforge.core.home.HomeLists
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.emitAll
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One index of the header; [last] is null until a price has arrived. */
data class HomeIndex(val name: String, val last: Double? = null, val changePercent: Double? = null, val atMillis: Long = 0L)

/**
 * The account card. [summary] carries where its figures are from. [atMillis] is when Zerodha was
 * read, null for figures from the phone. [error] is why the last read of Zerodha, or signed out of
 * the paper trades saved on the phone, failed.
 */
data class HomeAccount(val summary: AccountSummary, val signedIn: Boolean, val atMillis: Long? = null, val error: String? = null)

/** [HomeAccount.error] when a read of Zerodha failed without saying why. */
const val ZERODHA_UNREAD = "Could not read Zerodha"

/** A stock on a list. [figure] is what ordered it, see HomeEntry; [spark] is null when no honest line can be drawn. */
data class HomeRow(val symbol: String, val last: Double?, val changePercent: Double?, val figure: Double?, val spark: Sparkline?)

/**
 * One list tab. [considered] of [universe] stocks had what it takes to be judged. [asOfMillis] is
 * the newest price among them, null when none has arrived. [failed]: something saved on the phone
 * could not be read, so what is here is from before or has parts missing; it is being tried again.
 */
data class HomeListState(
    val list: HomeList,
    val rows: List<HomeRow>,
    val considered: Int,
    val universe: Int,
    val tooFewPages: Boolean,
    val asOfMillis: Long?,
    val failed: Boolean = false,
    /** The stocks or their prices were asked for and did not arrive. */
    val unreachable: Boolean = false,
    /** The reader's list chosen for the page is gone; the rows are the default index's. */
    val listDeleted: Boolean = false,
)

/** A pinned stock's price; both null until one has arrived. */
data class HomePinQuote(val last: Double?, val changePercent: Double?)

/**
 * A calendar tab's read. [value] is the last one that worked, null before there is one.
 * [failed]: the newest read did not work and is being tried again.
 */
data class HomeRead<T>(val value: T? = null, val failed: Boolean = false)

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

    /** The index rows of the last read that worked. */
    val rows: StateFlow<Map<String, DeskPayload>>
    val quotes: StateFlow<Map<String, DeskPayload>>
    /** The app's own quote refresh, with its own minimum gap. */
    suspend fun refreshRows()
    /** Whether the last request behind [refreshRows] did not work. */
    fun rowsFailed(): Boolean = false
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

    /** The market's dividends as saved on the phone. */
    suspend fun heldDividends(): DividendBook? = null
    /** As [heldDividends], after the year before has been asked for if it was never read. */
    suspend fun dividends(): DividendBook? = heldDividends()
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
 * - [pinned]: the pinned stocks' prices.
 * - [list]: one list tab's rows; collect the selected tab alone.
 * - [ipos], [earnings], [economy], [dividends]: the calendar tabs; [economy] has expected dates and no figures.
 * - [refresh]: pull to refresh.
 *
 * A list with a [HomeListState.universe] of nought is still waiting for its stocks, unless it says
 * they are [HomeListState.unreachable].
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
    /** Whose stocks [priceHeld] prices: those of the account card and the shortcuts being collected. */
    private val accountWatching = AtomicInteger()
    private val pinsWatching = AtomicInteger()

    /** True while the header, the account or a list is being collected: the quote rows are kept meanwhile. */
    val visible: Boolean get() = watching.get() > 0

    private val kiteIndices = MutableStateFlow<Map<String, HomeIndex>>(emptyMap())
    private val accountError = MutableStateFlow<String?>(null)
    @Volatile private var indicesAskedAt = 0L
    @Volatile private var indicesAskedFor = emptyList<String>()
    @Volatile private var accountAskedAt = 0L
    @Volatile private var rowsAskedAt = 0L
    @Volatile private var rowsAsked = 0
    /** One asking at a time, whether a tick's or a pull's, so that two never both find a read due. */
    private val indicesTurn = Mutex()
    private val accountTurn = Mutex()
    private val rowsTurn = Mutex()
    private val heldTurn = Mutex()
    /** The last asking for the index rows left none. */
    private val rowsFailed = MutableStateFlow(false)
    /** Goes up at each pull, so that a member list that did not arrive is asked for again. */
    private val pulls = MutableStateFlow(0)
    @Volatile private var accountReadsDone = 0
    /** When a held stock's quote page was last asked, over all and for each; guarded by [heldTurn]. */
    private var heldAt: Long? = null
    private val heldAskedAt = HashMap<String, Long>()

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

    fun account(): Flow<HomeAccount> = flow {
        val prices = combine(sources.rows, sources.quotes, ::merged)
        val book = combine(sources.holdings, sources.paper.retried()) { held, paper -> held to paper }
        // The last paper trades that could be read, for this collection.
        var lastPaper = emptyList<PaperTrade>()
        emitAll(
            shown(
                work = {
                    if (sources.checkLogin()) readAccount(force = false)
                    else priceHeld()
                },
                data = combine(sources.signedIn, sources.account, book, prices, accountError) { signedIn, account, (held, paper), rows, error ->
                    if (paper != null) lastPaper = paper
                    val now = clock()
                    fun price(row: DeskPayload) = AccountSummary.price(row, now)
                    if (signedIn && account != null) {
                        val newer = AccountSummary.newer(rows, account.atMillis, ::price)
                        HomeAccount(AccountSummary.zerodha(account.holdings, account.positions + account.closed, account.free, newer, account.atMillis, now), true, account.atMillis, error)
                    } else {
                        val known = rows.mapNotNull { (s, row) -> price(row)?.let { s to it } }.toMap()
                        val problem = error.takeIf { signedIn } ?: SAVED_UNREAD.takeIf { paper == null }
                        HomeAccount(AccountSummary.phone(held, lastPaper, known), signedIn, error = problem)
                    }
                },
            ),
        )
    }.onStart { accountWatching.incrementAndGet() }.onCompletion { accountWatching.decrementAndGet() }

    /**
     * Prices of the pinned stocks, from the index rows; one outside them is asked for in the same
     * turn and at the same spacing as a held stock.
     */
    fun pinned(): Flow<Map<String, HomePinQuote>> {
        val wanted = layout.map { layout -> layout.pins.filterIsInstance<HomePin.Stock>().map { it.symbol } }.distinctUntilChanged()
        return shown(
            work = { priceHeld() },
            data = combine(wanted, combine(sources.rows, sources.quotes, ::merged)) { symbols, rows ->
                symbols.associateWith { HomePinQuote(rows[it]?.ltp, rows[it]?.changePercent) }
            },
        ).onStart { pinsWatching.incrementAndGet() }.onCompletion { pinsWatching.decrementAndGet() }
    }

    fun list(list: HomeList): Flow<HomeListState> = flow {
        // The files' and the saved pages' versions.
        val changed = combine(
            sources.sessionVersion.retried().filterNotNull(),
            if (list.fromPages) sources.pagesWritten.retried().filterNotNull() else flowOf(0),
            ::Pair,
        )
        val prices = combine(sources.rows, sources.quotes, ::merged)
        // Kept for as long as this collection: parsing saved pages or six files on every tick of a price is too much.
        var figures: Pair<Any, Map<String, Map<Formula.Fact, Double>>>? = null
        var files: Pair<Any, SessionBars>? = null
        var history: Pair<Any, History>? = null
        var good: HomeListState? = null
        // Set when a read failed: the next tick then has another go.
        val failed = AtomicBoolean()
        val again = MutableStateFlow(0)
        suspend fun sessions(symbols: Set<String>, version: Int): SessionBars {
            val key = symbols to version
            return files?.takeIf { it.first == key }?.second ?: sources.sessionBars(BARS, symbols).also { files = key to it }
        }
        suspend fun state(universe: Universe, rows: Map<String, DeskPayload>, fileVersion: Int, pageVersion: Int): HomeListState {
            val symbols = universe.symbols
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
            var linesUnread = false
            val sparks = if (names.isEmpty()) emptyMap() else try {
                val read = sessions(symbols, fileVersion)
                // Read once for the same stocks: prices move far more often than these.
                val key = listOf(names.toSet(), fileVersion, day)
                val saved = history?.takeIf { it.first == key }?.second
                    ?: History(sources.priceEvents(), sources.storedBars(names)).also { history = key to it }
                sparklines(names, rows, day, read, saved)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The rows stand without their lines.
                linesUnread = true
                emptyMap()
            }
            return HomeListState(
                list,
                result.entries.map { e ->
                    val row = rows[e.symbol]
                    HomeRow(e.symbol, row?.ltp, row?.changePercent, e.figure, sparks[e.symbol])
                },
                result.considered,
                result.universe,
                list.fromPages && result.tooFewPages,
                asOf,
                linesUnread,
                listDeleted = universe.deleted,
            )
        }
        val data = combine(universe().retried(), prices, changed, again, rowsFailed) { universe, rows, versions, _, noRows ->
            Asked(universe, rows, versions, noRows)
        }
            .conflate()
            .map { (universe, rows, versions, noRows) ->
                val unreachable = (rows.isEmpty() && noRows) || (universe?.members == true && universe.symbols.isEmpty())
                val read = try {
                    universe?.let { state(it, rows, versions.first, versions.second).copy(unreachable = unreachable) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                failed.set(read == null || read.failed)
                if (read != null) read.also { good = it }
                else good?.copy(failed = true)
                    ?: HomeListState(list, emptyList(), 0, universe?.symbols?.size ?: 0, false, null, failed = true, unreachable = unreachable)
            }
        emitAll(
            shown(
                work = {
                    if (failed.get()) again.update { it + 1 }
                    readRows()
                },
                data = data,
            ),
        )
    }

    fun ipos(): Flow<HomeRead<IpoBoardResult>> = flow {
        var good: IpoBoardResult? = null
        quietly { good = sources.cachedIpos() }
        emit(HomeRead(good))
        while (true) {
            var read = false
            // The repository holds the board for a while and keeps the last good one.
            quietly { sources.ipos()?.let { good = it }; read = true }
            emit(HomeRead(good, failed = !read))
            delay(if (read) IPO_LOOK_MS else tickMillis)
        }
    }.distinctUntilChanged()

    fun earnings(): Flow<HomeRead<List<UpcomingEvent>>> = flow {
        var good: List<UpcomingEvent>? = null
        emitAll(
            sources.events.retried().map { all ->
                if (all != null) good = all.filter { it.type == EventType.RESULTS }
                HomeRead(good, failed = all == null)
            },
        )
    }.flowOn(compute)

    fun economy(): Flow<List<UpcomingEvent>> = flow {
        while (true) {
            emit(MarketDates.upcoming(clock()).filter { it.type == EventType.ECONOMY })
            delay(IPO_LOOK_MS)
        }
    }.distinctUntilChanged().flowOn(compute)

    /** Ex-dates of held stocks; NSE is asked for nothing beyond the store's own one-time read. */
    fun dividends(): Flow<HomeRead<HomeDividends>> {
        class Book(val value: DividendBook?)
        val books = flow {
            var good: Book? = null
            quietly { good = Book(sources.heldDividends()) }
            good?.let { emit(HomeRead(it)) }
            while (true) {
                val seen = pulls.value
                var read = false
                quietly { good = Book(sources.dividends()); read = true }
                emit(HomeRead(good, failed = !read))
                withTimeoutOrNull(if (read) IPO_LOOK_MS else tickMillis) { pulls.first { it != seen } }
            }
        }
        return combine(sources.holdings, books) { holdings, book ->
            val shares = holdings.groupBy { it.symbol }.mapValues { (_, all) -> all.mapNotNull { it.quantity }.takeIf { it.isNotEmpty() }?.sum() }
            HomeRead(
                book.value?.let { HomeDividends.of(shares, it.value?.bySymbol.orEmpty(), it.value?.covered, dayOf(clock())) },
                book.failed,
            )
        }.distinctUntilChanged().flowOn(compute)
    }

    /**
     * Pull to refresh: the account now, when signed in; the indices and the quotes subject to their
     * own minimum gaps. Returns why Zerodha or the exchange's prices could not be read, or null.
     */
    suspend fun refresh(): String? {
        var signedIn = false
        var problem: String? = null
        try {
            signedIn = sources.checkLogin()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            problem = ZERODHA_UNREAD
        }
        if (signedIn) problem = readAccount(force = true)
        quietly { readIndices(layout.first().indices, force = true) }
        pulls.update { it + 1 }
        var rowsRead = false
        quietly {
            sources.refreshRows()
            rowsRead = !sources.rowsFailed()
        }
        rowsFailed.value = sources.rows.value.isEmpty()
        return problem ?: UPDATE_FAILED.takeIf { !rowsRead }
    }

    /** [name] as Zerodha last gave it, with when that was; nothing is asked for. */
    fun brokerIndex(name: String): HomeIndex? = kiteIndices.value[name]

    private suspend fun readIndices(names: List<String>, force: Boolean) = indicesTurn.withLock {
        val now = clock()
        val none = kiteIndices.value.isEmpty() && sources.headline.value.indices.isEmpty()
        // Out of market hours only for names not asked, when there is nothing, or once after the close has settled.
        val settled = MarketClock.lastCloseMillis(now) + CLOSE_READ_AFTER_MS
        val due = force || MarketClock.phase(now) == MarketPhase.OPEN || none || names != indicesAskedFor ||
            now >= settled && indicesAskedAt < settled
        if (!due || indicesAskedAt != 0L && now - indicesAskedAt < Headline.GAP_MS) return@withLock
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
            if (read.size == names.size) return@withLock
        }
        sources.refreshIndices()
    }

    private suspend fun readAccount(force: Boolean): String? {
        val seen = accountReadsDone
        return accountTurn.withLock {
            // Someone else read while this waited: that answer serves.
            if (accountReadsDone != seen) return@withLock accountError.value
            val now = clock()
            if (!force) {
                val readAt = sources.account.value?.atMillis
                val last = maxOf(accountAskedAt, readAt ?: 0L)
                if (last != 0L && now - last < ACCOUNT_GAP_MS) return@withLock accountError.value
                // With the market shut, one good read after the close is all there is to have.
                if (MarketClock.phase(now) != MarketPhase.OPEN && readAt != null && readAt >= MarketClock.lastCloseMillis(now)) {
                    return@withLock accountError.value
                }
            }
            accountAskedAt = now
            val problem = try {
                sources.readAccount()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Not the exception's own words: they could quote what Zerodha sent.
                ZERODHA_UNREAD
            }
            accountError.value = problem
            accountReadsDone++
            problem
        }
    }

    /**
     * Signed out, holdings and paper trades outside the index rows are priced one by one, as pinned
     * stocks are whether signed in or not. One quote
     * page at most every [HELD_SPACING_MS] however many ticks and collectors ask, which is never
     * more than twelve in five minutes and never a burst; a read that fails has had its turn.
     */
    private suspend fun priceHeld() {
        readRows()
        val rows = sources.rows.value
        if (rows.isEmpty()) return
        // One queue for every caller: were each to pick from its own, one could take every turn.
        val pinned = if (pinsWatching.get() == 0) emptyList() else
            layout.first().pins.filterIsInstance<HomePin.Stock>().map { it.symbol }
        val held = if (accountWatching.get() == 0 || sources.checkLogin()) emptyList() else
            sources.holdings.value.map { it.symbol } + sources.paper.first().filter { it.open && !it.pending }.map { it.symbol }
        // Shortcuts first among the never asked: they are few and at the top of the page.
        val wanted = (pinned + held).distinct().filter { it !in rows }
        heldTurn.withLock {
            val now = clock()
            if (heldAt?.let { now - it < HELD_SPACING_MS } == true) return@withLock
            val trading = MarketClock.phase(now) == MarketPhase.OPEN
            val next = wanted
                .filter { trading || it !in sources.quotes.value }
                .filter { symbol -> heldAskedAt[symbol]?.let { now - it >= HELD_GAP_MS } != false }
                // Longest unasked first.
                .minByOrNull { heldAskedAt[it] ?: 0L } ?: return@withLock
            heldAt = now
            heldAskedAt[next] = now
            sources.refreshQuotes(listOf(next))
        }
    }

    /** The app's own polling keeps the rows fresh; this only fills them when the page finds none. */
    private suspend fun readRows() = rowsTurn.withLock {
        if (sources.rows.value.isNotEmpty()) {
            rowsAsked = 0
            rowsFailed.value = false
            return@withLock
        }
        val now = clock()
        // Soon once more, since a refresh just made for others holds the first one back; then at the app's own pace.
        val gap = if (rowsAsked < 2) ROWS_RETRY_MS else PollingPolicy.intervalMillisAt(now) ?: IDLE_ROWS_GAP_MS
        if (rowsAskedAt != 0L && now - rowsAskedAt < gap) return@withLock
        rowsAskedAt = now
        rowsAsked++
        quietly { sources.refreshRows() }
        rowsFailed.value = sources.rows.value.isEmpty()
    }

    /**
     * The stocks the lists are drawn from. [members]: an index's member list was asked for, so an
     * empty one did not arrive. [deleted]: the reader's chosen list is gone.
     */
    private data class Universe(val symbols: Set<String>, val members: Boolean = false, val deleted: Boolean = false)

    private data class Asked(val universe: Universe?, val rows: Map<String, DeskPayload>, val versions: Pair<Int, Int>, val noRows: Boolean)

    private fun universe(): Flow<Universe> = layout.map { it.shownUniverse }.distinctUntilChanged().flatMapLatest { chosen ->
        when (chosen) {
            HomeUniverse.Followed -> sources.followed.map { Universe(it.toSet()) }
            is HomeUniverse.Named -> sources.named.flatMapLatest { all ->
                val list = all.firstOrNull { it.id == chosen.id }
                if (list != null) flowOf(Universe(list.symbols.toSet())) else rowStocks().map { Universe(it, deleted = true) }
            }
            is HomeUniverse.Index -> if (chosen.name == ROWS_INDEX) {
                rowStocks().map { Universe(it) }
            } else flow {
                while (true) {
                    val seen = pulls.value
                    val members = sources.members(chosen.name).toSet()
                    emit(Universe(members, members = true))
                    if (members.isNotEmpty()) break
                    withTimeoutOrNull(IDLE_ROWS_GAP_MS) { pulls.first { it != seen } }
                }
            }
            // Never: shownUniverse has replaced it.
            is HomeUniverse.Unknown -> flowOf(Universe(emptySet()))
        }
    }.distinctUntilChanged()

    /** The index's own row is among its stocks, under a name with spaces. */
    private fun rowStocks(): Flow<Set<String>> = sources.rows.map { rows -> rows.keys.filterTo(HashSet()) { ' ' !in it } }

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

    /** A source that fails gives null and is collected afresh a tick later, so that the flow lives on. */
    private fun <T> Flow<T>.retried(): Flow<T?> = map<T, T?> { it }.retryWhen { cause, _ ->
        if (cause !is Exception || cause is CancellationException) return@retryWhen false
        emit(null)
        delay(tickMillis)
        true
    }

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

    private fun lastSession(): LocalDate = MarketClock.lastSession(clock())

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
        /** The indices are read once more this long after the close, when NSE's figures are the day's last. */
        const val CLOSE_READ_AFTER_MS = 15L * 60 * 1000
        /** Between two quote pages for held stocks, and before the same stock's again. */
        const val HELD_SPACING_MS = 25_000L
        const val HELD_GAP_MS = 5L * 60 * 1000
        const val UPDATE_FAILED = "Could not update. Check the connection."
        const val SAVED_UNREAD = "Could not read what is saved on this phone"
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
    override fun rowsFailed() = app.quoteRepository.lastFetchFailed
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
    override suspend fun heldDividends() = app.dividendRepository.held()
    override suspend fun dividends() = app.dividendRepository.events()

    private companion object {
        /** [HomeRepository] spaces these itself; this is what others' reads of the same stock are held to. */
        const val HELD_GAP_MS = 5L * 60 * 1000
    }
}
