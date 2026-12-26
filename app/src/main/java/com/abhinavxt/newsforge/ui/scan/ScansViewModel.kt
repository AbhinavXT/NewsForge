@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)

package com.abhinavxt.newsforge.ui.scan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.quote.OptionChainSummary
import com.abhinavxt.newsforge.core.scan.Backtest
import com.abhinavxt.newsforge.core.scan.MarketMovers
import com.abhinavxt.newsforge.core.scan.NewsMover
import com.abhinavxt.newsforge.core.scan.NewsMovers
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.Loading
import com.abhinavxt.newsforge.core.scan.Scan
import com.abhinavxt.newsforge.core.scan.ScanSide
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.ScanRunner
import com.abhinavxt.newsforge.data.ScanSettings
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.VolumeHistoryRepository
import com.abhinavxt.newsforge.data.ticks
import com.abhinavxt.newsforge.ui.board.BoardHeadline
import com.abhinavxt.newsforge.ui.board.BoardViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ScansUiState(
    val settings: ScanSettings = ScanSettings(),
    val rules: List<ScanRule> = ScanRule.BUILT_IN,
    val selectedId: String = ScanRule.PRESETS.first().id,
    val results: ScanResults = ScanResults(),
    val backtest: Backtest? = null,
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
    val liveRecords: List<com.abhinavxt.newsforge.core.scan.LiveRecord> = emptyList(),
    val loading: Loading = Loading(),
) {
    val selected: ScanRule? get() = rules.firstOrNull { it.id == selectedId }
    val selectedHits: List<ScanHit> get() = results.hits[selectedId].orEmpty()

    companion object {
        val OPTION_SYMBOLS = listOf("NIFTY", "BANKNIFTY", "FINNIFTY")
    }
}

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
    events: suspend () -> com.abhinavxt.newsforge.data.PriceEvents? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    heldEvents: suspend () -> com.abhinavxt.newsforge.data.PriceEvents? = { null },
    offline: kotlinx.coroutines.flow.Flow<Boolean> = kotlinx.coroutines.flow.flowOf(false),
    /** Drops the records of scans whose conditions changed, on a scope that outlives this page. */
    private val finishEdits: () -> Unit = {},
    eventsArrived: kotlinx.coroutines.flow.Flow<Int> = kotlinx.coroutines.flow.flowOf(0),
) : ViewModel() {

    private val runner = ScanRunner(news, candles, market, preferences, facts, events, clock)
    private val selected = MutableStateFlow(ScanRule.PRESETS.first().id)
    private val options = MutableStateFlow<OptionChainSummary?>(null)
    private val optionsSymbol = MutableStateFlow(ScansUiState.OPTION_SYMBOLS.first())
    private val optionsLoading = MutableStateFlow(false)
    private val optionsFailed = MutableStateFlow(false)

    private val followed = news.watchlist().map { it.toSet() }.distinctUntilChanged()

    /** Followed names plus the chosen index, the membership fetched (and cached) on change. */
    private val universe = combine(preferences.settings.map { it.universe }.distinctUntilChanged(), followed) { u, f -> u to f }
        .mapLatest { (u, f) -> f + (u.index?.let { runCatching { market.members(it) }.getOrDefault(emptyList()) }.orEmpty()) }
        .distinctUntilChanged()

    /** The bars the page last drew from, for the preview to count over. */
    private val heldStocks = MutableStateFlow<HeldStocks?>(null)

    private val series = universe.flatMapLatest { symbols ->
        candles.dailySeries(symbols).map { symbols to it }
    }
        .debounce(300)
        .onEach { (symbols, bars) -> heldStocks.value = HeldStocks(symbols, bars) }

    /** Nothing is on its way without a network, whatever is being tried. */
    private val loading = combine(candles.warming, facts?.filling ?: kotlinx.coroutines.flow.flowOf(0), offline) { prices, accounts, off ->
        Loading(prices = !off && prices > 0, accounts = !off && accounts > 0)
    }.distinctUntilChanged()

    private val preview = ScanPreview(
        viewModelScope, facts, heldEvents, ::stocksOnPhone, clock,
        // New bars or a new list of stocks, and what else the facts are read from.
        changes = combine(heldStocks, facts?.changes ?: kotlinx.coroutines.flow.flowOf(0), eventsArrived) { held, read, events -> Triple(held, read, events) },
        loading = loading,
    )

    /** How many stocks the rule last given to [preview] would match. */
    val previewCount: StateFlow<PreviewCount> = preview.count

    /** Counts [rule] over what the phone holds; null when nothing is being edited. */
    fun preview(rule: ScanRule?) = preview.ask(rule)

    /** Never [universe], which may ask NSE for the index's members. */
    private suspend fun stocksOnPhone(): HeldStocks = heldStocks.value ?: run {
        val index = preferences.current().universe.index
        val symbols = news.watchlistSymbols().keys + index?.let { preferences.members(it).first }.orEmpty()
        HeldStocks(symbols, candles.dailySeries(symbols).first())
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
            combine(universe, rules) { symbols, all -> symbols to all }.collectLatest { (symbols, all) ->
                runCatching { facts?.fill(all, symbols) { pages.value++ } }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    private val results = combine(series, rules, pages.debounce(1_000)) { (symbols, bars), all, _ ->
        runner.evaluate(symbols, bars, all)
    }.flowOn(Dispatchers.Default)

    /** The selected rule's track record over everything held — recomputed only when either changes. */
    private val backtest = combine(series.map { it.second }, rules, selected) { bars, all, id ->
        Triple(bars, all.firstOrNull { it.id == id }, id)
    }
        .mapLatest { (bars, rule, _) -> rule?.let { ScanEngine.backtest(it, bars) } }
        .flowOn(Dispatchers.Default)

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
        .map { r -> r.hits.values.flatten().map { it.symbol }.distinct().sorted() }
        .distinctUntilChanged()
        .flatMapLatest { symbols ->
            if (symbols.isEmpty()) kotlinx.coroutines.flow.flowOf(emptyList()) else news.stories(symbols)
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

    val uiState: StateFlow<ScansUiState> = combine(
        combine(preferences.settings, rules, selected, results, backtest) { s, r, id, res, bt ->
            ScansUiState(settings = s, rules = r, selectedId = id, results = res, backtest = bt)
        }.combine(liveRecords) { base, live -> base.copy(liveRecords = live) },
        combine(quotes.movers(), newsMovers, headlines, followed) { m, n, h, f -> listOf(m, n, h, f) },
        combine(options, optionsSymbol, optionsLoading, optionsFailed) { o, sym, loading, failed ->
            listOf(o, sym, loading, failed)
        },
        combine(ticks(CLOCK_TICK_MS, clock), offline, loading) { now, off, loading -> Triple(now, off, loading) },
    ) { base, market, chain, (now, off, loading) ->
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
            loading = loading,
        )
    }
        .catch { emit(ScansUiState()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ScansUiState())

    init {
        // Ask for history for names that have none yet, so a newly chosen index starts
        // filling in while the screen is open rather than only on the next sync.
        viewModelScope.launch {
            universe.collect { symbols ->
                runCatching { candles.warm(symbols.toList(), max = WARM_ON_OPEN) }
            }
        }
        // The market lists come from the quote fetch; make sure one has happened.
        viewModelScope.launch {
            runCatching { quotes.refresh(news.pricedSymbols()) }
        }
    }

    fun select(id: String) {
        selected.value = id
    }

    /** Each part of [rule] on [symbol]'s newest bar; null when the phone has no prices for it. */
    suspend fun explain(rule: ScanRule, symbol: String): List<com.abhinavxt.newsforge.core.scan.Formula.Reading>? {
        val key = symbol.trim().uppercase()
        val bars = candles.dailyBars(key).ifEmpty { if (rule.accountsOnly) facts?.pagePrices(listOf(key))?.get(key).orEmpty() else emptyList() }.ifEmpty { return null }
        // Ranks and sector figures only mean something among the stocks scanned.
        val all = series.first().second + (key to bars)
        return kotlinx.coroutines.withContext(Dispatchers.Default) {
            val gaps = runner.gaps(all)
            ScanEngine.explain(rule, com.abhinavxt.newsforge.core.scan.ScanInput(bars, facts?.of(listOf(rule), all, gaps)?.get(key).orEmpty(), gaps[key]?.known?.keys.orEmpty()))
        }
    }

    fun setUniverse(universe: ScanUniverse) = preferences.setUniverse(universe)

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
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { ScansViewModel(news, quotes, volumes, candles, market, preferences, tracked, facts, events, heldEvents = heldEvents, offline = offline, finishEdits = finishEdits, eventsArrived = eventsArrived) }
        }
    }
}

