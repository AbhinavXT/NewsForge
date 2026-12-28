@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)

package com.abhinavxt.newsforge.ui.scan

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.OptionChainSummary
import com.abhinavxt.newsforge.core.scan.Backtest
import com.abhinavxt.newsforge.core.scan.MarketMovers
import com.abhinavxt.newsforge.core.scan.NewsMover
import com.abhinavxt.newsforge.core.scan.NewsMovers
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.GroupNames
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.Loading
import com.abhinavxt.newsforge.core.scan.Scan
import com.abhinavxt.newsforge.core.scan.ScanBars
import com.abhinavxt.newsforge.core.scan.ScanSide
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.AlertTiming
import com.abhinavxt.newsforge.core.scan.AlertTrouble
import com.abhinavxt.newsforge.core.scan.ScanAlerts
import com.abhinavxt.newsforge.data.AlertCoverage
import com.abhinavxt.newsforge.data.ScanAlert
import com.abhinavxt.newsforge.data.alertCoverage
import com.abhinavxt.newsforge.data.alertSymbols
import com.abhinavxt.newsforge.work.filesWanted
import com.abhinavxt.newsforge.work.pageFiles
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.ColumnChoices
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.scanTable
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.data.LoadState
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.ScanFiles
import com.abhinavxt.newsforge.data.over
import com.abhinavxt.newsforge.data.scanAlone
import com.abhinavxt.newsforge.data.scanWhenIdle
import com.abhinavxt.newsforge.data.scanSymbols
import com.abhinavxt.newsforge.core.scan.PriceLoad
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.ScanRunner
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.data.ChosenList
import com.abhinavxt.newsforge.data.NamedLists
import com.abhinavxt.newsforge.data.pageSymbols
import com.abhinavxt.newsforge.data.ScanSettings
import com.abhinavxt.newsforge.data.VolumeHistoryRepository
import com.abhinavxt.newsforge.data.ticks
import com.abhinavxt.newsforge.data.whileWatched
import com.abhinavxt.newsforge.ui.board.BoardHeadline
import com.abhinavxt.newsforge.ui.board.BoardViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch

data class ScansUiState(
    val settings: ScanSettings = ScanSettings(),
    val rules: List<ScanRule> = ScanRule.BUILT_IN,
    val selectedId: String = ScanRule.PRESETS.first().id,
    val results: ScanResults = ScanResults(),
    val backtest: Backtest? = null,
    /** Why the selected rule's track record could not be worked out. */
    val backtestProblem: String? = null,
    val movers: MarketMovers? = null,
    val newsMovers: List<NewsMover> = emptyList(),
    val headlines: Map<String, BoardHeadline> = emptyMap(),
    val followed: Set<String> = emptySet(),
    val options: OptionChainSummary? = null,
    val optionsSymbol: String = OPTION_SYMBOLS.first(),
    val optionsLoading: Boolean = false,
    val optionsFailed: Boolean = false,
    val nowMillis: Long = System.currentTimeMillis(),
    val offline: Boolean = false,
    /** What to say of the daily prices the chosen list is scanned on. */
    val prices: PriceStatus? = null,
    val liveRecords: List<com.abhinavxt.newsforge.core.scan.LiveRecord> = emptyList(),
    val loading: Loading = Loading(),
    /** The list a tapped alert opened, shown in place of the chosen one. */
    val visiting: ScanUniverse? = null,
    /** The reader's own lists. */
    val lists: List<NamedList> = emptyList(),
    /** On the selected scan's alert; null without one. */
    val alert: AlertStatus? = null,
) {
    /** The list shown; [ScanUniverse.FOLLOWED] stands for an own list, which [namedId] then names. */
    val list: ScanUniverse get() = visiting ?: if (settings.namedList != null) ScanUniverse.FOLLOWED else settings.universe
    /** The id of the own list shown, deleted or not. */
    val namedId: String? get() = if (visiting != null) null else settings.namedList?.id
    val named: NamedList? get() = lists.firstOrNull { it.id == namedId }
    /** What to say of the own list shown; null without one. */
    val namedNote: String? get() {
        val id = namedId ?: return null
        val own = lists.firstOrNull { it.id == id }
        val rest = "Digests and alerts still cover ${settings.universe.label}."
        return when {
            own == null -> "The list “${settings.namedList?.name}” has been deleted, so there is nothing to scan. Choose another list above."
            own.symbols.isEmpty() -> "“${own.name}” has no stocks yet. Add them under Tools, My lists. $rest"
            else -> "Scanning your list “${own.name}”. $rest"
        }
    }
    val selected: ScanRule? get() = rules.firstOrNull { it.id == selectedId }
    val selectedHits: List<ScanHit> get() = results.hits[selectedId].orEmpty()

    companion object {
        val OPTION_SYMBOLS = listOf("NIFTY", "BANKNIFTY", "FINNIFTY")
    }
}

