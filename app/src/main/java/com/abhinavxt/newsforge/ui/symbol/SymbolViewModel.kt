@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)

package com.abhinavxt.newsforge.ui.symbol

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.conflate
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.news.BrokerShown
import com.abhinavxt.newsforge.core.news.brokerPrice
import com.abhinavxt.newsforge.data.asVersion
import com.abhinavxt.newsforge.data.restating
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.drop
import com.abhinavxt.newsforge.core.calendar.ResultHeadlines
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.notify.CompanyAlertLevel
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.data.WebHeadlines
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.core.news.NewsList
import com.abhinavxt.newsforge.core.news.DayMove
import com.abhinavxt.newsforge.core.news.NewsFilter
import com.abhinavxt.newsforge.core.news.WhatMatters
import com.abhinavxt.newsforge.core.research.CompanySize
import com.abhinavxt.newsforge.core.research.Fundamentals
import java.time.Instant
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.LongHistory
import com.abhinavxt.newsforge.core.quote.Shortfall
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.ta.Timeframe
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.quote.EventStudy
import com.abhinavxt.newsforge.core.quote.EventStudyResult
import com.abhinavxt.newsforge.core.quote.MarketBreadth
import com.abhinavxt.newsforge.core.quote.PriceSummaries
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.PriceSummary
import com.abhinavxt.newsforge.core.quote.VolumeCurve
import com.abhinavxt.newsforge.core.quote.atClose
import com.abhinavxt.newsforge.core.ta.Indicators
import com.abhinavxt.newsforge.core.ta.PriceRange
import com.abhinavxt.newsforge.core.ta.Range
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.model.ScoredArticle
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.PriceHistoryRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.data.VolumeHistoryRepository
import com.abhinavxt.newsforge.ui.chart.ChartRange
import com.abhinavxt.newsforge.ui.feed.PriceBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import com.abhinavxt.newsforge.core.quote.Comparison
import com.abhinavxt.newsforge.core.quote.EarningsHistory
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.ResultsEvent
import com.abhinavxt.newsforge.core.quote.ResultsStory
import com.abhinavxt.newsforge.core.tag.SymbolEntry
import com.abhinavxt.newsforge.core.tag.SymbolSearch
import com.abhinavxt.newsforge.data.PriceAlertItem
import com.abhinavxt.newsforge.data.PriceAlertRepository
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

data class SymbolUiState(
    val symbol: String = "",
    val summary: TimelineSummary? = null,
    val stories: List<ScoredArticle> = emptyList(),
    val events: List<UpcomingEvent> = emptyList(),
    val tier: WatchTier? = null,
    /** Share of the portfolio, per cent, when the broker account holds this name. */
    val positionWeight: Double? = null,
    /** How loudly this company may interrupt; only offered while it is followed. */
    val alertLevel: CompanyAlertLevel = CompanyAlertLevel.DEFAULT,
    val quote: DeskPayload? = null,
    /** What the rest of the index did today, for reading [quote]'s move against. */
    val breadth: MarketBreadth? = null,
    val nowMillis: Long = 0L,
    val loaded: Boolean = false,
)

/**
 * The chart half of the screen, kept apart from [SymbolUiState].
 *
 * Two states rather than one because they change on completely different clocks. The
 * timeline moves when a sync lands; the chart moves when the range button is pressed and
 * again whenever bars arrive. Folding them
 * together would mean every arriving story recomputes two hundred RSI values, and every
 * range change redraws the story list.
 */
