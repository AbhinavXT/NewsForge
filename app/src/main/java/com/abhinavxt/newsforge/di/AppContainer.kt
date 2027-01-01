package com.abhinavxt.newsforge.di

import com.abhinavxt.newsforge.core.desk.AskSetup
import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskSuggester
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import com.abhinavxt.newsforge.listen.Narrator
import android.content.Context
import com.abhinavxt.newsforge.data.AlertPreferences
import com.abhinavxt.newsforge.data.AppearancePreferences
import com.abhinavxt.newsforge.data.AssistantService
import com.abhinavxt.newsforge.data.DeskPreferences
import com.abhinavxt.newsforge.data.DeskRepository
import com.abhinavxt.newsforge.data.FeedPreferences
import com.abhinavxt.newsforge.data.ImportanceRepository
import com.abhinavxt.newsforge.data.ImportanceStore
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import com.abhinavxt.newsforge.data.PriceAlertRepository
import com.abhinavxt.newsforge.data.PriceHistoryRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.data.ReaderPreferences
import com.abhinavxt.newsforge.data.ReaderRepository
import com.abhinavxt.newsforge.data.SavedArticles
import com.abhinavxt.newsforge.data.VolumeHistoryRepository
import com.abhinavxt.newsforge.data.WatchPreferences
import com.abhinavxt.newsforge.data.db.NewsForgeDatabase
import com.abhinavxt.newsforge.data.desk.CompanyCommands
import com.abhinavxt.newsforge.data.desk.DeskTerminal
import com.abhinavxt.newsforge.data.desk.ListCommands
import com.abhinavxt.newsforge.data.desk.MarketCommands
import com.abhinavxt.newsforge.data.desk.NewsCommands
import com.abhinavxt.newsforge.data.desk.ScanCommands
import com.abhinavxt.newsforge.data.desk.StockCommands
import com.abhinavxt.newsforge.data.desk.TestCommands
import com.abhinavxt.newsforge.data.desk.TradeCommands
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.tag.InstrumentRepository
import com.abhinavxt.newsforge.data.tag.SymbolLexiconProvider
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import com.abhinavxt.newsforge.notify.Notifier
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Manual dependency container.
 *
 * No Hilt: this app has one graph with four objects in it, and an annotation processor
 * plus a compiler plugin to wire that would cost more build time than it saves.
 * Everything is lazy so nothing touches disk on the main thread at process start.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val database: NewsForgeDatabase by lazy { NewsForgeDatabase.build(appContext) }

    private val fetcher: FeedFetcher by lazy { FeedFetcher(FeedFetcher.defaultClient()) }

    val alertPreferences: AlertPreferences by lazy { AlertPreferences(appContext) }

    private val feedPreferences: FeedPreferences by lazy { FeedPreferences(appContext) }

    val deskPreferences: DeskPreferences by lazy { DeskPreferences(appContext) }

    val watchPreferences: WatchPreferences by lazy { WatchPreferences(appContext) }

    val appearancePreferences: AppearancePreferences by lazy { AppearancePreferences(appContext) }


    /** What was notified lately, for the weekly review. */
    val alertLogRepository: com.abhinavxt.newsforge.data.AlertLogRepository by lazy {
        com.abhinavxt.newsforge.data.AlertLogRepository(java.io.File(appContext.filesDir, "alert_log.jsonl"))
    }

    val notifier: Notifier by lazy {
        Notifier(appContext, { alertPreferences.enabled }) { type, symbols, title -> alertLogRepository.record(type, symbols, title) }
    }

    /** Listen mode. App-scoped so speech survives rotation and tab changes. */
    val narrator: Narrator by lazy { Narrator(appContext) }

    /**
     * Shares the fetcher with the feeds, which is the point: the NSE quote endpoint wants
     * the same primed session the filing feeds already establish.
     */
    val instrumentRepository: InstrumentRepository by lazy {
        InstrumentRepository(appContext, fetcher)
    }

    val priceHistoryRepository: PriceHistoryRepository by lazy {
        PriceHistoryRepository(database.priceSampleDao())
    }

    val volumeHistoryRepository: VolumeHistoryRepository by lazy {
        VolumeHistoryRepository(database.volumeSampleDao())
    }

    val candleRepository: CandleRepository by lazy {
        CandleRepository(
            dao = database.candleDao(),
            // The exchange's own history, when the broker has none to give.
            fallback = { symbol, bars -> marketDataRepository.history(symbol, bars) },
            whole = marketDataRepository::fetched,
            // And today's bars from the exchange's price line.
            intradayFallback = { symbol, minutes -> marketDataRepository.intraday(symbol, minutes) },
            broker = { symbol, interval, days -> kiteRepository.history(symbol, interval, days) },
            warmFile = java.io.File(appContext.noBackupFilesDir, "warm_up.txt"),
            events = { priceEventsNow() },
            onRescaled = { symbol -> com.abhinavxt.newsforge.work.rebase(this, symbol) },
        )
    }

    val scanAlertStore: com.abhinavxt.newsforge.data.ScanAlertStore by lazy {
        com.abhinavxt.newsforge.data.ScanAlertStore(java.io.File(appContext.noBackupFilesDir, "scan_alerts"))
    }
    val scanPreferences: ScanPreferences by lazy { ScanPreferences(appContext, scanAlertStore) }

    val tradingPreferences: com.abhinavxt.newsforge.data.TradingPreferences by lazy {
        com.abhinavxt.newsforge.data.TradingPreferences(appContext)
    }

    /** Index membership, exchange history and option chains, on the shared NSE session. */
    val marketDataRepository: MarketDataRepository by lazy {
        MarketDataRepository(
            fetcher, scanPreferences, java.io.File(appContext.noBackupFilesDir, "series.txt"),
            // Not waited for longer: a history stored by the gap is asked for again once the list is here.
            priceEvents = { priceEventsNow() },
        ).also {
            // Trade flags read a day's file through the same queue as everyone else.
            it.dayDelivery = { day -> sessionFileRepository.ask(day)?.session?.delivery()?.mapValues { row -> row.value.percent } }
        }
    }

    val symbolDirectory: SymbolDirectory by lazy { SymbolDirectory(appContext) }

    /** Screener.in fundamentals and Google News, for the research report and rankings. */
    val researchRepository: com.abhinavxt.newsforge.data.ResearchRepository by lazy {
        com.abhinavxt.newsforge.data.ResearchRepository(fetcher, symbolDirectory, appContext.cacheDir)
    }

    val researchChangeRepository: com.abhinavxt.newsforge.data.ResearchChangeRepository by lazy {
        com.abhinavxt.newsforge.data.ResearchChangeRepository(java.io.File(appContext.filesDir, "research"))
    }

    val strategyRepository: com.abhinavxt.newsforge.data.StrategyRepository by lazy {
        com.abhinavxt.newsforge.data.StrategyRepository(appContext, marketDataRepository, candleRepository, broker = { symbol, days -> kiteRepository.history(symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.DAY, days) })
    }
    val sessionFileRepository: com.abhinavxt.newsforge.data.SessionFileRepository by lazy {
        com.abhinavxt.newsforge.data.SessionFileRepository(java.io.File(appContext.noBackupFilesDir, "sessions"), java.io.File(appContext.cacheDir, "delivery"), marketDataRepository::dailyFile)
    }
    /** NSE's daily files as the scans read them. */
    val scanFiles: com.abhinavxt.newsforge.data.ScanFiles by lazy {
        com.abhinavxt.newsforge.data.ScanFiles(sessionFileRepository) {
            // The hand-written seed names alone are not a company list.
            SymbolLexiconProvider.entries(appContext).takeIf { it.size > com.abhinavxt.newsforge.core.tag.SeedSymbols.ENTRIES.size * 2 }?.mapTo(HashSet()) { it.symbol }
        }
    }

    val deliveryRepository: com.abhinavxt.newsforge.data.DeliveryRepository by lazy {
        com.abhinavxt.newsforge.data.DeliveryRepository(marketDataRepository::dailyFile, appContext.cacheDir, appScope, sessionFileRepository)
    }
    val fundHoldingsRepository: com.abhinavxt.newsforge.data.FundHoldingsRepository by lazy { com.abhinavxt.newsforge.data.FundHoldingsRepository(appContext) }

    /** The reader's own Zerodha account: holdings and live prices, never orders. */
    val kiteRepository: com.abhinavxt.newsforge.data.KiteRepository by lazy {
        com.abhinavxt.newsforge.data.KiteRepository(appContext, holdingsRepository, quoteRepository, tradingPreferences, symbols = {
            kotlinx.coroutines.flow.combine(repository.watchlist(), holdingsRepository.holdings, quoteRepository.quotes()) { followed, held, quoted ->
                (followed + held.map { it.symbol } + quoted.keys).toSet()
            }
        }, onPositions = { repository.applyPositions(it) })
    }

    /** The F&O order-block board, scanned from the reader's Zerodha login. */
    val boardRepository: com.abhinavxt.newsforge.data.BoardRepository by lazy {
        com.abhinavxt.newsforge.data.BoardRepository(kiteRepository, marketDataRepository, candleRepository)
    }

    /** Accounts, fair value and strength against the Nifty, for typed scans. */
    val factsRepository: com.abhinavxt.newsforge.data.FactsRepository by lazy {
        com.abhinavxt.newsforge.data.FactsRepository(researchRepository, marketDataRepository, deliveryRepository, meetings = repository.resultsMeetings(), calendarAt = repository::resultsMeetingsAt)
    }

    /** The chart's indicators and favourites, shared by every stock's chart. */
    val chartPreferences: com.abhinavxt.newsforge.data.ChartPreferences by lazy {
        com.abhinavxt.newsforge.data.ChartPreferences(appContext)
    }

    /** The IPO board, each issue's record and its news. */
    val ipoRepository: com.abhinavxt.newsforge.data.IpoRepository by lazy {
        com.abhinavxt.newsforge.data.IpoRepository(fetcher, researchRepository)
    }

    /** World markets overnight, mutual funds, ETFs and NSE's insider and pledge lists. */
    val marketExtrasRepository: com.abhinavxt.newsforge.data.MarketExtrasRepository by lazy {
        com.abhinavxt.newsforge.data.MarketExtrasRepository(fetcher)
    }

    /** Ex-dates that change a price without trading; one instance, so that only one refresh runs. */
    val priceEventRepository: com.abhinavxt.newsforge.data.PriceEventRepository by lazy {
        com.abhinavxt.newsforge.data.PriceEventRepository(
            marketExtrasRepository::corporateActions, appContext.cacheDir,
            seen = { rows, from, to -> dividendRepository.seen(rows, from, to) },
        )
    }

    /** The market's dividends, fed by the ex-date answers above; it asks NSE itself once, for the year before. */
    val dividendRepository: com.abhinavxt.newsforge.data.DividendRepository by lazy {
        com.abhinavxt.newsforge.data.DividendRepository(
            marketExtrasRepository::corporateActions, appContext.cacheDir, prices = { priceEventRepository.held() },
            version = appContext.packageManager.getPackageInfo(appContext.packageName, 0).longVersionCode,
        )
    }

    /** The week behind and the one ahead, from what the phone holds. */
    val weeklyReviewRepository: com.abhinavxt.newsforge.data.WeeklyReviewRepository by lazy {
        com.abhinavxt.newsforge.data.WeeklyReviewRepository(appContext.noBackupFilesDir, com.abhinavxt.newsforge.data.LiveWeeklySources(this))
    }

    /** Drops what was tracked and announced under conditions a saved scan no longer has. */
    suspend fun finishScanEdits() = scanPreferences.finishForgetting {
        tradingPreferences.forgetTracked(it)
        repository.forgetScanAlerts(it)
    }

    /** The market's ex-dates for a scan or an alert, which must not wait for a slow NSE. */
    suspend fun priceEventsNow(): com.abhinavxt.newsforge.data.PriceEvents? =
        priceEventRepository.eventsWithin(com.abhinavxt.newsforge.core.sync.TickBudget.PRICE_EVENTS_MS, appScope)

    /** Whether the phone has no network at all. */
    val offline: kotlinx.coroutines.flow.Flow<Boolean> by lazy { com.abhinavxt.newsforge.data.offline(appContext) }

    val unmetered: () -> Boolean = { com.abhinavxt.newsforge.data.unmetered(appContext) }

    /** Who owns more than 1% of each company. Not backed up: it can be read again. */
    val shareholderRepository: com.abhinavxt.newsforge.data.ShareholderRepository by lazy {
        com.abhinavxt.newsforge.data.ShareholderRepository(nseFilings, java.io.File(appContext.noBackupFilesDir, "holders"), followed = { followedInvestors.investors })
    }

    /** Sales and profit by business. Not backed up either. */
    val segmentRepository: com.abhinavxt.newsforge.data.SegmentRepository by lazy {
        com.abhinavxt.newsforge.data.SegmentRepository(nseFilings, java.io.File(appContext.noBackupFilesDir, "segments"))
    }

    /** Followed companies' quarterly figures, kept through cache clears. */
    val resultsRepository: com.abhinavxt.newsforge.data.ResultsRepository by lazy {
        com.abhinavxt.newsforge.data.ResultsRepository(nseFilings, appContext.filesDir)
    }

    internal val resultsCheck: com.abhinavxt.newsforge.work.ResultsCheck by lazy {
        val state = appContext.getSharedPreferences(com.abhinavxt.newsforge.work.ResultsCheck.PREFERENCES, Context.MODE_PRIVATE)
        com.abhinavxt.newsforge.work.ResultsCheck(resultsRepository, state, notifier::postResults)
    }

    private val nseFilings by lazy { com.abhinavxt.newsforge.data.net.NseFilingsClient(fetcher) }

    val strengthRepository: com.abhinavxt.newsforge.data.StrengthRepository by lazy {
        com.abhinavxt.newsforge.data.StrengthRepository(
            appContext, marketDataRepository, quoteRepository, candleRepository, repository, marketExtrasRepository,
            researchRepository, holdingsRepository,
            brokerNifty = { homeRepository.brokerIndex("NIFTY 50") },
        )
    }

    /** Positions typed in by the reader, scored like the watchlist. */
    val holdingsRepository: com.abhinavxt.newsforge.data.HoldingsRepository by lazy {
        com.abhinavxt.newsforge.data.HoldingsRepository(appContext)
    }

    val filingDocuments: com.abhinavxt.newsforge.data.FilingDocuments by lazy {
        com.abhinavxt.newsforge.data.FilingDocuments(marketExtrasRepository, appContext.cacheDir)
    }

    /** The PDFs opened in the app. */
    val filingFiles: com.abhinavxt.newsforge.data.FilingFiles by lazy {
        com.abhinavxt.newsforge.data.FilingFiles(marketExtrasRepository, java.io.File(appContext.cacheDir, "filings-pdf"))
    }

    /** Earnings-call transcripts from filings, summarised by Claude. */
    val earningsCallRepository: com.abhinavxt.newsforge.data.EarningsCallRepository by lazy {
        com.abhinavxt.newsforge.data.EarningsCallRepository(appContext, marketExtrasRepository, filingDocuments, assistantRepository)
    }

    /** Implied volatility kept day by day. */
    val ivRepository: com.abhinavxt.newsforge.data.IvRepository by lazy {
        com.abhinavxt.newsforge.data.IvRepository(appContext, marketDataRepository)
    }

    val appLock: com.abhinavxt.newsforge.data.AppLock by lazy { com.abhinavxt.newsforge.data.AppLock(appContext) }

    /** One company's materials, deals, partners and results, tied to its price. */
    val stockWebRepository: com.abhinavxt.newsforge.data.StockWebRepository by lazy {
        com.abhinavxt.newsforge.data.StockWebRepository(
            researchRepository, marketExtrasRepository, candleRepository, symbolDirectory,
            filingDocuments, ::lexicon,
        )
    }

    val linkRepository: com.abhinavxt.newsforge.data.LinkRepository by lazy {
        com.abhinavxt.newsforge.data.LinkRepository(appContext, stockWebRepository, marketExtrasRepository)
    }

    /** Which stocks to look at this morning, what happened to them, why, and what could follow. */
    val morningBriefRepository: com.abhinavxt.newsforge.data.MorningBriefRepository by lazy {
        com.abhinavxt.newsforge.data.MorningBriefRepository(
            appContext, repository, marketDataRepository, marketExtrasRepository, candleRepository, researchRepository,
            strengthRepository, holdingsRepository, linkRepository, symbolDirectory, ::lexicon,
        )
    }

    /** The buy-strength backtest, its calibration table and any weights it tuned. */
    val backtestRepository: com.abhinavxt.newsforge.data.BacktestRepository by lazy {
        com.abhinavxt.newsforge.data.BacktestRepository(appContext, marketDataRepository, candleRepository, repository)
    }

    val readerRepository: ReaderRepository by lazy {
        ReaderRepository(fetcher, database.readerDao())
    }

    val savedArticles: SavedArticles by lazy { SavedArticles(repository, readerRepository) }

    val readerPreferences: ReaderPreferences by lazy { ReaderPreferences(appContext) }

    /** Ask NewsForge: the reader's API key and model choice, and the call to Claude. */
    val assistantRepository: com.abhinavxt.newsforge.data.AssistantRepository by lazy {
        com.abhinavxt.newsforge.data.AssistantRepository(appContext)
    }

    /** FII/DII flows kept day by day, and sector rotation. */
    val flowsRepository: com.abhinavxt.newsforge.data.FlowsRepository by lazy {
        com.abhinavxt.newsforge.data.FlowsRepository(appContext, marketDataRepository)
    }

    /** The Nifty 50's weights, from the same read the heatmap makes, at most once a day. */
    val indexWeightsRepository: com.abhinavxt.newsforge.data.IndexWeightsRepository by lazy {
        com.abhinavxt.newsforge.data.IndexWeightsRepository({ marketDataRepository.indexRows("NIFTY 50") }, appContext.cacheDir)
    }

    /** The reader's limits for how much one stock, sector or top three should be. */
    val balancePreferences: com.abhinavxt.newsforge.data.BalancePreferences by lazy {
        com.abhinavxt.newsforge.data.BalancePreferences(appContext)
    }

    /** Sectors of held stocks and of the index, from the symbol list and saved pages only. */
    val holdingSectors: com.abhinavxt.newsforge.data.HoldingSectors by lazy {
        com.abhinavxt.newsforge.data.HoldingSectors(
            com.abhinavxt.newsforge.core.tag.SeedSymbols.SECTORS::sectorOf,
            { researchRepository.cachedFundamentals(it, 30L * 24 * 60 * 60 * 1000) },
        )
    }

    /** The paper-trading book. */
    val paperRepository: com.abhinavxt.newsforge.data.PaperRepository by lazy {
        com.abhinavxt.newsforge.data.PaperRepository(appContext)
    }

    /** Outlives any screen: for what the reader asked that must finish after they leave. */
    val appScope: CoroutineScope by lazy {
        // A failure here loses one action, not the app; the kind only, as a message could name a holding.
        val failed = CoroutineExceptionHandler { _, e -> android.util.Log.w("AppScope", e.javaClass.simpleName) }
        CoroutineScope(SupervisorJob() + Dispatchers.Default + failed)
    }

    /**
     * Which of [symbols] are trade-to-trade, from what the phone holds, asking nothing: see
     * [com.abhinavxt.newsforge.core.plan.TradeToTrade.inBe]. A stock nothing is known of is left out.
     */
    suspend fun tradeToTrade(symbols: Collection<String>): Set<String> {
        if (symbols.isEmpty()) return emptySet()
        val filed = sessionFileRepository.latestSeries()
        return symbols.filterTo(HashSet()) { symbol ->
            com.abhinavxt.newsforge.core.plan.TradeToTrade.inBe(
                marketDataRepository.quotedSeriesToday(symbol), filed[symbol], marketDataRepository.beNotedOn(symbol),
            )
        }
    }

    /** The paper-only automatic trader. */
    val autoTrader: com.abhinavxt.newsforge.data.AutoTraderRepository by lazy {
        com.abhinavxt.newsforge.data.AutoTraderRepository(
            com.abhinavxt.newsforge.data.PrefsAutoStore(appContext),
            com.abhinavxt.newsforge.data.LiveAutoSources(
                repository, holdingsRepository, marketDataRepository, candleRepository, strategyRepository,
                factsRepository, marketExtrasRepository, priceEventRepository, deskRepository,
                hasKiteHistory = { kiteRepository.hasHistory },
                inBe = ::tradeToTrade,
                startLearning = { com.abhinavxt.newsforge.work.LearnScheduler.enqueue(appContext) },
            ),
            java.io.File(appContext.cacheDir, "auto_learning"),
        )
    }

    /** Trades imported from a broker's tradebook, for returns and tax. */
    /** What the scans would have earned: every close-of-day hit, traded on paper. */
    val scanPaperRepository: com.abhinavxt.newsforge.data.PaperRepository by lazy {
        com.abhinavxt.newsforge.data.PaperRepository(appContext, "scan_paper")
    }

    /** What the watched strategies earn: every flip, traded on paper. */
    val strategyPaperRepository: com.abhinavxt.newsforge.data.PaperRepository by lazy {
        com.abhinavxt.newsforge.data.PaperRepository(appContext, "strategy_paper")
    }

    val tradeBooks: com.abhinavxt.newsforge.data.TradeBooks by lazy {
        com.abhinavxt.newsforge.data.TradeBooks(paperRepository, scanPaperRepository, strategyPaperRepository, tradingPreferences, portfolioRepository, holdingsRepository, chartPreferences, autoTrader, researchNoteRepository, columnChoices, forecastRepository, wordAlertRepository, followedInvestors, namedLists) { deskShortcuts }
    }

    val deskScheduling: com.abhinavxt.newsforge.work.DeskScheduling by lazy {
        com.abhinavxt.newsforge.work.DeskScheduling(
            set = { com.abhinavxt.newsforge.work.DeskScheduler.set(appContext, it) },
            remove = { com.abhinavxt.newsforge.work.DeskScheduler.remove(appContext, it) },
        )
    }

    val deskShortcuts: com.abhinavxt.newsforge.data.DeskShortcuts by lazy {
        com.abhinavxt.newsforge.data.DeskShortcuts(appContext)
    }

    val namedLists: com.abhinavxt.newsforge.data.NamedLists by lazy {
        com.abhinavxt.newsforge.data.NamedLists(appContext)
    }

    val followedInvestors: com.abhinavxt.newsforge.data.FollowedInvestors by lazy {
        com.abhinavxt.newsforge.data.FollowedInvestors(appContext)
    }

    val holidayRepository: com.abhinavxt.newsforge.data.HolidayRepository by lazy {
        com.abhinavxt.newsforge.data.HolidayRepository(appContext) { marketExtrasRepository }
    }

    val portfolioRepository: com.abhinavxt.newsforge.data.PortfolioRepository by lazy {
        com.abhinavxt.newsforge.data.PortfolioRepository(appContext)
    }

    /** Alerts on RSI, MACD, averages and any typed formula. */
    val indicatorAlertRepository: com.abhinavxt.newsforge.data.IndicatorAlertRepository by lazy {
        com.abhinavxt.newsforge.data.IndicatorAlertRepository(appContext)
    }

    val columnChoices: com.abhinavxt.newsforge.data.ColumnChoices by lazy {
        com.abhinavxt.newsforge.data.ColumnChoices(appContext)
    }

    val forecastRepository: com.abhinavxt.newsforge.data.ForecastRepository by lazy {
        com.abhinavxt.newsforge.data.ForecastRepository(appContext)
    }

    val researchNoteRepository: com.abhinavxt.newsforge.data.ResearchNoteRepository by lazy {
        com.abhinavxt.newsforge.data.ResearchNoteRepository(appContext, holdingsRepository).also { notes ->
            // However a stock came to be held, what was written about it goes with the holding.
            appScope.launch { holdingsRepository.holdings.collect { notes.adopt() } }
        }
    }

    val priceAlertRepository: PriceAlertRepository by lazy {
        PriceAlertRepository(database.priceAlertDao(), splitAlerts = com.abhinavxt.newsforge.data.SplitAlerts(appContext))
    }

    /** The company phrase table, built on first use and shared with tagging. */
    fun lexicon(): SymbolLexicon = SymbolLexiconProvider.lexicon(appContext)

    val quoteRepository: QuoteRepository by lazy {
        QuoteRepository(
            fetcher,
            history = priceHistoryRepository,
            volume = volumeHistoryRepository,
            // The exchange's quote page: VWAP and relative volume without a broker login.
            symbolSource = { symbol ->
                marketDataRepository.symbolQuote(symbol)?.let { snapshot ->
                    com.abhinavxt.newsforge.core.quote.NseSymbolQuotes.toPayload(
                        snapshot,
                        candleRepository.averageDailyVolume(symbol),
                        System.currentTimeMillis(),
                    )
                }
            },
            keepRows = {
                homeRepository.visible || scanPreferences.current().activeAlerts().any { (rule, alert) ->
                    alert.list.index != null &&
                        com.abhinavxt.newsforge.core.scan.ScanAlerts.timing(rule, alert.list.alertList) == com.abhinavxt.newsforge.core.scan.AlertTiming.LIVE
                }
            },
        )
    }

    val homePreferences: com.abhinavxt.newsforge.data.HomePreferences by lazy {
        com.abhinavxt.newsforge.data.HomePreferences(appContext)
    }

    /** What the home page shows. Cheap to build: it reads nothing until the page collects from it. */
    val homeRepository: com.abhinavxt.newsforge.data.HomeRepository by lazy {
        com.abhinavxt.newsforge.data.HomeRepository(com.abhinavxt.newsforge.data.LiveHomeSources(this), homePreferences.layout)
    }

    val deskRepository: DeskRepository by lazy { DeskRepository(database.deskDao()) }

    private val deskHandlers by lazy {
        StockCommands(this).handlers + CompanyCommands(this).handlers + NewsCommands(this).handlers +
            ScanCommands(this).handlers + MarketCommands(this).handlers + ListCommands(this).handlers +
            TradeCommands(this).handlers + TestCommands(this).handlers
    }

    val deskTerminal: DeskTerminal by lazy { DeskTerminal(deskRepository, appScope, { deskHandlers }) }

    /** Which way Ask is set up, for the Desk tab's button. The key itself goes no further than this. */
    val deskAskSetup: Flow<AskSetup> by lazy {
        flow {
            emitAll(
                combine(assistantRepository.model, assistantRepository.apiKey) { model, key ->
                    AskSetup.of(claude = model.service == AssistantService.CLAUDE, hasKey = key.isNotBlank())
                },
            )
        }
    }

    /** What the Desk tab offers while a line is typed, rebuilt when the followed or held stocks change. */
    val deskSuggestions: Flow<DeskSuggester> by lazy {
        flow {
            val commands = deskHandlers.keys + DeskCommand.HELP
            val listed = SymbolLexiconProvider.entries(appContext).map { it.symbol }
            emitAll(
                combine(repository.watchlistView(), holdingsRepository.holdings) { watched, held ->
                    val mine = watched.manual.keys + watched.desk.keys + held.map { it.symbol.uppercase() }
                    DeskSuggester(commands, mine, listed)
                },
            )
        }.flowOn(Dispatchers.IO)
    }

    val repository: NewsRepository by lazy {
        NewsRepository(
            articleDao = database.articleDao(),
            feedStateDao = database.feedStateDao(),
            fetcher = fetcher,
            feedDao = database.feedDao(),
            watchlistDao = database.watchlistDao(),
            notifiedDao = database.notifiedDao(),
            calendarDao = database.calendarDao(),
            screenDao = database.screenResultDao(),
            positionRows = com.abhinavxt.newsforge.data.PositionRows(
                database.watchlistDao(),
                database.screenResultDao(),
                isAdopted = { alertPreferences.oldDeskAdopted },
                setAdopted = { alertPreferences.oldDeskAdopted = true },
            ),
            muteDao = database.muteDao(),
            symbolAlertDao = database.symbolAlertDao(),
            feedPreferences = feedPreferences,
            lexicon = { SymbolLexiconProvider.lexicon(appContext) },
            importance = importanceStore.model(),
            filingRows = { kind, rows -> wordAlertRepository.read(kind, rows) },
        )
    }

    /** Words the reader wants to hear of in filings, and the filings that held them. */
    val wordAlertRepository: com.abhinavxt.newsforge.data.WordAlertRepository by lazy {
        com.abhinavxt.newsforge.data.WordAlertRepository(appContext) {
            // Followed by hand or at the broker, and typed-in holdings.
            repository.watchlistSymbols().keys + holdingsRepository.holdings.value.map { it.symbol }
        }
    }

    /**
     * Shared by the feed, which ranks with it, and by training, which writes it. Held
     * here rather than inside either so that neither has to construct the other.
     */
    val importanceStore: ImportanceStore by lazy { ImportanceStore(appContext) }

    val importanceRepository: ImportanceRepository by lazy {
        ImportanceRepository(importanceStore, repository, priceHistoryRepository)
    }
}