/** What the switch says of [alert] on [rule]; [restMegabytes] when loading the rest waits for the reader's word. */
data class AlertStatus(val rule: ScanRule, val alert: ScanAlert, val lines: List<String>, val restMegabytes: Int? = null)

/**
 * [AlertStatus] from what [coverage] found and the [held] sessions of the files, which serve [alert] unless its
 * stocks have their own history ([ownHistory]). [loads] when the rest comes without being asked for.
 */
fun alertStatus(rule: ScanRule, alert: ScanAlert, coverage: AlertCoverage?, held: Int, ownHistory: Boolean, loads: Boolean, trouble: AlertTrouble?, skipped: List<String> = emptyList()): AlertStatus {
    val short = if (ownHistory || coverage?.let { it.judged == it.total } == true) null else PriceLoad.shortNote(held, rule.minBars)
    val rest = PriceLoad.restMegabytes(held).takeIf { short != null && it > 0 }
    val lines = listOfNotNull(
        // The page counts a stock without a date as not checked; an alert counts it as out.
        if (coverage != null && ScanAlerts.usesDates(rule)) UNDATED else coverage?.run { "$judged of $total stocks can be judged now, on the prices of ${ScanResults.date(MarketClock.closeMillis(session))}." }
            ?: "No stock can be judged yet.",
        short?.let { if (rest != null && loads) "$it The rest is loading by itself." else it },
        trouble?.takeIf { it != AlertTrouble.SESSION || ScanAlerts.timing(rule, alert.list.alertList) == AlertTiming.LIVE }
            ?.let { ScanAlerts.troubleNote(it, alert.list.label) },
        skipped.takeIf { it.isNotEmpty() }?.let {
            "The price history of ${it.joinToString(", ")} was corrected, so it could not be told whether it had already matched: it rings from the next time it enters."
        },
    )
    return AlertStatus(rule, alert, lines, rest.takeIf { !loads })
}

/** This, unless it is of another scan, of its conditions before an edit, or of another list. */
fun AlertStatus.of(settings: ScanSettings, selectedId: String): AlertStatus? = takeIf { rule.id == selectedId && (rule to alert) in settings.activeAlerts() }

/** [first] for each of [what], then its [count], which [changes] never cut short: it is made again once done. */
internal fun <K, T> counted(what: Flow<K>, first: (K) -> T, changes: (K) -> Flow<*>, count: suspend (K) -> T): Flow<T> =
    what.flatMapLatest { of ->
        changes(of).conflate().transform {
            emit(count(of))
            delay(RECOUNT_MS)
        }.onStart { emit(first(of)) }
    }

/**
 * [restMegabytes] is the size of the year's prices still to load, where mobile data waits to be asked;
 * once [restAsked] it stays while loading stands still. [canTryNow] when that wait may be cut short.
 */
data class PriceStatus(val line: String, val restMegabytes: Int?, val restAsked: Boolean = false, val canTryNow: Boolean = false)

/**
 * The Scans screen: PKScreener's screeners run on the phone, beside the exchange's view
 * of the whole market and the stories behind the names.
 *
 * Joins the stores at the point of display, as the board does; nothing here writes to
 * the article store.
 */