data class SymbolChartState(
    val range: ChartRange = ChartRange.Default,
    val candles: List<Candle> = emptyList(),
    /**
     * Every stored bar at this range's interval, oldest first; [candles] is its tail.
     * The chart computes its studies over all of it, so a 50-bar average is defined on
     * the first bar of a one-month view, and the reader can scroll back into it.
     */
    val history: List<Candle> = emptyList(),
    /**
     * [candles] without the session still running, as stored: what order blocks and the
     * comparison are read from. Daily and weekly ranges; intraday bars are all of them.
     * It starts on the same bar as [candles], so an index into it is one into them.
     */
    val closed: List<Candle> = emptyList(),
    val rsi: List<Double?> = emptyList(),
    val macd: Indicators.Macd = Indicators.Macd(emptyList(), emptyList(), emptyList()),
    val mfi: List<Double?> = emptyList(),
    /**
     * Always the 52-week figure, whatever the chart is showing.
     *
     * Computed from the daily series rather than from the bars on screen, so switching to
     * the one-day view does not quietly relabel a session's high as a year's.
     */
    val yearRange: PriceRange? = null,
    /**
     * The price, from a quote where there is one and from the newest bar where there is
     * not. Lives here rather than in [SymbolUiState] because half its inputs are candles.
     */
    val price: PriceSummary? = null,
    val storyTimes: List<Long> = emptyList(),
    /**
     * A request is out and its reply has not arrived.
     *
     * Separate from `candles.isEmpty()`, which cannot tell the difference between "the
     * bars have not arrived yet" and "there is nothing for this company" — and the screen
     * has to, because it used to announce the second the instant it opened and was
     * routinely wrong for the next ten seconds.
     */
    val awaiting: Boolean = false,
    /** Today's volume shape against a normal session; null until there is a baseline. */
    val volume: VolumeCurve? = null,
    /**
     * Quotes and samples for the cards below the chart.
     *
     * Assembled the same way the feed's is, because it is the same thing: a story about
     * this company shows the same reaction figure whichever screen it is read on. It was
     * only missing here — the cards defaulted to an empty book, so the company's own
     * timeline was the one place the price context went away.
     */
    val prices: PriceBook = PriceBook(),
    /** A second company drawn over this one, when the reader asked for one. */
    val compare: CompareLine? = null,
    /** For a weekly range: the long history is being read. */
    val longLoading: Boolean = false,
    /** For a weekly range: the whole history is being read from NSE, which is slow. */
    val longSlow: Boolean = false,
    /** For a weekly range: the longer history was not read, and can be asked for again. */
    val longFailed: Boolean = false,
    /** For a weekly range: what to say under the chart. */
    val longNotes: List<String> = emptyList(),
    /** For a weekly range: the company's own ex-dates, to mark. */
    val longEvents: List<PriceEvent> = emptyList(),
    val loaded: Boolean = false,
)

/**
 * The comparison line and the two figures it is read by.
 *
 * @param line the other company's closes, one per bar of the chart's whole history, unscaled.
 */
data class CompareLine(
    val symbol: String,
    val line: List<Double?>,
    val ownPercent: Double?,
    val otherPercent: Double?,
)

/** The quarters held for a company, and the splits and bonuses that restate the older ones. */
data class HeldResults(
    val quarters: List<com.abhinavxt.newsforge.core.research.QuarterFigures> = emptyList(),
    val events: List<com.abhinavxt.newsforge.core.portfolio.PriceEvent> = emptyList(),
)

class SymbolViewModel(
    private val repository: NewsRepository,
    private val lexicon: () -> SymbolLexicon,
    private val quoteRepository: QuoteRepository,
    private val candleRepository: CandleRepository,
    private val volumeHistoryRepository: VolumeHistoryRepository,
    private val priceHistoryRepository: PriceHistoryRepository,
    private val priceAlertRepository: PriceAlertRepository,
    private val directory: SymbolDirectory,
    private val symbol: String,
    /** The chip chosen above the news, remembered for every stock. */
    private val newsFilter: StateFlow<NewsFilter>,
    private val flags: kotlinx.coroutines.flow.Flow<com.abhinavxt.newsforge.core.market.TradeFlags> =
        flowOf(com.abhinavxt.newsforge.core.market.TradeFlags()),
    private val snapshots: kotlinx.coroutines.flow.Flow<Map<String, com.abhinavxt.newsforge.core.quote.SymbolSnapshot>> =
        flowOf(emptyMap()),
    /** The web stories held on every stock, by symbol; see [com.abhinavxt.newsforge.data.ResearchRepository.webHeadlines]. */
    webHeadlines: kotlinx.coroutines.flow.Flow<Map<String, WebHeadlines>> = flowOf(emptyMap()),
    /** Searches the web for stories about broker targets; the answer arrives in [webHeadlines]. */
    private val searchTargets: suspend () -> Unit = {},
    /** As [listEvents], but not waited for long: the scans need it so that a bonus is not read as a fall. */
    private val events: suspend () -> PriceEvents? = { null },
    private val results: com.abhinavxt.newsforge.data.ResultsRepository? = null,
    /** The ex-dates already held; never asks for them. */
    private val heldEvents: suspend () -> PriceEvents? = { null },
    /** The market's bonus, split and similar ex-dates; null while not known. */
    private val listEvents: suspend () -> PriceEvents? = { null },
    /** Up to five years of the stock, restated; many requests the first time, so asked only for a weekly range. */
    private val longChart: suspend () -> LongHistory.Chart? = { null },
    /** Whether [longChart] is reading the whole history from NSE. */
    private val longReadingWhole: kotlinx.coroutines.flow.Flow<Boolean> = flowOf(false),
    /** Goes up as a newer list of ex-dates is held. */
    private val eventsWritten: kotlinx.coroutines.flow.Flow<Int> = flowOf(0),
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    /** The stock page's open tab, while the app runs. */
    var openTab = 0

    /** The exchange quote page's read on this stock: book, delivery so far, band, P/E. */
    val snapshotState: StateFlow<com.abhinavxt.newsforge.core.quote.SymbolSnapshot?> =
        snapshots.map { it[symbol.trim().uppercase()] }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val range = MutableStateFlow(ChartRange.Default)

    private val compareSymbol = MutableStateFlow<String?>(null)

    private val long = MutableStateFlow<LongHistory.Chart?>(null)

    private val longLoading = MutableStateFlow(false)

    private val compareQuery = MutableStateFlow("")

    /** Companies matching what is typed in the compare picker. */
    val compareMatches: StateFlow<List<SymbolEntry>> = compareQuery
        .debounce(200)
        .mapLatest { query ->
            if (query.trim().length < SymbolSearch.MIN_QUERY) {
                emptyList()
            } else {
                directory.search(query.trim()).filter { it.symbol != symbol }
            }
        }
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val priceAlerts: StateFlow<List<PriceAlertItem>> = priceAlertRepository.alertsFor(symbol)
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * This company's results, and how the stock took each one.
     *
     * Daily bars only, whatever range the chart is on: a reaction is close to close, and
     * the intraday series does not reach back to last quarter anyway.
     */
    val earnings: StateFlow<List<ResultsEvent>> = combine(
        repository.storiesForSymbol(symbol),
        candleRepository.series(symbol, ChartRange.YEAR.interval),
    ) { stories, daily ->
        EarningsHistory.of(
            stories
                .filter { it.article.category == Category.RESULTS && ResultHeadlines.isReport(it.article.title, it.article.summary) }
                .map { ResultsStory(it.article.publishedAt, it.article.title, it.article.sourceName) },
            daily,
        )
    }
        .flowOn(Dispatchers.Default)
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val priceBook = combine(
        quoteRepository.quotes(),
        priceHistoryRepository.recent(),
        volumeHistoryRepository.relativeVolumes(),
    ) { latest, samples, volumes -> PriceBook(latest, samples, volumes) }

    /**
     * Set while a candle request is outstanding; see [SymbolChartState.awaiting].
     *
     * Starts true. The request is fired from `init`, which is a coroutine launch and so
     * lands a frame or two after the first composition — long enough for the screen to
     * paint "no price history" before anything has been asked. Assuming a wait and
     * clearing it is right in both directions: a symbol with bars already stored emits
     * them immediately and never shows the placeholder.
     */
    private val awaiting = MutableStateFlow(true)

    val uiState: StateFlow<SymbolUiState> = combine(
        repository.storiesForSymbol(symbol),
        repository.eventsForSymbol(symbol),
        combine(
            repository.watchlistTiers(),
            repository.watchlistWeights(),
            repository.alertLevels(),
        ) { tiers, weights, levels -> Triple(tiers, weights, levels) },
        // After the close the day's final bar is the price, here and on the full chart.
        combine(
            quoteRepository.quotes().map { it[symbol] },
            candleRepository.dailySeries(listOf(symbol), windowMillis = CLOSE_LOOKBACK_MS, finalOnly = true),
        ) { quote, daily -> atClose(quote, daily[symbol.trim().uppercase()].orEmpty()) }
            // A candle written for any stock emits here again.
            .distinctUntilChanged(),
        quoteRepository.breadth(),
    ) { stories, events, watchlist, quote, breadth ->
        val now = clock()
        SymbolUiState(
            symbol = symbol,
            summary = SymbolTimeline.summarize(symbol, stories, events, now),
            stories = stories,
            events = events,
            tier = watchlist.first[symbol],
            positionWeight = watchlist.second[symbol],
            alertLevel = watchlist.third[symbol] ?: CompanyAlertLevel.DEFAULT,
            quote = quote,
            breadth = breadth,
            nowMillis = now,
            loaded = true,
        )
    }
        // Ninety days of coverage for a followed name, summarised and sectioned on every
        // database change — not work for the frame the UI is trying to draw.
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SymbolUiState(symbol = symbol, nowMillis = clock()))

    private val web = webHeadlines.map { it[symbol.trim().uppercase()] ?: WebHeadlines() }.distinctUntilChanged()

    /** The web list the research page fetched, to show among the stored stories. */
    private val webStories = web.map { it.news }.distinctUntilChanged().map { news -> news.orEmpty().map { it.asVersion() } }
    private var newsGrouped = false

    private val companySize = MutableStateFlow<CompanySize?>(null)

    /** The fundamentals the research page read, for sizing a story's amount against the company. */
    fun setFundamentals(fundamentals: Fundamentals?) {
        // Kept through a reload, like the web list.
        fundamentals?.let(CompanySize::of)?.let { companySize.value = it }
    }

    /**
     * Stored and web stories, one entry per event.
     *
     * The first answer is one entry per stored story, so the tab is never blank while the events are worked
     * out; later ones replace the last events directly. The flag is false for that first answer.
     */
    private val newsEvents = combine(repository.versionsForSymbol(symbol), webStories) { stored, web -> stored + web }
        .conflate()
        .transform { all ->
            // Asked for each time: a view model lasts as long as the activity, and the facts should not.
            val newsList = NewsList.of(symbol.trim().uppercase())
            if (!newsGrouped) emit(newsList.ungrouped(all) to false)
            val events = runCatching { newsList.grouped(all, lexicon()) }.getOrElse { newsList.ungrouped(all) }
            newsGrouped = true
            emit(events to true)
        }

    private val foundEvents = MutableStateFlow<PriceEvents?>(null)

    /** The broker calls for the News tab's card and the Overview strip; see [BrokerShown]. */
    private val brokers = combine(
        repository.versionsForSymbol(symbol),
        web,
        foundEvents,
        combine(
            quoteRepository.quotes().map { it[symbol] },
            candleRepository.dailySeries(listOf(symbol), windowMillis = CLOSE_LOOKBACK_MS, finalOnly = true),
        ) { quote, daily -> quote to daily[symbol.trim().uppercase()].orEmpty() }.distinctUntilChanged(),
    ) { stored, web, events, (quote, daily) ->
        val now = clock()
        BrokerShown.of(
            symbol, stored, web.news?.map { it.asVersion() }, web.targets?.map { it.asVersion() }, lexicon(),
            brokerPrice(quote, daily, now), events?.restating(symbol), now, stale = web.stale(now),
        )
    }
        .conflate()
        .flowOn(Dispatchers.Default)
        .map<BrokerShown, BrokerShown?> { it }
        .onStart {
            emit(null)
            // Each time the page is shown; the repository asks the web only when its copy has aged.
            viewModelScope.launch { runCatching { searchTargets() } }
        }
        .distinctUntilChanged()
        .catch { emit(null) }

    /**
     * The News tab: what the chosen chip shows of [newsEvents].
     *
     * Apart from [uiState], which emits on every quote; only a new day is taken from it, to redo the dates.
     */
    val newsState: StateFlow<NewsState> = combine(
        combine(
            newsEvents,
            companySize,
            uiState.map { Instant.ofEpochMilli(it.nowMillis).atZone(MarketClock.ZONE).toLocalDate() }.distinctUntilChanged(),
        ) { (events, grouped), size, _ ->
            // Nothing is singled out before the minor stories are known.
            val picks = if (!grouped) emptyList() else
                WhatMatters.of(events, symbol.trim().uppercase(), size, clock(), lexicon())
            events to picks
        },
        newsFilter,
        brokers,
    ) { (events, picks), filter, calls -> NewsState.of(events, filter, picks, clock(), calls) }
        .flowOn(Dispatchers.Default)
        .catch { emit(NewsState(loaded = true)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NewsState())

    /** What matters' figures, which follow the quote without redoing the lists. */
    val newsMoves: StateFlow<Map<String, DayMove>> = combine(
        newsState.map { it.picks }.distinctUntilChanged(),
        candleRepository.series(symbol, ChartRange.YEAR.interval),
        quoteRepository.quotes().map { it[symbol] }.distinctUntilChanged(),
    ) { picks, daily, quote -> WhatMatters.moves(picks, daily, quote, clock()) }
        .flowOn(Dispatchers.Default)
        .catch { emit(emptyMap()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * What each story was followed by, measured against the market.
     *
     * Built on [uiState] rather than on a second subscription to the same query, and kept
     * apart from it for the reason [SymbolChartState] is: the samples arrive every minute
     * while the market is open, and folding this into the timeline would re-sort ninety
     * days of coverage each time a price ticked.
     *
     * Keyed by article id, so the timeline can look one up without searching.
     */
    val studyState: StateFlow<Map<String, EventStudyResult>> =
        combine(uiState, priceHistoryRepository.recent()) { state, samples ->
            val own = samples[symbol].orEmpty()
            if (own.isEmpty()) return@combine emptyMap()

            val now = clock()
            // Converted and sorted once for the whole batch. Inside the study each
            // series is sorted defensively, and paying for that per story per peer was
            // the difference between arithmetic and a stall.
            val benchmark = samples.mapValues { (_, points) ->
                EventStudy.fromSamples(points).sortedBy { it.atMillis }
            }
            val series = benchmark[symbol] ?: EventStudy.fromSamples(own)

            state.stories
                // Older than the sample store, so there is nothing to measure against.
                // Checked here rather than discovered inside the study, so the work is
                // not done at all for the ninety days of coverage this screen holds.
                .filter { it.article.publishedAt >= now - PriceHistoryRepository.KEEP_MS }
                .sortedByDescending { it.article.publishedAt }
                .take(MAX_STUDIES)
                .mapNotNull { scored ->
                    val study = EventStudy.of(
                        symbol = symbol,
                        series = series,
                        publishedAt = scored.article.publishedAt,
                        benchmark = benchmark,
                        nowMillis = now,
                    )
                    if (study.isEmpty) null else scored.article.id to study
                }
                .toMap()
        }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * The scans this company passes, its pivots and the VWAP since its latest story.
     *
     * Its own flow for the reason the chart has one: a fold over a year of bars per rule,
     * redone only when the bars, the stories or the quote change.
     */
    val signalState: StateFlow<com.abhinavxt.newsforge.core.scan.SymbolSignals> = combine(
        candleRepository.series(symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.DAY),
        candleRepository.series(symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.FIVE_MINUTE),
        repository.storiesForSymbol(symbol),
        quoteRepository.quotes().map { it[symbol]?.ltp },
        // The scans wait for the list of ex-dates, which can be slow; the rest is shown without it.
        kotlinx.coroutines.flow.flow {
            emit(false to null)
            emit(true to runCatching { events() }.getOrNull())
        },
    ) { daily, intraday, stories, last, (asked, listed) ->
        val newest = stories.maxByOrNull { it.article.publishedAt }?.article
        com.abhinavxt.newsforge.core.scan.SymbolSignalsBuilder.build(
            symbol = symbol,
            daily = daily,
            intraday = intraday,
            newestStory = newest?.let { it.publishedAt to it.title },
            lastPrice = last,
            rules = com.abhinavxt.newsforge.core.scan.ScanRule.BUILT_IN,
            nowMillis = clock(),
            gaps = if (asked) com.abhinavxt.newsforge.core.scan.EventGaps.of(symbol, daily, listed?.let { it::between }) else null,
        )
    }
        .flowOn(Dispatchers.Default)
        .catch { emit(com.abhinavxt.newsforge.core.scan.SymbolSignals()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), com.abhinavxt.newsforge.core.scan.SymbolSignals())

    /**
     * The levels the trade planner offers as stops, and what the exchange says to beware of.
     *
     * From the daily bars (previous session's low, ATR, the active order block) and the
     * live quote (VWAP, day low); the warnings from the daily restriction files and the
     * calendar.
     */
    val plannerState: StateFlow<PlannerLevels> = combine(
        candleRepository.series(symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.DAY),
        quoteRepository.quotes().map { it[symbol] },
        combine(flags, snapshots) { f, s -> f to s[symbol.trim().uppercase()] },
        repository.upcomingEvents(),
    ) { daily, quote, (tradeFlags, snapshot), events ->
        val now = clock()
        val session = com.abhinavxt.newsforge.core.scan.SymbolSignalsBuilder.completedSession(daily, now)
        val atr = com.abhinavxt.newsforge.core.ta.Studies.atr(daily).lastOrNull { it != null }
        val zones = if (daily.size >= 30) runCatching { com.abhinavxt.newsforge.core.ta.OrderBlocks.analyze(daily, quote?.ltp) }.getOrNull() else null
        PlannerLevels(
            last = quote?.ltp ?: daily.lastOrNull()?.close,
            vwap = quote?.vwap,
            dayLow = quote?.dayLow,
            previousLow = session?.low,
            blockBottom = zones?.bullishBlock?.bottom,
            atr = atr,
            deliveryPercent = tradeFlags.delivery[symbol],
            warnings = com.abhinavxt.newsforge.core.market.BuyerWarnings.of(
                symbol, tradeFlags, events + com.abhinavxt.newsforge.core.calendar.MarketDates.upcoming(now), now,
            ) + com.abhinavxt.newsforge.core.market.BuyerWarnings.circuit(snapshot),
            deliveryToday = snapshot?.deliveryPercent,
            tradeToTrade = snapshot?.series == com.abhinavxt.newsforge.core.quote.NseSeries.BE,
        )
    }
        .flowOn(Dispatchers.Default)
        .catch { emit(PlannerLevels()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlannerLevels())

    /**
     * The chart, its indicators and the story dates to mark on it.
     *
     * The indicators are computed here rather than in the composable because they are a
     * fold over several hundred bars and a composable runs on the frame. Recomputed only
     * when the bars or the range change, which is the point of doing it in a flow.
     */
    val chartState: StateFlow<SymbolChartState> = combine(range, compareSymbol) { r, c -> r to c }
        .flatMapLatest { (selected, other) ->
            // No comparison over years: the other company's long history is not held.
            if (selected.weekly) return@flatMapLatest combine(chartBase(selected), long, longLoading, longReadingWhole) { base, read, loading, slow ->
                weekly(base, read, loading).copy(longSlow = slow)
            }
            val otherBars = other
                ?.let { candleRepository.series(it, selected.interval) }
                ?.map { if (selected.interval.isIntraday) it else ChartBars.closed(it, clock()) }
                ?: flowOf(emptyList())
            combine(
                chartBase(selected),
                otherBars,
            ) { base, bars ->
                if (other == null) {
                    base
                } else {
                    // Over the whole history the chart draws, unscaled: the chart anchors it
                    // to the first bar on screen, so it stays in view while scrolling.
                    // A daily comparison stops at the last session both have closed: the other
                    // stock has no quote here to draw its running one from.
                    val history = base.history.ifEmpty { base.candles }
                    val intraday = selected.interval.isIntraday
                    val own = if (intraday) base.candles else Comparison.shared(base.closed, bars)
                    val compared = if (intraday) history else Comparison.shared(history.take(history.size - base.candles.size + own.size), bars)
                    val line = Comparison.aligned(compared, bars) + List(history.size - compared.size) { null }
                    base.copy(
                        compare = CompareLine(
                            symbol = other,
                            line = line,
                            ownPercent = Comparison.changePercent(own),
                            otherPercent = Comparison.lineChangePercent(line.drop(history.size - base.candles.size)),
                        ),
                    )
                }
            }
        }
        .flowOn(Dispatchers.Default)
        // Seeded as waiting for the same reason the flag starts true: the first frame
        // renders before any flow has emitted, and "empty" is the wrong thing to say then.
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SymbolChartState(awaiting = true))

    /** For the chart's marks; arrives after the chart has drawn, or never. */
    val priceEvents: StateFlow<PriceEvents?> = foundEvents

    /** [base] with the long history's weekly bars in place of the stored daily ones. */
    private fun weekly(base: SymbolChartState, read: LongHistory.Chart?, loading: Boolean): SymbolChartState {
        val from = clock() - base.range.windowMillis
        val firstDay = java.time.Instant.ofEpochMilli(from).atZone(MarketClock.ZONE).toLocalDate()
        // The stored daily bars hold today's session, which the long history does not yet.
        val today = java.time.Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
        val history = ChartBars.resample(LongHistory.withToday(read?.bars.orEmpty(), base.history, today), Timeframe.WEEK)
        val shown = history.filter { it.openTimeMillis >= from }
        val closed = ChartBars.resample(
            LongHistory.withToday(ChartBars.closed(read?.bars.orEmpty(), clock()), base.closed, today), Timeframe.WEEK,
        ).filter { it.openTimeMillis >= from }
        return base.copy(
            candles = shown,
            closed = closed,
            history = history,
            longLoading = loading,
            longNotes = read?.let { listOfNotNull(LongHistory.lateStart(it.bars, firstDay, it.shortfall)) + it.notes.filter { n -> !n.day.isBefore(firstDay) }.map { n -> n.text } }.orEmpty(),
            longEvents = read?.events.orEmpty(),
            longFailed = read?.shortfall == Shortfall.FAILED,
        )
    }

    /** Reads the long history, again if the last try did not get it. */
    private fun loadLong() {
        if (longLoading.value || long.value.let { it != null && it.shortfall != Shortfall.FAILED }) return
        longLoading.value = true
        viewModelScope.launch {
            try {
                long.value = longChart()?.takeIf { it.bars.isNotEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The chart says there is nothing; another tap asks again.
            } finally {
                longLoading.value = false
            }
        }
    }

    /** The chart for one range, before any comparison is drawn over it. */
    private fun chartBase(selected: ChartRange) =
        combine(
            candleRepository.series(symbol, selected.interval),
            candleRepository.series(symbol, ChartRange.YEAR.interval),
            repository.storiesForSymbol(symbol),
            quoteRepository.quotes().map { it[symbol] },
            // Two small things sharing the last slot. `combine` takes five flows and
            // both of these are one value wide, so pairing them here beats reshaping
            // the whole expression around an arity limit.
            combine(
                awaiting,
                volumeHistoryRepository.curve(symbol),
                priceBook,
            ) { pending, curve, book -> Triple(pending, curve, book) },
        ) { stored, dailyBars, stories, quote, extras ->
            val now = clock()
            // Today's session from the quote, as the full-screen chart draws it.
            val live = atClose(quote, dailyBars.filter { MarketClock.isFinalDaily(it.openTimeMillis, now) })
            val bars = if (selected.interval.isIntraday) stored else ChartBars.withQuote(stored, live)
            val windowed = bars.filter { it.openTimeMillis >= now - selected.windowMillis }
            val closed = (if (selected.interval.isIntraday) stored else ChartBars.closed(stored, now))
                .filter { it.openTimeMillis >= now - selected.windowMillis }
            val closes = windowed.map { it.close }
            SymbolChartState(
                range = selected,
                candles = windowed,
                history = bars,
                closed = closed,
                rsi = Indicators.rsi(closes),
                macd = Indicators.macd(closes),
                mfi = Indicators.mfi(windowed),
                yearRange = Range.over(ChartBars.withQuote(dailyBars, live), now) ?: exchangeYearRange(quote),
                price = PriceSummaries.of(quote, dailyBars),
                // Only the stories inside the window, or the tick strip marks days
                // that are not on the axis and every mark is off by the overflow.
                storyTimes = stories
                    .map { it.article.publishedAt }
                    .filter { it >= now - selected.windowMillis },
                awaiting = extras.first,
                volume = extras.second,
                prices = extras.third,
                loaded = true,
            )
        }

    init {
        // Asked for on open rather than on first draw, so the bars are there by the time
        // the reader wants the chart.
        requestHistory(ChartRange.Default.interval)
        viewModelScope.launch { runCatching { listEvents()?.let { foundEvents.value = it } } }
        // A list that arrives later, asked for by anyone, is taken too.
        viewModelScope.launch {
            eventsWritten.drop(1).collect { runCatching { heldEvents()?.let { foundEvents.value = it } } }
        }
        // The exchange's full quote while the screen is open: VWAP, book and delivery
        // without the desk. Every half minute in the session, once otherwise.
        viewModelScope.launch {
            while (true) {
                runCatching { quoteRepository.refreshLive(listOf(symbol), max = 1, minGapMillis = LIVE_SCREEN_GAP_MS) }
                if (com.abhinavxt.newsforge.core.rank.MarketClock.phase(clock()) !=
                    com.abhinavxt.newsforge.core.rank.MarketPhase.OPEN
                ) {
                    break
                }
                kotlinx.coroutines.delay(LIVE_SCREEN_GAP_MS)
            }
        }
    }

    val heldResults: StateFlow<HeldResults> = combine(
        results?.book?.map { it[symbol.trim().uppercase()].orEmpty() } ?: flowOf(emptyList()),
        kotlinx.coroutines.flow.flow { emit(runCatching { heldEvents() }.getOrNull()?.all.orEmpty()) },
    ) { quarters, listed -> HeldResults(quarters, listed) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HeldResults())

    private var soughtResults = false

    /**
     * Reads what is held, and asks NSE for the quarter only when the company met about results lately. Once for this
     * page: the card's row calls again each time it scrolls back into view.
     */
    fun lookForResults() {
        val store = results ?: return
        if (soughtResults) return
        soughtResults = true
        viewModelScope.launch {
            runCatching {
                store.load()
                val key = symbol.trim().uppercase()
                val meetings = repository.resultsMeetings().first()[key].orEmpty()
                if (com.abhinavxt.newsforge.core.research.ResultsCards.metLately(meetings, clock())) store.ensure(key)
            }
        }
    }

    fun setRange(selected: ChartRange) {
        range.value = selected
        if (selected.weekly) return loadLong()
        requestHistory(selected.interval)
        compareSymbol.value?.let { requestHistory(selected.interval, it) }
    }

    /** Every bar held at [interval], for the full-screen chart. */
    fun allBars(interval: CandleInterval): kotlinx.coroutines.flow.Flow<List<Candle>> =
        candleRepository.series(symbol, interval, candleRepository.keepMillis(interval))

    /** Tops up [interval] for the full-screen chart; daily bars go back two years. */
    fun loadBars(interval: CandleInterval) {
        requestHistory(interval, backfill = true)
        if (interval == CandleInterval.DAY) {
            viewModelScope.launch {
                try {
                    candleRepository.deepDailyBars(symbol)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The chart draws what is stored.
                }
            }
        }
    }

    fun searchCompare(query: String) {
        compareQuery.value = query
    }

    /** Draws [other] over this company, or clears the comparison with null. */
    fun setCompare(other: String?) {
        compareSymbol.value = other
        compareQuery.value = ""
        other?.let { requestHistory(range.value.interval, it) }
    }

    fun addPriceAlert(kind: PriceAlertKind, threshold: Double) {
        viewModelScope.launch {
            try {
                priceAlertRepository.add(symbol, kind, threshold)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The list not gaining a row is the report.
            }
        }
    }

    fun removePriceAlert(id: Long) {
        viewModelScope.launch {
            try {
                priceAlertRepository.remove(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun rearmPriceAlert(id: Long) {
        viewModelScope.launch {
            try {
                priceAlertRepository.rearm(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Fetches this range's bars, plus the daily series the year bar needs.
     *
     * The daily series is fetched even while the intraday chart is showing, because the
     * 52-week bar is drawn either way and the exchange's own figures only exist for
     * followed names.
     *
     * [CandleRepository.request] is a no-op when the history on hand is already fresh, so
     * a second visit costs nothing.
     */
    private fun requestHistory(interval: CandleInterval, which: String = symbol, backfill: Boolean = false) {
        viewModelScope.launch {
            try {
                // A month of five-minute bars once; the usual top-up when they are held.
                val month = backfill && interval == CandleInterval.FIVE_MINUTE && allBars(interval).first().size < MONTH_BARS / 2
                if (month) candleRepository.request(which, interval, MONTH_BARS) else candleRepository.request(which, interval)
                if (interval != ChartRange.YEAR.interval) candleRepository.request(which, ChartRange.YEAR.interval)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Not worth a banner: the chart draws what is stored.
            } finally {
                // Cleared however this ends — nothing asked, reply collected, request
                // failed, screen closed. The view model outlives a single visit, so a
                // flag left set would greet the next one with a placeholder over data
                // that had arrived minutes ago.
                awaiting.value = false
            }
        }
    }

    /**
     * The 52-week range as the exchange already reports it.
     *
     * A fallback, not a preference: a range folded from stored daily bars is the better
     * figure because it is the same history the chart is drawn from, so the marker and
     * the candles cannot disagree. But it needs a year of bars to have been fetched, and until then NSE has been
     * sending these two numbers in every poll and the app has been discarding them.
     */
    private fun exchangeYearRange(quote: DeskPayload?): PriceRange? {
        val high = quote?.yearHigh ?: return null
        val low = quote.yearLow ?: return null
        val last = quote.ltp ?: return null
        if (high <= low) return null
        return PriceRange(high = high, low = low, last = last)
    }

    fun setTier(tier: WatchTier?) {
        viewModelScope.launch {
            try {
                if (tier == null) repository.toggleWatchlist(symbol) else repository.setWatchTier(symbol, tier)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Tier is a preference, not data; a failed write is not worth a banner.
            }
        }
    }

    fun setAlertLevel(level: CompanyAlertLevel) {
        viewModelScope.launch {
            try {
                repository.setAlertLevel(symbol, level)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A preference, like the tier; a failed write is not worth a banner.
            }
        }
    }

    companion object {
        /**
         * Most stories measured at once.
         *
         * The screen holds ninety days of coverage and the sample store holds two, so in
         * practice the retention filter above cuts far harder than this does. It is a
         * ceiling on the pathological case — a name in the news forty times in two days
         * — where the cross-sectional benchmark would otherwise be recomputed forty
         * times over a couple of hundred peers.
         */
        private const val MAX_STUDIES = 20

        /** Far enough back for the last two sessions across a long weekend. */
        private const val CLOSE_LOOKBACK_MS = 14L * 24 * 60 * 60 * 1000

        /** Twenty sessions of five-minute bars. */
        private const val MONTH_BARS = 1_500

        /**
         * Keyed by symbol at the call site, so navigating from one company to another
         * builds a new view model rather than silently reusing the first one's flows.
         */
        const val LIVE_SCREEN_GAP_MS = 30_000L

        fun factory(
            repository: NewsRepository,
            quoteRepository: QuoteRepository,
            candleRepository: CandleRepository,
            volumeHistoryRepository: VolumeHistoryRepository,
            priceHistoryRepository: PriceHistoryRepository,
            priceAlertRepository: PriceAlertRepository,
            directory: SymbolDirectory,
            symbol: String,
            flags: kotlinx.coroutines.flow.Flow<com.abhinavxt.newsforge.core.market.TradeFlags> =
                flowOf(com.abhinavxt.newsforge.core.market.TradeFlags()),
            snapshots: kotlinx.coroutines.flow.Flow<Map<String, com.abhinavxt.newsforge.core.quote.SymbolSnapshot>> =
                flowOf(emptyMap()),
            webHeadlines: kotlinx.coroutines.flow.Flow<Map<String, WebHeadlines>> = flowOf(emptyMap()),
            searchTargets: suspend () -> Unit = {},
            events: suspend () -> PriceEvents? = { null },
            listEvents: suspend () -> PriceEvents? = { null },
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer<SymbolViewModel> {
                val application = checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]) as NewsForgeApp
                val app = application.container
                SymbolViewModel(
                    repository = repository,
                    lexicon = app::lexicon,
                    quoteRepository = quoteRepository,
                    candleRepository = candleRepository,
                    volumeHistoryRepository = volumeHistoryRepository,
                    priceHistoryRepository = priceHistoryRepository,
                    priceAlertRepository = priceAlertRepository,
                    directory = directory,
                    symbol = symbol,
                    newsFilter = app.appearancePreferences.stockNewsFilter,
                    flags = flags,
                    snapshots = snapshots,
                    webHeadlines = webHeadlines,
                    searchTargets = searchTargets,
                    events = events,
                    results = app.resultsRepository,
                    heldEvents = { app.priceEventRepository.held() },
                    eventsWritten = app.priceEventRepository.written,
                    listEvents = listEvents,
                    longChart = {
                        val today = java.time.LocalDate.now(MarketClock.ZONE)
                        val read = app.strategyRepository.longHistory(symbol)
                        val bars = read.bars
                        // Nothing to restate without prices, so nothing more is asked.
                        val events = if (bars.isEmpty()) null else app.marketExtrasRepository.shareEvents(symbol, today.minusYears(5))
                        LongHistory.chart(symbol.trim().uppercase(), bars, events, today, read.source).short(read.shortfall)
                    },
                    longReadingWhole = app.strategyRepository.readingWhole.map { symbol.trim().uppercase() in it },
                )
            }
        }

    }
}