class ScansViewModel(
    private val news: NewsRepository,
    private val quotes: QuoteRepository,
    private val volumes: VolumeHistoryRepository,
    private val candles: CandleRepository,
    private val market: MarketDataRepository,
    private val preferences: ScanPreferences,
    private val tracked: kotlinx.coroutines.flow.Flow<List<com.abhinavxt.newsforge.core.scan.TrackedSignal>> =
        kotlinx.coroutines.flow.flowOf(emptyList()),
    private val facts: com.abhinavxt.newsforge.data.FactsRepository? = null,
    private val events: suspend () -> com.abhinavxt.newsforge.data.PriceEvents? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    private val heldEvents: suspend () -> com.abhinavxt.newsforge.data.PriceEvents? = { null },
    private val offline: kotlinx.coroutines.flow.Flow<Boolean> = kotlinx.coroutines.flow.flowOf(false),
    /** Drops the records of scans whose conditions changed, on a scope that outlives this page. */
    private val finishEdits: () -> Unit = {},
    eventsArrived: kotlinx.coroutines.flow.Flow<Int> = kotlinx.coroutines.flow.flowOf(0),
    private val files: ScanFiles? = null,
    private val zerodha: () -> Boolean = { false },
    private val unmetered: () -> Boolean = { false },
    saved: SavedStateHandle = SavedStateHandle(),
    private val columns: ColumnChoices,
    private val lists: NamedLists? = null,
) : ViewModel() {

    /** Whether the table is by industry. */
    private val byIndustry = saved.getMutableStateFlow("grouped", false)
    val grouped: StateFlow<Boolean> get() = byIndustry

    fun setGrouped(grouped: Boolean) {
        byIndustry.value = grouped
    }

    private val runner = ScanRunner(news, candles, market, preferences, facts, events, clock, files)
    // Outlives the process, as the scan being edited does.
    private val selected = chosenScan(saved)
    /** The id of the chosen scan. */
    val selectedRule: kotlinx.coroutines.flow.StateFlow<String> get() = selected
    private val options = MutableStateFlow<OptionChainSummary?>(null)
    private val optionsSymbol = MutableStateFlow(ScansUiState.OPTION_SYMBOLS.first())
    private val optionsLoading = MutableStateFlow(false)
    private val optionsFailed = MutableStateFlow(false)

    private val followed = news.watchlist().map { it.toSet() }.distinctUntilChanged()

    /** The list of a tapped alert, until another is chosen or the page is left; the saved choice stays. */
    private val visiting = MutableStateFlow<ScanUniverse?>(null)

    /** An own list is read as the followed stocks are, stock by stock, so it goes as [ScanUniverse.FOLLOWED] with its id. */
    private val picked = combine(preferences.settings, visiting) { s, visit -> pick(s, visit) }.distinctUntilChanged()

    private val chosen = picked.map { it.first }.distinctUntilChanged()

    private val ownLists: Flow<List<NamedList>> = lists?.lists ?: flowOf(emptyList())

    private fun pick(s: ScanSettings, visit: ScanUniverse?): Pair<ScanUniverse, String?> = when {
        visit != null -> visit to null
        s.namedList != null -> ScanUniverse.FOLLOWED to s.namedList.id
        else -> s.universe to null
    }

    private suspend fun symbolsOf(universe: ScanUniverse, named: String?, followed: suspend () -> Set<String>, members: suspend (String) -> List<String>): Set<String> =
        pageSymbols(universe, named, lists?.lists?.value.orEmpty(), followed, members, files)

    /** Goes up as daily files arrive. */
    private val filesVersion = files?.sessions?.version ?: MutableStateFlow(0)

    /** Followed names plus the chosen list: an index's membership is fetched (and cached) on change. */
    private val universe = combine(picked, followed, filesVersion, ownLists) { u, f, _, own -> Triple(u, f, own) }
        .mapLatest { (of, f, _) -> Listed(of.first, symbolsOf(of.first, of.second, { f }, { runCatching { market.members(it) }.getOrDefault(emptyList()) }), of.second) }
        .distinctUntilChanged()

    private val restAsked = MutableStateFlow(false)

    /**
     * Loads NSE's daily files while the page is watched: a month on mobile data, a year on Wi-Fi or
     * when asked. A new stage is scanned as soon as it is in.
     */
    private val fileLoad = combine(chosen, restAsked) { u, rest -> u to rest }.flatMapLatest { (u, rest) ->
        // The alerts' lists too, so that one just turned on has its first month at once.
        val state = files?.sessions?.whileWatched(offline) { filesWanted(preferences.current(), zerodha(), unmetered(), u, rest) }
        (state ?: flowOf(LoadState())).map { FileLoad(u, rest, it, pageFiles(u, zerodha(), unmetered(), rest)) }
    }
        // One load, whoever watches it.
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(), replay = 1)

    /** [wanted] for the page's own list, without the alerts'. */
    private data class FileLoad(val universe: ScanUniverse, val restAsked: Boolean, val state: LoadState, val wanted: Int) {
        /** What [ScanResults.loadedSessions] takes. */
        val sessions: Int? get() = state.held.size.takeIf { wanted > 0 }
        val running: Boolean get() = state.held.size < wanted && state.hold == null
    }

    /** Asks for the rest of the year on mobile data. */
    fun loadRest() {
        restAsked.value = true
    }

    /** Cuts short the wait after a failed load. */
    fun tryLoadNow() {
        files?.sessions?.tryNow()
    }

    private val pageBars = PageBars(viewModelScope, universe, filesVersion, { files?.read(it) }, { candles.dailySeries(it) }, events, clock)
    private val series = pageBars.stocks

    /** Nothing is on its way without a network, whatever is being tried. */
    private val loading = combine(
        candles.warming, facts?.filling ?: kotlinx.coroutines.flow.flowOf(0), offline,
        // Its first word waits for the disk, which the count need not.
        fileLoad.map { it.running }.onStart { emit(false) },
    ) { prices, accounts, off, daily ->
        Loading(prices = !off && (prices > 0 || daily), accounts = !off && accounts > 0)
    }.distinctUntilChanged()

    private val preview = ScanPreview(
        viewModelScope, facts, heldEvents, ::stocksOnPhone, clock,
        // New bars or a new list of stocks, and what else the facts are read from.
        changes = combine(pageBars.drawn, facts?.changes ?: kotlinx.coroutines.flow.flowOf(0), eventsArrived) { drawn, read, events -> Triple(drawn, read, events) },
        loading = loading,
        loadedSessions = { fileLoad.replayCache.lastOrNull()?.sessions },
    )

    /** How many stocks the rule last given to [preview] would match. */
    val previewCount: StateFlow<PreviewCount> = preview.count

    /** Counts [rule] over what the phone holds; null when nothing is being edited. */
    fun preview(rule: ScanRule?) = preview.ask(rule)

    /** The sectors and industries of the stocks scanned whose company pages are on the phone. */
    suspend fun heldGroups(): GroupNames {
        val (universe, named) = pick(preferences.current(), null)
        return facts?.groups(symbolsOf(universe, named, { news.watchlistSymbols().keys }, { preferences.members(it).first })) ?: GroupNames()
    }

    /** Never [universe], which may ask NSE for the index's members. */
    private suspend fun stocksOnPhone(): HeldStocks = pageBars.held ?: run {
        val (universe, named) = pick(preferences.current(), visiting.value)
        val symbols = symbolsOf(universe, named, { news.watchlistSymbols().keys }, { preferences.members(it).first })
        val stored = candles.dailySeries(symbols).first()
        HeldStocks(symbols, files?.read(symbols)?.over(symbols, stored, heldEvents(), clock()) ?: stored)
    }

    /**
     * With the ready-made screen the reader chose, if any: the others would each ask for every company's accounts.
     * The Nifty comparisons likewise wait to be chosen, so that opening the page asks NSE for nothing more.
     */
    private val rules = combine(preferences.settings, selected) { s, id ->
        s.custom + ScanRule.BUILT_IN + ScanRule.MOVES.filter { !it.onlyToday || it.id == id } + ScanRule.SCREENS.filter { it.id == id }
    }.distinctUntilChanged()

    /** Goes up as company pages arrive, so a scan on the accounts fills in while they do. */
    private val pages = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            // For the whole market no company page is fetched; those already on the phone are read.
            combine(pagesWanted(chosen, universe), rules) { of, all -> of.second to all }.collectLatest { (symbols, all) ->
                runCatching { facts?.fill(all, symbols) { pages.value++ } }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    private val results = series
        .scanned(rules, pages.debounce(1_000).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)) { stocks, all ->
            val found = try {
                stocks.problem?.let { ScanResults(loaded = true, problem = it) } ?: runner.evaluate(stocks.symbols, stocks.bars, all, busy = preview.counting)
            } catch (e: NotEnoughMemory) {
                ScanResults(loaded = true, problem = e.message)
            }
            val own = if (stocks.named == null) found else found.copy(ownList = ownListHeld(stocks, facts))
            Scanned(stocks.list, all, own, stocks.named)
        }
        .flowOn(Dispatchers.Default)
        // The page and the headlines read it.
        .oneForAll(viewModelScope, Scanned(null, emptyList(), ScanResults()))

    /** The selected rule's track record over everything held — recomputed only when either changes. */
    private val backtest = series
        .scanned(combine(rules, selected) { all, id -> all.firstOrNull { it.id == id } }.distinctUntilChanged(), flowOf(0)) { stocks, rule ->
            rule?.let { trackRecord(stocks, it) { scanWhenIdle(preview.counting) { currentCoroutineContext().let { context -> ScanEngine.backtest(it, stocks.bars) { context.ensureActive() } } } } }
        }
        .flowOn(Dispatchers.Default)
        .fromLast(null)

    private val newsMovers = combine(
        news.stories(),
        quotes.quotes(),
        volumes.relativeVolumes(),
    ) { stories, book, relative ->
        val ratios = HashMap<String, Double>(relative)
        for ((symbol, quote) in book) quote.relativeVolume?.let { ratios[symbol] = it }
        NewsMovers.select(
            stories = stories.map {
                NewsMovers.Story(
                    clusterId = it.article.clusterId,
                    title = it.article.title,
                    category = it.article.category,
                    publishedAt = it.article.publishedAt,
                    symbols = it.article.symbols,
                )
            },
            relativeVolumes = ratios,
            changes = book.mapValues { it.value.changePercent },
            nowMillis = clock(),
        )
    }.flowOn(Dispatchers.Default)

    private val headlines = results
        .map { r -> r.results.hits.values.flatten().map { it.symbol }.distinct().sorted() }
        .distinctUntilChanged()
        .flatMapLatest { symbols ->
            // Older phones take under a thousand names in one query.
            if (symbols.isEmpty()) kotlinx.coroutines.flow.flowOf(emptyList()) else news.stories(symbols.take(MAX_HEADLINES))
        }
        .map { BoardViewModel.newestPerSymbol(it) }

    /** How the signals the app actually announced went, rule by rule. */
    private val liveRecords = tracked.flatMapLatest { signals ->
        val symbols = signals.map { it.symbol }.toSet()
        if (symbols.isEmpty()) {
            kotlinx.coroutines.flow.flowOf(emptyMap())
        } else {
            candles.dailySeries(symbols)
        }.map { bars -> com.abhinavxt.newsforge.core.scan.SignalTracker.records(signals, bars) }
    }.flowOn(Dispatchers.Default)

    /** Worked out again when the alert, the prices, the company pages or the files change. */
    private val alertStatus = counted(
        combine(combine(preferences.settings, selected) { s, id -> s.activeAlerts().firstOrNull { it.first.id == id } }, restAsked, ::Pair).distinctUntilChanged(),
        first = { (found, _) -> found?.let { (rule, alert) -> AlertStatus(rule, alert, listOf(COUNTING)) } },
        changes = { (found, _) ->
            // Company pages come every few seconds: only a scan that reads them, or a date, is counted again for it.
            val read = facts?.changes?.takeIf { found?.first?.onlyToday == true } ?: flowOf(0)
            combine(filesVersion, candles.warming.map { it > 0 }.distinctUntilChanged(), read) { files, warming, facts -> Triple(files, warming, facts) }
        },
    ) { (found, rest) ->
        val (rule, alert) = found ?: return@counted null
        var trouble = preferences.trouble(alert)?.kind
        val coverage = try {
            val symbols = alertSymbols(alert.list, { news.watchlistSymbols().keys }, market::members, files)
            alertCoverage(rule, symbols, candles.dailySeries(symbols, finalOnly = true).first(), files, heldEvents(), facts, clock())
        } catch (e: CancellationException) {
            throw e
        } catch (_: NotEnoughMemory) {
            trouble = AlertTrouble.MEMORY
            null
        } catch (_: Exception) {
            null
        }
        alertStatus(
            rule, alert, coverage, files?.run()?.size ?: 0, ownHistory = alert.list == ScanUniverse.FOLLOWED,
            loads = rest || unmetered(), trouble = trouble,
            skipped = preferences.skipped(alert, java.time.Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()),
        )
    }.flowOn(Dispatchers.Default).onStart { emit(null) }

    val uiState: StateFlow<ScansUiState> = combine(
        combine(combine(preferences.settings, visiting, ownLists, ::Triple), rules, selected, results, backtest) { (s, visit, own), r, id, res, bt ->
            val (list, named) = pick(s, visit)
            val record = bt?.takeIf { it.list == list && it.named == named && it.rule == r.firstOrNull { rule -> rule.id == id } }
            ScansUiState(settings = s, visiting = visit, rules = r, selectedId = id, lists = own, results = res.shown(list, r, named), backtest = record?.backtest, backtestProblem = record?.problem)
        }.combine(liveRecords) { base, live -> base.copy(liveRecords = live) }
            .combine(alertStatus) { base, alert -> base.copy(alert = alert?.of(base.settings, base.selectedId)) },
        combine(quotes.movers(), newsMovers, headlines, followed) { m, n, h, f -> listOf(m, n, h, f) },
        combine(options, optionsSymbol, optionsLoading, optionsFailed) { o, sym, loading, failed ->
            listOf(o, sym, loading, failed)
        },
        combine(ticks(CLOCK_TICK_MS, clock), offline, loading) { now, off, loading -> Triple(now, off, loading) },
        fileLoad,
    ) { base, market, chain, (now, off, loading), load ->
        @Suppress("UNCHECKED_CAST")
        base.copy(
            movers = market[0] as MarketMovers?,
            newsMovers = market[1] as List<NewsMover>,
            headlines = market[2] as Map<String, BoardHeadline>,
            followed = market[3] as Set<String>,
            options = chain[0] as OptionChainSummary?,
            optionsSymbol = chain[1] as String,
            optionsLoading = chain[2] as Boolean,
            optionsFailed = chain[3] as Boolean,
            nowMillis = now,
            offline = off,
            results = base.results.copy(loadedSessions = load.sessions ?: base.results.loadedSessions, wholeMarket = load.universe == ScanUniverse.ALL),
            prices = priceStatus(load, base.selected) ?: base.results.ownList?.priceNote(base.results.universe)?.let { PriceStatus(it, null) },
            loading = loading,
        )
    }
        .catch { emit(ScansUiState()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ScansUiState())

    val choices: StateFlow<ColumnChoices.Choices> = columns.choices

    /** The selected scan's hits against the columns, worked out only while the reader has the table open. */
    private val figures: Flow<Figures?> = combine(
        columns.choices.map { it.table to it.columns }.distinctUntilChanged(),
        uiState.map {
            TableAsk(TableKey.of(it.selected, it.list, it.namedId), it.selectedHits, it.results.paged, it.results.sessionMillis)
        }.distinctUntilChanged(),
        (facts?.changes ?: flowOf(0)).onStart { emit(0) },
    ) { (on, words), ask, _ -> (ask to words).takeIf { on && ask.hits.isNotEmpty() } }
        // A run finishes and then the newest is worked out, so that a running scan cannot starve it.
        .conflate()
        .map { wanted ->
            val (ask, words) = wanted ?: return@map null
            val known = facts ?: return@map null
            try {
                Figures(ask, hitTable(ask.hits.map { it.symbol }, ask.paged, words, series.first().bars, known, heldEvents()))
            } catch (e: NotEnoughMemory) {
                Figures(ask, null, e.message)
            }
        }

    /** Those figures sorted, grouped and put into words: a new order reads nothing again. */
    val table: StateFlow<HitTable?> = combine(
        figures,
        columns.choices.map { it.sort to it.ascending }.distinctUntilChanged(),
        byIndustry,
        followed.onStart { emit(emptySet()) },
    ) { found, (sort, ascending), grouped, followed ->
        found?.let { (ask, table, problem) ->
            HitTable(ask.key, table?.let { TableView.of(it, sort, ascending, grouped, ask.hits, ask.session, followed) }, problem)
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setTable(table: Boolean) {
        columns.setTable(table)
    }

    fun setSort(by: String?, ascending: Boolean) {
        columns.setSort(by, ascending)
    }

    fun setColumns(words: List<String>) {
        columns.setColumns(words)
    }

    init {
        // Days to and since results move at India's midnight, with nothing new arriving.
        viewModelScope.launch {
            ticks(CLOCK_TICK_MS, clock).map { java.time.Instant.ofEpochMilli(it).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toLocalDate() }
                .distinctUntilChanged().drop(1).collect { pages.value++ }
        }
        // Meetings and the other figures the facts are read from, as the preview follows them.
        viewModelScope.launch { facts?.changes?.drop(1)?.collect { pages.value++ } }
        // Ask for history for names that have none yet, so a newly chosen index starts
        // filling in while the screen is open rather than only on the next sync.
        viewModelScope.launch {
            universe.collect { (list, symbols, named) ->
                // An own list's are loaded only while the page is shown: [warmListWhileShown].
                if (named == null) runCatching { candles.warm((if (list == ScanUniverse.ALL) news.watchlistSymbols().keys else symbols).toList(), max = WARM_ON_OPEN) }
            }
        }
        // The market lists come from the quote fetch; make sure one has happened.
        viewModelScope.launch {
            runCatching { quotes.refresh(news.pricedSymbols()) }
        }
    }

    /** For the screen to run while it is shown. */
    suspend fun warmListWhileShown() = warmOwnList(universe) { candles.warm(it, max = WARM_ON_OPEN) }

    private suspend fun priceStatus(load: FileLoad, rule: ScanRule?): PriceStatus? {
        val (universe, asked, state, wanted) = load
        val (_, days, hold) = state
        if (universe == ScanUniverse.FOLLOWED) return null
        val lines = ArrayList<String>()
        if (wanted > 0) lines += PriceLoad.note(days.firstOrNull(), days.size, rule?.minBars ?: 0, java.time.LocalDate.now(MarketClock.ZONE))
        hold?.let { lines += PriceLoad.holdNote(it.until, it.refused) }
        if (universe == ScanUniverse.ALL) {
            days.lastOrNull()?.let { lines += "Prices of the rest of the market are of the session of ${ScanResults.date(MarketClock.closeMillis(it))}." }
            if (files != null && !files.hasCompanyList()) lines += "The list of companies has not been read from NSE yet, so only followed stocks are scanned."
        }
        lines += "Today's live scan alerts cover followed stocks only."
        val rest = PriceLoad.restMegabytes(days.size).takeIf { days.size < PriceLoad.ALL && (wanted == PriceLoad.FIRST || asked && wanted > 0 && hold != null) }
        return PriceStatus(lines.joinToString(" "), rest, restAsked = asked, canTryNow = hold?.refused == false)
    }

    fun select(id: String) {
        // Asked for by a screen kept from before, the scan may have been deleted since.
        selected.value = preferences.current().chosen(id)
    }

    /**
     * Each part of [rule] on [symbol]'s newest bar; null when the phone has no prices for it.
     * @throws NotEnoughMemory when the stocks it is ranked among do not fit.
     */
    suspend fun explain(rule: ScanRule, symbol: String): List<com.abhinavxt.newsforge.core.scan.Formula.Reading>? {
        val key = symbol.trim().uppercase()
        val scanned = series.first().let { if (it.problem != null) throw NotEnoughMemory() else it.bars }
        // The bars the scan read, where it read any: nothing is fetched for a stock of the list.
        val bars = (scanned[key] ?: candles.dailyBars(key)).ifEmpty { if (rule.accountsOnly) facts?.pagePrices(listOf(key))?.get(key).orEmpty() else emptyList() }.ifEmpty { return null }
        // Ranks and sector figures only mean something among the stocks scanned.
        val all = ScanBars.joined(scanned, mapOf(key to bars))
        return kotlinx.coroutines.withContext(Dispatchers.Default) {
            val sources = facts?.sources(listOf(rule))
            val listed = events()?.let { it::between }
            scanAlone {
                val gaps = EventGaps.all(all, listed)
                ScanEngine.explain(rule, com.abhinavxt.newsforge.core.scan.ScanInput(bars, sources?.let { facts.of(listOf(rule), all, gaps, it) }?.get(key).orEmpty(), gaps[key]?.known?.keys.orEmpty()))
            }
        }
    }

    fun setUniverse(universe: ScanUniverse) {
        visiting.value = null
        preferences.setUniverse(universe)
    }

    fun setNamedList(list: NamedList) {
        visiting.value = null
        preferences.setNamedList(ChosenList(list.id, list.name))
    }

    /** Shows [list] in place of the chosen one, or that one again when null. */
    fun visit(list: ScanUniverse?) {
        visiting.value = list
    }

    fun setAlert(ruleId: String, list: ScanUniverse) {
        preferences.setAlert(ruleId, list)
    }

    fun removeAlert(ruleId: String) = preferences.removeAlert(ruleId)

    fun setMorningDigest(enabled: Boolean) = preferences.setMorningDigest(enabled)

    fun setPaperTrade(enabled: Boolean) = preferences.setPaperTrade(enabled)

    fun setCloseDigest(enabled: Boolean) = preferences.setCloseDigest(enabled)

    /**
     * Saves a reader's scan and selects it: ticked steps, a typed formula, or both.
     * A blank name, nothing to test, or a formula that does not parse is ignored.
     */
    fun addPipe(name: String, steps: List<Scan>, formula: String = "", bias: ScanSide = ScanSide.NEUTRAL) {
        val rule = pipe(preferences.nextCustomId(), name, steps, formula, bias) ?: return
        preferences.addCustom(rule)
        selected.value = rule.id
    }

    /**
     * As [addPipe], in place of the saved scan [id]. When what it matches changes, what was tracked
     * and announced under the old conditions is dropped.
     */
    fun updatePipe(id: String, name: String, steps: List<Scan>, formula: String = "", bias: ScanSide = ScanSide.NEUTRAL) {
        val rule = pipe(id, name, steps, formula, bias) ?: return
        if (preferences.replaceCustom(rule) == true) finishEdits()
    }

    fun renamePipe(id: String, name: String) = preferences.renameCustom(id, name)

    fun duplicatePipe(id: String): ScanRule? = preferences.duplicateCustom(id)?.also { selected.value = it.id }

    private fun pipe(id: String, name: String, steps: List<Scan>, formula: String, bias: ScanSide): ScanRule? {
        val query = if (formula.isBlank()) null else (Formula.parse(formula) as? Formula.Parsed.Ok)?.query ?: return null
        val clean = name.trim()
        if (clean.isEmpty() || (steps.isEmpty() && query == null)) return null
        return ScanRule(id, clean.take(ScanPreferences.MAX_NAME), steps.distinct(), custom = true, formula = query, bias = bias)
    }

    fun removePipe(id: String) {
        preferences.removeCustom(id)
        if (selected.value == id) selected.value = ScanRule.PRESETS.first().id
    }

    /** Puts a deleted scan back at [position] among the saved ones, and selects it. */
    fun restorePipe(rule: ScanRule, position: Int) {
        preferences.restoreCustom(rule, position)
        selected.value = rule.id
    }

    fun loadOptions(symbol: String = optionsSymbol.value) {
        if (optionsLoading.value && symbol == optionsSymbol.value) return
        optionsSymbol.value = symbol
        if (options.value?.symbol != symbol) options.value = null
        optionsLoading.value = true
        optionsFailed.value = false
        viewModelScope.launch {
            try {
                val chain = market.optionChain(symbol)
                if (optionsSymbol.value == symbol) {
                    options.value = chain
                    optionsFailed.value = chain == null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                optionsFailed.value = true
            } finally {
                optionsLoading.value = false
            }
        }
    }

    companion object {
        private const val CLOCK_TICK_MS = 60_000L
        private const val WARM_ON_OPEN = 8
        private const val MAX_HEADLINES = 900

        fun factory(
            news: NewsRepository,
            quotes: QuoteRepository,
            volumes: VolumeHistoryRepository,
            candles: CandleRepository,
            market: MarketDataRepository,
            preferences: ScanPreferences,
            tracked: kotlinx.coroutines.flow.Flow<List<com.abhinavxt.newsforge.core.scan.TrackedSignal>>,
            facts: com.abhinavxt.newsforge.data.FactsRepository,
            events: suspend () -> com.abhinavxt.newsforge.data.PriceEvents?,
            heldEvents: suspend () -> com.abhinavxt.newsforge.data.PriceEvents?,
            offline: kotlinx.coroutines.flow.Flow<Boolean>,
            finishEdits: () -> Unit,
            eventsArrived: kotlinx.coroutines.flow.Flow<Int>,
            files: ScanFiles,
            zerodha: () -> Boolean,
            unmetered: () -> Boolean,
            columns: ColumnChoices,
            lists: NamedLists,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { ScansViewModel(news, quotes, volumes, candles, market, preferences, tracked, facts, events, heldEvents = heldEvents, offline = offline, finishEdits = finishEdits, eventsArrived = eventsArrived, files = files, zerodha = zerodha, unmetered = unmetered, saved = createSavedStateHandle(), columns = columns, lists = lists) }
        }
    }
}

/** What a table is made of; [hits] is here so that new figures of the same stocks make a new one. */
private data class TableAsk(val key: TableKey, val hits: List<ScanHit>, val paged: Set<String>, val session: Long?)

private data class Figures(val ask: TableAsk, val table: ScanTable?, val problem: String? = null)

/** [view] null when it could not be worked out, and then [problem] says why. */
data class HitTable(val key: TableKey, val view: TableView?, val problem: String? = null)

/** The scan's hits against close, change and the reader's [words], from what the scan read; no server is asked. */
suspend fun hitTable(symbols: List<String>, paged: Set<String>, words: List<String>, bars: Map<String, List<Candle>>, facts: FactsRepository, events: PriceEvents?): ScanTable =
    scanTable(symbols, ScanTable.columns(ScanTable.FIXED + words), bars, facts, events, paged)

/** What the phone holds of an own list's stocks; no server is asked. */
internal suspend fun ownListHeld(stocks: HeldStocks, facts: FactsRepository?) = ScanResults.OwnList(
    prices = stocks.symbols.count { it in stocks.bars },
    pages = facts?.pages(stocks.symbols)?.size ?: 0,
)

/** The id of the chosen scan, kept in [saved]. */
internal fun chosenScan(saved: SavedStateHandle) = saved.getMutableStateFlow("selected", ScanRule.PRESETS.first().id)

private const val COUNTING = "Counting how many stocks can be judged."
private const val UNDATED = "A stock with no results date known counts as outside this scan, so it can ring once a date is announced."

/** Between two counts of an alert's stocks while something keeps arriving. */
private const val RECOUNT_MS = 2_000L
