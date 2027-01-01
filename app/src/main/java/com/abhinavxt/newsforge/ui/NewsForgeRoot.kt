@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abhinavxt.newsforge.ui

import androidx.compose.foundation.selection.selectable
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.mutableStateMapOf
import com.abhinavxt.newsforge.ui.nav.ASK_LABEL
import com.abhinavxt.newsforge.ui.nav.AskTarget
import com.abhinavxt.newsforge.ui.nav.askTarget
import com.abhinavxt.newsforge.ui.nav.dockFontCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.abhinavxt.newsforge.ui.today.globalCueItems
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.ui.nav.panes
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.key
import androidx.compose.ui.draw.clipToBounds
import com.abhinavxt.newsforge.ui.nav.capsWidth
import com.abhinavxt.newsforge.ui.nav.keepsFeedSearch
import androidx.compose.foundation.layout.widthIn
import com.abhinavxt.newsforge.ui.nav.widthClass
import com.abhinavxt.newsforge.ui.nav.usesRail
import com.abhinavxt.newsforge.ui.nav.tabIcon
import com.abhinavxt.newsforge.ui.nav.railInsets
import com.abhinavxt.newsforge.ui.nav.NavRail
import com.abhinavxt.newsforge.ui.nav.NAV_MAX_FONT_SCALE
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.data.AlertPreferences
import com.abhinavxt.newsforge.data.AppearancePreferences
import com.abhinavxt.newsforge.ui.theme.ThemeState
import com.abhinavxt.newsforge.data.DeskPreferences
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import com.abhinavxt.newsforge.data.DeskRepository
import com.abhinavxt.newsforge.core.mute.AlertSensitivity
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.PriceHistoryRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.data.SavedArticles
import com.abhinavxt.newsforge.data.PriceAlertRepository
import com.abhinavxt.newsforge.data.ReaderResult
import com.abhinavxt.newsforge.ui.reader.ArticleAskSheet
import com.abhinavxt.newsforge.ui.reader.ArticleAskViewModel
import com.abhinavxt.newsforge.ui.reader.ReaderDeps
import com.abhinavxt.newsforge.ui.reader.ReaderUiState
import com.abhinavxt.newsforge.data.model.ScoredArticle
import com.abhinavxt.newsforge.ui.reader.ReaderScreen
import com.abhinavxt.newsforge.ui.reader.ReaderViewModel
import com.abhinavxt.newsforge.data.VolumeHistoryRepository
import com.abhinavxt.newsforge.data.tag.InstrumentRepository
import com.abhinavxt.newsforge.data.WatchPreferences
import com.abhinavxt.newsforge.work.MarketWatchWorker
import com.abhinavxt.newsforge.ui.calendar.CalendarScreen
import com.abhinavxt.newsforge.ui.calendar.CalendarViewModel
import com.abhinavxt.newsforge.ui.desk.DeskScreen
import com.abhinavxt.newsforge.ui.desk.DeskViewModel
import com.abhinavxt.newsforge.ui.feed.FeedScreen
import com.abhinavxt.newsforge.ui.feed.FeedUiState
import com.abhinavxt.newsforge.ui.feed.FeedViewModel
import com.abhinavxt.newsforge.listen.Narrator
import com.abhinavxt.newsforge.ui.listen.ListenBar
import com.abhinavxt.newsforge.ui.listen.toListenItem
import com.abhinavxt.newsforge.ui.feed.PriceBook
import com.abhinavxt.newsforge.ui.feed.CatchUpScreen
import com.abhinavxt.newsforge.ui.health.FeedHealthScreen
import com.abhinavxt.newsforge.ui.health.FeedManagerViewModel
import com.abhinavxt.newsforge.ui.home.target
import com.abhinavxt.newsforge.ui.nav.Detail
import com.abhinavxt.newsforge.ui.nav.Nav
import com.abhinavxt.newsforge.ui.nav.NavState
import com.abhinavxt.newsforge.ui.nav.Tab
import com.abhinavxt.newsforge.ui.nav.screenKey
import com.abhinavxt.newsforge.ui.nav.screenKeys
import com.abhinavxt.newsforge.ui.rollup.SectorsScreen
import com.abhinavxt.newsforge.ui.board.BoardScreen
import com.abhinavxt.newsforge.ui.board.BoardViewModel
import com.abhinavxt.newsforge.ui.settings.QuietHours
import com.abhinavxt.newsforge.ui.settings.SettingsScreen
import java.time.LocalTime
import com.abhinavxt.newsforge.ui.research.accountItems
import com.abhinavxt.newsforge.ui.research.scoreItems
import com.abhinavxt.newsforge.ui.research.segmentItems
import com.abhinavxt.newsforge.ui.symbol.SymbolScreen
import com.abhinavxt.newsforge.ui.investors.namedHolderItems
import com.abhinavxt.newsforge.ui.symbol.ownerItems
import com.abhinavxt.newsforge.ui.symbol.yourTradeItems
import com.abhinavxt.newsforge.ui.symbol.SymbolViewModel
import com.abhinavxt.newsforge.ui.util.BackgroundStart
import com.abhinavxt.newsforge.ui.util.Links
import com.abhinavxt.newsforge.ui.util.Share
import com.abhinavxt.newsforge.ui.util.LocalOpenFile
import com.abhinavxt.newsforge.core.filing.FilingFigures
import com.abhinavxt.newsforge.core.filing.FilingLinks
import com.abhinavxt.newsforge.core.filing.LinkKind
import com.abhinavxt.newsforge.ui.filing.FilingAskSheet
import com.abhinavxt.newsforge.ui.filing.FilingAskViewModel
import com.abhinavxt.newsforge.ui.filing.FilingScreen
import com.abhinavxt.newsforge.ui.filing.FilingState
import com.abhinavxt.newsforge.ui.filing.FilingViewModel
import com.abhinavxt.newsforge.ui.nav.askingOn
import com.abhinavxt.newsforge.ui.nav.opensBeside
import com.abhinavxt.newsforge.ui.feed.StoryPresentation

/**
 * App shell: three tabs, with a detail stack per tab.
 *
 * Navigation state is plain data (see [Nav]) rather than a NavHost. Three tabs and one
 * detail screen taking a single string do not need a graph, and keeping it as data means
 * the fiddly cases — re-selecting a tab, back at a root — are unit-tested instead of being
 * discovered on a device.
 */
@Composable
fun NewsForgeRoot(
    repository: NewsRepository,
    deskRepository: DeskRepository,
    quoteRepository: QuoteRepository,
    candleRepository: CandleRepository,
    symbolDirectory: SymbolDirectory,
    priceHistoryRepository: PriceHistoryRepository,
    volumeHistoryRepository: VolumeHistoryRepository,
    instrumentRepository: InstrumentRepository,
    alertPreferences: AlertPreferences,
    deskPreferences: DeskPreferences,
    watchPreferences: WatchPreferences,
    appearancePreferences: AppearancePreferences,
    narrator: Narrator,
    readerDeps: ReaderDeps,
    priceAlertRepository: PriceAlertRepository,
    savedArticles: SavedArticles,
    marketDataRepository: com.abhinavxt.newsforge.data.MarketDataRepository,
    scanPreferences: com.abhinavxt.newsforge.data.ScanPreferences,
    tradingPreferences: com.abhinavxt.newsforge.data.TradingPreferences,
    researchRepository: com.abhinavxt.newsforge.data.ResearchRepository,
    ipoRepository: com.abhinavxt.newsforge.data.IpoRepository,
    chartPreferences: com.abhinavxt.newsforge.data.ChartPreferences,
    marketExtrasRepository: com.abhinavxt.newsforge.data.MarketExtrasRepository,
    strengthRepository: com.abhinavxt.newsforge.data.StrengthRepository,
    backtestRepository: com.abhinavxt.newsforge.data.BacktestRepository,
    holdingsRepository: com.abhinavxt.newsforge.data.HoldingsRepository,
    /** The whole graph, for screens added after the parameters above. */
    app: com.abhinavxt.newsforge.di.AppContainer,
    openSymbol: String? = null,
    onSymbolConsumed: () -> Unit = {},
    openDesk: Boolean = false,
    onDeskConsumed: () -> Unit = {},
    openBrief: Boolean = false,
    onBriefConsumed: () -> Unit = {},
    openReview: Boolean = false,
    onReviewConsumed: () -> Unit = {},
    openWords: Boolean = false,
    onWordsConsumed: () -> Unit = {},
    openStoryLink: String? = null,
    onStoryLinkConsumed: () -> Unit = {},
    openLogin: Boolean = false,
    onLoginConsumed: () -> Unit = {},
    openScan: com.abhinavxt.newsforge.data.ScanAlert? = null,
    onScanConsumed: () -> Unit = {},
    openScreen: com.abhinavxt.newsforge.core.home.PinScreen? = null,
    onScreenConsumed: () -> Unit = {},
) {
    var nav by rememberSaveable(stateSaver = NavSaver) { mutableStateOf(NavState()) }
    // The article or PDF whose questions sheet is open: the bar, which opens it, is outside both screens.
    var askingUrl by rememberSaveable { mutableStateOf<String?>(null) }
    // The stock showing on a screen that lets another be picked than the one it opened on.
    val shownSymbols = remember { mutableStateMapOf<Detail, String>() }
    // A question typed on the Desk tab, on its way to the Ask page's field.
    var askDraft by rememberSaveable { mutableStateOf<String?>(null) }
    // What each screen had saved (scroll, search text), kept while it is covered by another.
    val screenStates = rememberSaveableStateHolder()
    val composedScreens = remember { mutableSetOf<String>() }
    val panesByKey = remember { HashMap<String, @Composable (Screen, @Composable (Screen) -> Unit) -> Unit>() }
    var knownScreens by remember { mutableStateOf(nav.screenKeys()) }
    LaunchedEffect(nav) {
        // Left by a notification, say: the sheet must not be open when the article is next read.
        askingUrl = askingOn(nav.current, askingUrl)
        val now = nav.screenKeys()
        // A screen still animating out is dropped by its own dispose, below.
        (knownScreens - now - composedScreens).forEach(screenStates::removeState)
        panesByKey.keys.retainAll { it in now || it in composedScreens }
        knownScreens = now
    }
    val alertsEnabled by alertPreferences.enabledState.collectAsStateWithLifecycle()
    var loginReminder by rememberSaveable { mutableStateOf(alertPreferences.loginReminder) }
    var resultsNotify by rememberSaveable { mutableStateOf(alertPreferences.resultsNotify) }
    var weeklyNotify by rememberSaveable { mutableStateOf(alertPreferences.weeklyNotify) }
    val watchEnabled by watchPreferences.enabledState.collectAsStateWithLifecycle()
    // Saved as its name rather than the enum: rememberSaveable's default saver only
    // handles Bundle-friendly types, and an enum survives rotation by luck at best.
    var sensitivityName by rememberSaveable { mutableStateOf(alertPreferences.sensitivity.name) }
    val sensitivity = AlertSensitivity.parse(sensitivityName)
    // Held as plain values for rememberSaveable, rebuilt into one object for the screen.
    var quietEnabled by rememberSaveable { mutableStateOf(alertPreferences.quietEnabled) }
    var quietFrom by rememberSaveable { mutableStateOf(alertPreferences.quietFrom.toSecondOfDay()) }
    var quietUntil by rememberSaveable { mutableStateOf(alertPreferences.quietUntil.toSecondOfDay()) }
    var digestEnabled by rememberSaveable { mutableStateOf(alertPreferences.digestEnabled) }
    val context = LocalContext.current
    val activity = LocalActivity.current

    val feedViewModel: FeedViewModel =
        viewModel(
            factory = FeedViewModel.factory(
                repository,
                quoteRepository,
                priceHistoryRepository,
                volumeHistoryRepository,
                symbolDirectory,
                savedArticles,
                app.namedLists,
            )
        )
    val state by feedViewModel.uiState.collectAsStateWithLifecycle()
    // Filing amounts sized against the company, from cached fundamentals only.
    var filingImpacts by remember { mutableStateOf<Map<String, com.abhinavxt.newsforge.core.research.FilingImpact>>(emptyMap()) }
    val sizedStories = (state as? FeedUiState.Ready)?.stories.orEmpty()
        .filter { it.article.category in com.abhinavxt.newsforge.core.research.FilingImpact.SIZED && it.article.symbols.size == 1 }
    LaunchedEffect(sizedStories.map { it.article.clusterId }) {
        val sizes = runCatching { researchRepository.companySizes(sizedStories.map { it.article.symbols.first() }.toSet()) }
            .getOrDefault(emptyMap())
        filingImpacts = sizedStories.mapNotNull { s ->
            com.abhinavxt.newsforge.core.research.FilingImpact.of(s.article.title, s.article.category, sizes[s.article.symbols.first()])
                ?.let { s.article.clusterId to it }
        }.toMap()
    }
    val listening by narrator.state.collectAsStateWithLifecycle()
    val listenTo: (List<ScoredArticle>) -> Unit = { stories ->
        narrator.play(stories.map { it.toListenItem() })
    }
    val symbolMatches by feedViewModel.symbolMatches.collectAsStateWithLifecycle()
    val feedSearch by feedViewModel.search.collectAsStateWithLifecycle()
    // Every way off the feed, notifications and shortcuts included, is a change of [nav].
    LaunchedEffect(nav) {
        if (!keepsFeedSearch(nav)) feedViewModel.closeSearch()
    }

    // Foreground polling, scoped to STARTED so it stops when the app is backgrounded.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            feedViewModel.autoRefreshWhileVisible()
        }
    }

    // Returning null from Nav.pop means "nothing left to unwind", and leaving the handler
    // disabled hands the press to the system so back actually exits.
    val canGoBack = Nav.pop(nav) != null
    BackHandler(enabled = canGoBack) {
        Nav.pop(nav)?.let { nav = it }
    }

    // Shared by a company's page and its full-screen chart: one key, so one instance.
    val symbolModel: @Composable (String) -> SymbolViewModel = { symbol ->
        viewModel(
            key = "symbol-$symbol",
            factory = SymbolViewModel.factory(
                repository = repository,
                quoteRepository = quoteRepository,
                candleRepository = candleRepository,
                volumeHistoryRepository = volumeHistoryRepository,
                priceHistoryRepository = priceHistoryRepository,
                priceAlertRepository = priceAlertRepository,
                directory = symbolDirectory,
                symbol = symbol,
                flags = marketDataRepository.tradeFlags(),
                snapshots = marketDataRepository.snapshots(),
                webHeadlines = researchRepository.webHeadlines,
                searchTargets = { researchRepository.targetNews(symbol, symbolDirectory.search(symbol, 1).firstOrNull { it.symbol == symbol }?.name) },
                events = app::priceEventsNow,
                listEvents = { app.priceEventRepository.events() },
            ),
        )
    }

    val windowPx = LocalWindowInfo.current.containerSize
    val windowDensity = LocalDensity.current
    val widthDp = with(windowDensity) { windowPx.width.toDp() }.value.toInt()
    val heightDp = with(windowDensity) { windowPx.height.toDp() }.value.toInt()
    val rail = usesRail(widthClass(widthDp))
    // The list and the detail, when the window holds both.
    fun sideBySide() = panes(nav.tab, nav.stacks[nav.tab].orEmpty(), widthDp, heightDp)
    // Straight to Zerodha's page when a login is what is missing; else the Zerodha screen, which says why not.
    fun zerodhaScreen(): Detail =
        if (app.kiteRepository.hasKeys && !app.kiteRepository.checkLogin()) Detail.ZerodhaLogin else Detail.Kite
    // The catch-up queue, as cluster ids, fixed when it starts. Saveable so a rotation
    // mid-session keeps the reader on the same card of the same pile.
    var catchUpIds by rememberSaveable { mutableStateOf(listOf<String>()) }
    // From a screen that needs the saved company page to the stock's Company tab.
    val toCompany: (String) -> Unit = { symbol ->
        // The stock's page below is on that tab already when the link to the screen was there.
        val back = Nav.pop(nav) ?: nav
        nav = if ((back.current as? Detail.Symbol)?.symbol == symbol) back
        else Nav.push(back, Detail.Symbol(symbol, com.abhinavxt.newsforge.ui.symbol.COMPANY_TAB))
    }

    // The Portfolio tab's root and Tools' pushed Holdings screen; one view model serves both.
    @Composable
    fun HoldingsRoute(onOpenSymbol: (String) -> Unit, onBack: (() -> Unit)?) {
        val holdingsViewModel: com.abhinavxt.newsforge.ui.research.HoldingsViewModel = viewModel(
            factory = com.abhinavxt.newsforge.ui.research.HoldingsViewModel.factory(
                holdings = holdingsRepository,
                research = researchRepository,
                market = marketDataRepository,
                candles = candleRepository,
                quotes = quoteRepository,
                news = repository,
                strengths = strengthRepository,
                alertPrefs = alertPreferences,
            ),
        )
        val holdingsState by holdingsViewModel.uiState.collectAsStateWithLifecycle()
        com.abhinavxt.newsforge.ui.research.HoldingsScreen(
            state = holdingsState,
            vm = holdingsViewModel,
            onOpenSymbol = onOpenSymbol,
            onBack = onBack,
            links = if (onBack != null) null else ({
                listOf(
                    "X-ray" to Detail.Portfolio,
                    "Zerodha" to Detail.Kite,
                    "Funds" to Detail.Funds,
                    "Inside your funds" to Detail.FundXray,
                    "Journal" to Detail.Journal,
                    "Paper trading" to Detail.Paper(),
                ).forEach { (label, detail) ->
                    com.abhinavxt.newsforge.ui.components.NfChip(label, selected = false, onClick = { nav = Nav.push(nav, detail) })
                }
            }),
        )
    }

    // A tapped event reminder lands on the company's timeline. Consumed immediately so
    // a rotation does not push it a second time.
    LaunchedEffect(openSymbol) {
        openSymbol?.let {
            nav = Nav.pushOn(nav, Tab.NEWS, Detail.Symbol(it))
            onSymbolConsumed()
        }
    }

    // A launcher shortcut to a screen leads where the same shortcut on Home does.
    LaunchedEffect(openScreen) {
        openScreen?.let {
            nav = when (val target = com.abhinavxt.newsforge.core.home.HomePin.Screen(it).target()) {
                is com.abhinavxt.newsforge.ui.home.PinTarget.Open -> Nav.returnTo(nav, Tab.HOME, target.detail)
                is com.abhinavxt.newsforge.ui.home.PinTarget.Switch -> nav.copy(tab = target.tab)
                null -> nav
            }
            onScreenConsumed()
        }
    }

    // A tapped story alert opens the article in the reader, on top of the news tab.
    LaunchedEffect(openStoryLink) {
        openStoryLink?.let {
            when (FilingLinks.kind(it)) {
                LinkKind.PDF -> nav = Nav.pushOn(nav, Tab.NEWS, Detail.Filing(it))
                LinkKind.FILE -> Links.open(context, it)
                LinkKind.PAGE -> nav = Nav.pushOn(nav, Tab.NEWS, Detail.Reader(it))
            }
            onStoryLinkConsumed()
        }
    }

    // Consumed by the Scans screen itself, which selects the scan.
    LaunchedEffect(openScan) {
        if (openScan == null) return@LaunchedEffect
        nav = if (nav.stacks[Tab.NEWS]?.lastOrNull() is Detail.Scans) nav.copy(tab = Tab.NEWS) else Nav.pushOn(nav, Tab.NEWS, Detail.Scans())
    }
    // The list of the alert opened last, until Scans is left for good.
    var visiting by rememberSaveable { mutableStateOf<com.abhinavxt.newsforge.data.ScanUniverse?>(null) }
    LaunchedEffect(nav) {
        if (openScan == null && nav.stacks.values.none { stack -> stack.any { it is Detail.Scans } }) visiting = null
    }

    LaunchedEffect(openBrief) {
        if (openBrief) {
            nav = Nav.pushOn(nav, Tab.NEWS, Detail.MorningBrief)
            onBriefConsumed()
        }
    }

    LaunchedEffect(openReview) {
        if (openReview) {
            nav = Nav.returnTo(nav, Tab.CALENDAR, Detail.WeeklyReview)
            onReviewConsumed()
        }
    }

    LaunchedEffect(openWords) {
        if (openWords) {
            nav = Nav.pushOn(nav, Tab.NEWS, Detail.Words)
            onWordsConsumed()
        }
    }

    LaunchedEffect(openLogin) {
        if (openLogin) {
            nav = Nav.push(nav, zerodhaScreen())
            onLoginConsumed()
        }
    }

    // Some notices are not about an article, so it opens the log rather than a story.
    LaunchedEffect(openDesk) {
        if (openDesk) {
            // What was tapped must not be hidden by the chip left chosen.
            deskRepository.filter.value = com.abhinavxt.newsforge.core.desk.DeskFilter.ALL
            nav = Nav.selectTab(nav, Tab.DESK)
            onDeskConsumed()
        }
    }

    val screen = Screen(nav.tab, nav.current, nav.stacks[nav.tab].orEmpty().size)
    // One factory for the two tabs that share the feed manager. The instance itself is
    // activity-scoped, so both get the same one regardless; this only avoids spelling the
    // dependencies out twice.
    val feedsFactory = FeedManagerViewModel.factory(
        repository,
        instrumentRepository,
        context.contentResolver,
        app.tradeBooks,
    )

    // What one screen draws, apart from the shell around it, so a second pane can show one too.
    // The caller provides its saved state.
    @Composable
    fun ScreenBody(screen: Screen) {
        // Asked when something is tapped: whether this is the list with a detail beside it.
        fun isList() = screen.tab == nav.tab && sideBySide()?.first == screen.depth - 1
        // From that list a stock or article takes the place of the one already open. Anything
        // else closes it first, so back from the new screen returns to the list.
        fun open(detail: Detail) {
            nav = when {
                !isList() -> Nav.push(nav, detail)
                opensBeside(detail) -> Nav.openBeside(nav, detail)
                else -> Nav.push(Nav.pop(nav) ?: nav, detail)
            }
        }
        // A list's own back arrow leaves the list, with whatever is open beside it.
        fun leave() {
            val closed = if (isList()) Nav.pop(nav) ?: nav else nav
            Nav.pop(closed)?.let { nav = it }
        }
        val pushSymbol: (String) -> Unit = { symbol -> open(Detail.Symbol(symbol)) }
        // The one way a link is opened. The reader only understands HTML articles; a PDF has its own screen,
        // and other files go to the browser.
        fun openAny(link: String, title: String? = null, symbol: String? = null, page: () -> Unit) {
            when (FilingLinks.kind(link)) {
                LinkKind.PDF -> open(Detail.Filing(link, title, symbol))
                LinkKind.FILE -> Links.open(context, link)
                LinkKind.PAGE -> page()
            }
        }
        val openLink: (String) -> Unit = { link -> openAny(link) { open(Detail.Reader(link)) } }
        // For links that are not articles: a page among them stays in the browser.
        val openFile: (String, String?, String?) -> Unit = { link, title, symbol -> openAny(link, title, symbol) { Links.open(context, link) } }
        fun openStoryOf(scored: ScoredArticle) {
            val link = scored.article.link
            openAny(link, scored.article.title, scored.article.symbols.singleOrNull()) { open(Detail.Reader(link)) }
        }
        val openStory: (ScoredArticle) -> Unit = { scored ->
            feedViewModel.onStoryOpened(scored.article.clusterId)
            openStoryOf(scored)
        }
        val logInToZerodha: () -> Unit = { open(zerodhaScreen()) }
        CompositionLocalProvider(LocalOpenFile provides openFile) { Column(Modifier.fillMaxSize()) {
            when (val detail = screen.detail) {
                is Detail.Symbol -> {
                    // Once for this visit: coming back to the page is not opening it.
                    var noted by rememberSaveable { mutableStateOf(false) }
                    LaunchedEffect(Unit) {
                        if (!noted) appearancePreferences.stockOpened(detail.symbol)
                        noted = true
                    }
                    val symbolViewModel = symbolModel(detail.symbol)
                    val exchangeLive by symbolViewModel.snapshotState.collectAsStateWithLifecycle()
                    val unanswered by marketDataRepository.unanswered().collectAsStateWithLifecycle()
                    val retryScope = rememberCoroutineScope()
                    val plannerLevels by symbolViewModel.plannerState.collectAsStateWithLifecycle()
                    val tradingSettings by tradingPreferences.settings.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { runCatching { marketDataRepository.refreshFlags() } }
                    val tradeFlagsNow by marketDataRepository.tradeFlags().collectAsStateWithLifecycle()
                    val derivativesDay by marketDataRepository.derivatives().collectAsStateWithLifecycle()
                    var symbolMeta by remember(detail.symbol) {
                        mutableStateOf<com.abhinavxt.newsforge.core.market.SymbolMeta?>(null)
                    }
                    LaunchedEffect(detail.symbol) {
                        symbolMeta = runCatching { marketDataRepository.symbolMeta(detail.symbol) }.getOrNull()
                        runCatching { marketDataRepository.refreshDerivatives() }
                    }
                    val earnings by symbolViewModel.earnings.collectAsStateWithLifecycle()
                    val priceAlerts by symbolViewModel.priceAlerts.collectAsStateWithLifecycle()
                    val priceEvents by symbolViewModel.priceEvents.collectAsStateWithLifecycle()
                    val compareMatches by
                        symbolViewModel.compareMatches.collectAsStateWithLifecycle()
                    val symbolState by symbolViewModel.uiState.collectAsStateWithLifecycle()
                    val symbolChart by symbolViewModel.chartState.collectAsStateWithLifecycle()
                    val symbolStudies by
                        symbolViewModel.studyState.collectAsStateWithLifecycle()
                    val symbolSignals by
                        symbolViewModel.signalState.collectAsStateWithLifecycle()
                    val indicatorViewModel: com.abhinavxt.newsforge.ui.symbol.IndicatorAlertsViewModel = viewModel(
                        key = "indicators-${detail.symbol}",
                        factory = com.abhinavxt.newsforge.ui.symbol.IndicatorAlertsViewModel.factory(
                            app.indicatorAlertRepository, candleRepository, detail.symbol,
                            remember(detail.symbol) { quoteRepository.quotes().map { it[detail.symbol] } },
                            app::priceEventsNow,
                        ),
                    )
                    val indicatorState by indicatorViewModel.state.collectAsStateWithLifecycle()
                    val reportViewModel: com.abhinavxt.newsforge.ui.research.ResearchViewModel = viewModel(
                        key = "research-${detail.symbol}",
                        factory = com.abhinavxt.newsforge.ui.research.ResearchViewModel.factory(
                            symbol = detail.symbol,
                            research = researchRepository,
                            market = marketDataRepository,
                            candles = candleRepository,
                            quotes = quoteRepository,
                            strength = strengthRepository,
                            onPage = { com.abhinavxt.newsforge.work.noteOpenedPage(app, it) },
                        ),
                    )
                    val report = reportViewModel.uiState.collectAsStateWithLifecycle().value.report
                    val tuning by backtestRepository.tuning.collectAsStateWithLifecycle()
                    var horizon by rememberSaveable(detail.symbol) { mutableStateOf(com.abhinavxt.newsforge.core.research.Horizon.SWING) }
                    val journal by tradingPreferences.journal.collectAsStateWithLifecycle()
                    val paperBook by app.paperRepository.book.collectAsStateWithLifecycle()
                    val funds by app.fundHoldingsRepository.funds.collectAsStateWithLifecycle()
                    val segmentBook by app.segmentRepository.book.collectAsStateWithLifecycle()
                    val holderBook by app.shareholderRepository.book.collectAsStateWithLifecycle()
                    // Google News links are redirects the reader cannot follow.
                    val openStoryLink: (String) -> Unit = { link -> if (link.contains("news.google.com")) Links.open(context, link) else openLink(link) }
                    val news by symbolViewModel.newsState.collectAsStateWithLifecycle()
                    // The page's fundamentals size the amounts in What matters.
                    LaunchedEffect(symbolViewModel, report?.fundamentals) { symbolViewModel.setFundamentals(report?.fundamentals) }
                    val newsMoves by symbolViewModel.newsMoves.collectAsStateWithLifecycle()
                    SymbolScreen(
                        state = symbolState,
                        news = news,
                        newsMoves = newsMoves,
                        onSetNewsFilter = appearancePreferences::setStockNewsFilter,
                        chart = symbolChart,
                        chartSettings = chartPreferences,
                        studies = symbolStudies,
                        onSetRange = symbolViewModel::setRange,
                        onOpenChart = { open(Detail.Chart(detail.symbol)) },
                        onSetTier = symbolViewModel::setTier,
                        onSetAlertLevel = symbolViewModel::setAlertLevel,
                        onOpenVersion = { version ->
                            val story = version.clusterId
                            story?.let(feedViewModel::onStoryOpened)
                            if (story == null && version.link.contains("news.google.com")) Links.open(context, version.link)
                            else openAny(version.link, version.title, detail.symbol) { open(Detail.Reader(version.link)) }
                        },
                        onSetSaved = feedViewModel::toggleSaved,
                        onOpenSymbol = pushSymbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                        earnings = earnings,
                        priceAlerts = priceAlerts,
                        priceEvents = priceEvents,
                        compareMatches = compareMatches,
                        onSearchCompare = symbolViewModel::searchCompare,
                        onSetCompare = symbolViewModel::setCompare,
                        onAddPriceAlert = symbolViewModel::addPriceAlert,
                        onRemovePriceAlert = symbolViewModel::removePriceAlert,
                        onRearmPriceAlert = symbolViewModel::rearmPriceAlert,
                        signals = symbolSignals,
                        planner = plannerLevels,
                        exchangeLive = exchangeLive,
                        exchangeSilentAt = unanswered[detail.symbol.trim().uppercase()],
                        onRetryExchange = { retryScope.launch { runCatching { marketDataRepository.symbolQuote(detail.symbol) } } },
                        exchangeFacts = com.abhinavxt.newsforge.ui.symbol.SymbolExchangeFacts.of(
                            detail.symbol, symbolMeta, derivativesDay, tradeFlagsNow,
                        ),
                        riskRupees = tradingSettings.riskRupees,
                        maxCapital = tradingSettings.maxCapital,
                        preTradeFacts = { com.abhinavxt.newsforge.data.preTradeFacts(app, detail.symbol) },
                        onLogTrade = { plan, setup, flags ->
                            val now = System.currentTimeMillis()
                            tradingPreferences.addTrade(
                                com.abhinavxt.newsforge.core.plan.JournalEntry(
                                    id = now,
                                    symbol = detail.symbol,
                                    setup = setup,
                                    long = plan.long,
                                    entry = plan.entry,
                                    stop = plan.stop,
                                    quantity = plan.quantity,
                                    openedAtMillis = now,
                                    flags = flags,
                                )
                            )
                        },
                        onPaperPlan = { open(Detail.Paper(detail.symbol, it)) },
                        companyName = symbolMeta?.companyName,
                        startTab = detail.tab ?: symbolViewModel.openTab,
                        onTab = { symbolViewModel.openTab = it },
                        swipeTabs = appearancePreferences.swipeStockTabs.collectAsStateWithLifecycle().value,
                        holding = app.holdingsRepository.holdings.collectAsStateWithLifecycle().value.firstOrNull { it.symbol == detail.symbol },
                        zerodhaCost = { buy, shares, price -> app.kiteRepository.cost(detail.symbol, buy, shares, price) },
                        noteCard = { com.abhinavxt.newsforge.ui.research.NoteCard(app, detail.symbol) { open(Detail.Note(detail.symbol)) } },
                        resultsCard = {
                            LaunchedEffect(detail.symbol) { symbolViewModel.lookForResults() }
                            val held by symbolViewModel.heldResults.collectAsStateWithLifecycle()
                            com.abhinavxt.newsforge.ui.symbol.ResultsDayCard(
                                held = held,
                                symbol = detail.symbol,
                                fundamentals = report?.fundamentals,
                                forecasts = app.forecastRepository,
                                onOpenAnnouncements = { open(Detail.Documents(detail.symbol, announcements = true)) },
                            )
                        },
                        scoreCard = { open -> com.abhinavxt.newsforge.ui.research.ScoreCard(report?.strength?.get(com.abhinavxt.newsforge.core.research.Horizon.SWING), open) },
                        scoreItems = {
                            report?.let {
                                scoreItems(
                                    it, horizon, { h -> horizon = h }, tuning,
                                    onOpenLearn = { open(Detail.Learn) },
                                    onOpenBacktest = { open(Detail.Backtest) },
                                    onRefresh = reportViewModel::refresh,
                                    onLoadPastCalls = reportViewModel::loadPastCalls,
                                    onToggleAllPastCalls = reportViewModel::toggleAllPastCalls,
                                    onOpenScoreCheck = { open(Detail.ScoreCheck) },
                                )
                            }
                        },
                        ownerItems = {
                            namedHolderItems(holderBook[detail.symbol].orEmpty()) { app.shareholderRepository.ensure(detail.symbol) }
                            ownerItems(
                                report,
                                (report?.name ?: symbolMeta?.companyName)?.let { com.abhinavxt.newsforge.core.funds.FundHoldings.holding(funds.keys, it) }.orEmpty(),
                                marketExtrasRepository, detail.symbol,
                                // Filings are HTML and zip files on NSE's archive: the browser handles both.
                                onOpenLink = { openFile(it, null, detail.symbol) },
                            )
                        },
                        tradeItems = {
                            item(key = "tools") {
                                val pin = com.abhinavxt.newsforge.ui.home.pinAction(com.abhinavxt.newsforge.core.home.HomePins.stock(detail.symbol))
                                com.abhinavxt.newsforge.ui.symbol.ToolChips(
                                    listOfNotNull(
                                        "Paper trade" to { open(Detail.Paper(detail.symbol)) },
                                        ("Options" to { open(Detail.Options(detail.symbol)) }).takeIf { detail.symbol in derivativesDay.futures },
                                        "Test a strategy" to { open(Detail.StrategyLab(detail.symbol)) },
                                        "Compare" to { open(Detail.Compare(listOf(detail.symbol))) },
                                        pin?.let { it.label to it.toggle },
                                    ),
                                )
                            }
                            yourTradeItems(
                                journal.filter { it.symbol == detail.symbol }, paperBook.second.filter { it.symbol == detail.symbol },
                                symbolState.quote?.ltp ?: symbolChart.price?.last,
                                onOpenJournal = { open(Detail.Journal) },
                            )
                            item(key = "seasonality") {
                                com.abhinavxt.newsforge.ui.symbol.SeasonalityCard(
                                    symbol = detail.symbol,
                                    load = { s -> app.candleRepository.deepDailyBars(s) },
                                    onPaperTrade = { open(Detail.Paper(detail.symbol)) },
                                )
                            }
                        },
                        alertItems = {
                            item(key = "indicator-alerts") {
                                com.abhinavxt.newsforge.ui.symbol.IndicatorAlertsCard(
                                    state = indicatorState,
                                    nowMillis = symbolState.nowMillis,
                                    onAdd = indicatorViewModel::add,
                                    onRemove = indicatorViewModel::remove,
                                    onRearm = indicatorViewModel::rearm,
                                    onSetRepeat = indicatorViewModel::setRepeat,
                                )
                            }
                            item(key = "zerodha-alerts") {
                                com.abhinavxt.newsforge.ui.kite.KiteAlertsCard(app.kiteRepository, detail.symbol, symbolState.quote?.ltp ?: symbolChart.price?.last, onLogin = logInToZerodha)
                            }
                        },
                        companyItems = {
                            item(key = "links") {
                                com.abhinavxt.newsforge.ui.symbol.ToolChips(
                                    listOf(
                                        "Materials, deals and partners" to { open(Detail.Web(detail.symbol)) },
                                        "Others in its industry" to { open(Detail.Peers(detail.symbol)) },
                                    ),
                                )
                            }
                            item(key = "indices") { com.abhinavxt.newsforge.ui.research.IndexLine(detail.symbol, exchangeLive?.indices) }
                            report?.let {
                                accountItems(it, { open(Detail.Accounts(detail.symbol)) }) { open(Detail.Documents(detail.symbol)) }
                            }
                            segmentItems(segmentBook[detail.symbol].orEmpty()) { app.segmentRepository.ensure(detail.symbol) }
                            item(key = "insights") { com.abhinavxt.newsforge.ui.research.StockInsights(detail.symbol, report?.fundamentals, app) }
                            item(key = "earnings-call") {
                                val key by app.assistantRepository.apiKey.collectAsStateWithLifecycle()
                                com.abhinavxt.newsforge.ui.symbol.EarningsCallCard(detail.symbol, app.earningsCallRepository, key.isNotBlank()) { openFile(it, "${detail.symbol} earnings call", detail.symbol) }
                            }
                        },
                    )
                }

                is Detail.Reader -> {
                    val readerViewModel: ReaderViewModel = viewModel(
                        key = "reader-${detail.url}",
                        factory = ReaderViewModel.factory(readerDeps, detail.url),
                    )
                    val readerState by readerViewModel.uiState.collectAsStateWithLifecycle()
                    val readerContext by readerViewModel.context.collectAsStateWithLifecycle()
                    val readerSettings by readerViewModel.settings.collectAsStateWithLifecycle()
                    val offline by readerViewModel.offline.collectAsStateWithLifecycle()
                    val ready = state as? FeedUiState.Ready
                    val article = ((readerState as? ReaderUiState.Done)?.result as? ReaderResult.Ready)?.article
                    ReaderScreen(
                        url = detail.url,
                        state = readerState,
                        context = readerContext,
                        settings = readerSettings,
                        offline = offline,
                        prices = ready?.prices ?: PriceBook(),
                        nowMillis = ready?.nowMillis ?: System.currentTimeMillis(),
                        onOpenInBrowser = { target -> Links.open(context, target) },
                        onOpenPdf = { target ->
                            val back = Nav.pop(nav) ?: nav
                            nav = Nav.push(back, Detail.Filing(target, readerContext.story?.title))
                        },
                        onShare = { article ->
                            val link = article?.url ?: detail.url
                            Share.text(
                                context,
                                article?.let { "${it.title}\n$link" } ?: link,
                                subject = article?.title,
                            )
                        },
                        onToggleSave = readerViewModel::toggleSaved,
                        onOpenSymbol = pushSymbol,
                        onOpenCoverage = openLink,
                        onSettingsChange = readerViewModel::updateSettings,
                        onPositionChange = readerViewModel::savePosition,
                        onRetry = readerViewModel::retry,
                        onListen = { article -> narrator.play(listOf(article.toListenItem())) },
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                    if (askingUrl == detail.url && article != null) {
                        ArticleAskSheet(
                            vm = viewModel(key = "article-ask-${detail.url}", factory = ArticleAskViewModel.factory(app, detail.url)),
                            article = article,
                            publishedAt = readerContext.story?.publishedAt,
                            onSetUp = {
                                askingUrl = null
                                open(Detail.Ask())
                            },
                            onDismiss = { askingUrl = null },
                        )
                    }
                }

                is Detail.Filing -> {
                    val filingViewModel: FilingViewModel = viewModel(key = "filing-${detail.url}", factory = FilingViewModel.factory(app, detail.url, detail.title))
                    val results by filingViewModel.results.collectAsStateWithLifecycle()
                    var figures by remember(detail.url) { mutableStateOf<String?>(null) }
                    LaunchedEffect(detail.url, results) {
                        val symbol = detail.symbol?.takeIf { results } ?: return@LaunchedEffect
                        runCatching { app.resultsRepository.load() }
                        val page = withContext(Dispatchers.IO) { researchRepository.cachedFundamentals(symbol, Long.MAX_VALUE) }
                        app.resultsRepository.book.collect { book ->
                            figures = FilingFigures.line(detail.url, detail.title, book[symbol.uppercase()].orEmpty(), results)
                                ?: page?.let { FilingFigures.lineFromPage(detail.url, detail.title, it, results) }
                        }
                    }
                    FilingScreen(
                        vm = filingViewModel,
                        title = detail.title,
                        subtitle = listOfNotNull(detail.symbol, FilingLinks.host(detail.url).removePrefix("www.")).joinToString(" · "),
                        figures = figures,
                        closer = app.appScope,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                        onShare = { ready -> Share.pdf(context, ready.file, detail.title ?: detail.symbol ?: "document") },
                        onOpenInBrowser = { Links.open(context, detail.url) },
                    )
                    val ready = filingViewModel.uiState.collectAsStateWithLifecycle().value as? FilingState.Ready
                    if (askingUrl == detail.url && ready != null) {
                        FilingAskSheet(
                            vm = viewModel(key = "filing-ask-${detail.url}", factory = FilingAskViewModel.factory(app, detail.title, detail.symbol)),
                            title = detail.title,
                            results = results,
                            ready = ready,
                            onSetUp = {
                                askingUrl = null
                                open(Detail.Ask())
                            },
                            onDismiss = { askingUrl = null },
                        )
                    }
                }

                is Detail.CatchUp -> {
                    val ready = state as? FeedUiState.Ready
                    // Looked up live, so a save made on a card shows on it, but in the
                    // order captured at the start.
                    val byId = ready?.stories.orEmpty().associateBy { it.article.clusterId }
                    val queue = remember(catchUpIds, byId.isEmpty()) {
                        catchUpIds.mapNotNull { byId[it] }
                    }.map { byId[it.article.clusterId] ?: it }
                    CatchUpScreen(
                        stories = queue,
                        watchlist = ready?.watchlist.orEmpty(),
                        nowMillis = ready?.nowMillis ?: System.currentTimeMillis(),
                        prices = ready?.prices ?: PriceBook(),
                        onRead = { scored ->
                            feedViewModel.onStoryOpened(scored.article.clusterId)
                            openStoryOf(scored)
                        },
                        onMarkRead = { scored ->
                            feedViewModel.onStoryOpened(scored.article.clusterId)
                        },
                        onToggleSave = { scored ->
                            feedViewModel.toggleSaved(scored.article.id, !scored.article.saved)
                        },
                        onOpenSymbol = pushSymbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                        onMarkAllRead = {
                            feedViewModel.markAllRead(catchUpIds)
                            Nav.pop(nav)?.let { nav = it }
                        },
                        onListen = listenTo,
                        listeningId = listening.current?.clusterId
                            ?.takeIf { listening.active },
                    )
                }

                is Detail.Sectors -> {
                    val sectors by feedViewModel.sectorState.collectAsStateWithLifecycle()
                    SectorsScreen(
                        state = sectors,
                        // Tapping a sector is a request to see it, which is the feed
                        // narrowed rather than a third list of the same stories. Popping
                        // first means back from the filtered feed leaves the filter
                        // behind rather than returning to the summary with it applied.
                        onOpenSector = { sector ->
                            feedViewModel.setSector(sector)
                            Nav.pop(nav)?.let { nav = it }
                        },
                        onOpenSymbol = pushSymbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Board -> {
                    val boardViewModel: BoardViewModel = viewModel(
                        factory = BoardViewModel.factory(app.boardRepository, app.kiteRepository, repository),
                    )
                    val board by boardViewModel.uiState.collectAsStateWithLifecycle()
                    // Each time it comes on screen, including back from signing in.
                    LaunchedEffect(Unit) { boardViewModel.onShown() }
                    BoardScreen(
                        state = board,
                        onRefresh = boardViewModel::refresh,
                        onOpenSymbol = pushSymbol,
                        hasKeys = app.kiteRepository.hasKeys,
                        onOpenZerodha = logInToZerodha,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Scans -> {
                    val scansViewModel: com.abhinavxt.newsforge.ui.scan.ScansViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.scan.ScansViewModel.factory(
                            news = repository,
                            quotes = quoteRepository,
                            volumes = volumeHistoryRepository,
                            candles = candleRepository,
                            market = marketDataRepository,
                            preferences = scanPreferences,
                            tracked = tradingPreferences.tracked,
                            facts = app.factsRepository,
                            events = app::priceEventsNow,
                            heldEvents = app.priceEventRepository::held,
                            offline = app.offline,
                            finishEdits = { app.appScope.launch { app.finishScanEdits() } },
                            eventsArrived = app.priceEventRepository.written,
                            files = app.scanFiles,
                            zerodha = { app.kiteRepository.hasHistory },
                            unmetered = app.unmetered,
                            columns = app.columnChoices,
                            lists = app.namedLists,
                        ),
                    )
                    // The saved scan this entry shows, kept with it: chosen again after a kill, and replaced by whatever the reader picks next.
                    var scan by rememberSaveable { mutableStateOf(detail.scan) }
                    LaunchedEffect(Unit) {
                        scan?.let { id ->
                            scansViewModel.select(id)
                            scansViewModel.selectedRule.collect { scan = it }
                        }
                    }
                    LaunchedEffect(openScan) {
                        if (openScan != null) {
                            scansViewModel.select(openScan.ruleId)
                            visiting = openScan.list
                            onScanConsumed()
                        }
                    }
                    LaunchedEffect(visiting) { scansViewModel.visit(visiting) }
                    LaunchedEffect(Unit) { scansViewModel.warmListWhileShown() }
                    val scans by scansViewModel.uiState.collectAsStateWithLifecycle()
                    val preview by scansViewModel.previewCount.collectAsStateWithLifecycle()
                    val choices by scansViewModel.choices.collectAsStateWithLifecycle()
                    val table by scansViewModel.table.collectAsStateWithLifecycle()
                    val grouped by scansViewModel.grouped.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.scan.ScansScreen(
                        state = scans,
                        choices = choices,
                        table = table,
                        onSetTable = scansViewModel::setTable,
                        grouped = grouped,
                        onGroup = scansViewModel::setGrouped,
                        onSort = scansViewModel::setSort,
                        onSetColumns = scansViewModel::setColumns,
                        onSelectRule = scansViewModel::select,
                        onExplain = scansViewModel::explain,
                        onSetUniverse = { visiting = null; scansViewModel.setUniverse(it) },
                        onSetNamedList = { visiting = null; scansViewModel.setNamedList(it) },
                        onAddPipe = scansViewModel::addPipe,
                        onUpdatePipe = scansViewModel::updatePipe,
                        onRenamePipe = scansViewModel::renamePipe,
                        onDuplicatePipe = scansViewModel::duplicatePipe,
                        onRemovePipe = scansViewModel::removePipe,
                        onRestorePipe = scansViewModel::restorePipe,
                        onSetAlert = scansViewModel::setAlert,
                        onRemoveAlert = scansViewModel::removeAlert,
                        previewCount = preview,
                        liveScanAlerts = tradingPreferences.settings.collectAsStateWithLifecycle().value.liveScanAlerts,
                        alertsEnabled = alertsEnabled,
                        onPreview = scansViewModel::preview,
                        loadGroups = scansViewModel::heldGroups,
                        onLoadOptions = scansViewModel::loadOptions,
                        onSetMorningDigest = scansViewModel::setMorningDigest,
                        onSetCloseDigest = scansViewModel::setCloseDigest,
                        onSetPaperTrade = scansViewModel::setPaperTrade,
                        onOpenSymbol = pushSymbol,
                        onBack = ::leave,
                        onLoadRest = scansViewModel::loadRest,
                        onLoadNow = scansViewModel::tryLoadNow,
                        onOpenFeeds = { open(Detail.Feeds) },
                    )
                }

                is Detail.Today -> {
                    val todayViewModel: com.abhinavxt.newsforge.ui.today.TodayViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.today.TodayViewModel.factory(
                            news = repository,
                            quotes = quoteRepository,
                            candles = candleRepository,
                            market = marketDataRepository,
                            trading = tradingPreferences,
                        ),
                    )
                    val today by todayViewModel.uiState.collectAsStateWithLifecycle()
                    val globalCues by marketExtrasRepository.globalCues().collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { runCatching { marketExtrasRepository.refreshGlobal() } }
                    com.abhinavxt.newsforge.ui.today.TodayScreen(
                        state = today,
                        onRefresh = todayViewModel::refresh,
                        onOpenSymbol = pushSymbol,
                        onOpenJournal = { open(Detail.Journal) },
                        onSetRisk = todayViewModel::setRisk,
                        onSetMaxCapital = todayViewModel::setMaxCapital,
                        onSetLiveScanAlerts = todayViewModel::setLiveScanAlerts,
                        onSetRangeBreakAlerts = todayViewModel::setRangeBreakAlerts,
                        onSetPreOpenAlert = todayViewModel::setPreOpenAlert,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                        extraItems = {
                            item(key = "morning-brief") {
                                com.abhinavxt.newsforge.ui.components.TonalButton(
                                    "Morning brief: what to focus on", { open(Detail.MorningBrief) },
                                    Modifier.fillMaxWidth().padding(horizontal = com.abhinavxt.newsforge.ui.components.ScreenGutter, vertical = 4.dp),
                                    icon = R.drawable.ic_today,
                                )
                            }
                            globalCueItems(globalCues)
                        },
                    )
                }

                is Detail.Documents -> com.abhinavxt.newsforge.ui.research.DocumentsScreen(
                    research = researchRepository,
                    extras = app.marketExtrasRepository,
                    symbol = detail.symbol,
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                    onCompany = { toCompany(detail.symbol) },
                    start = if (detail.announcements) com.abhinavxt.newsforge.core.research.DocumentKind.ANNOUNCEMENT
                    else com.abhinavxt.newsforge.core.research.DocumentKind.ANNUAL_REPORT,
                )

                is Detail.Accounts -> com.abhinavxt.newsforge.ui.research.AccountsScreen(
                    research = researchRepository,
                    symbol = detail.symbol,
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                    onCompany = { toCompany(detail.symbol) },
                )

                is Detail.Research -> {
                    val researchViewModel: com.abhinavxt.newsforge.ui.research.ResearchViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.research.ResearchViewModel.factory(
                            symbol = null,
                            research = researchRepository,
                            market = marketDataRepository,
                            candles = candleRepository,
                            quotes = quoteRepository,
                            strength = strengthRepository,
                        ),
                    )
                    com.abhinavxt.newsforge.ui.research.ResearchScreen(
                        state = researchViewModel.uiState.collectAsStateWithLifecycle().value,
                        tuning = backtestRepository.tuning.collectAsStateWithLifecycle().value,
                        onQueryChange = researchViewModel::setQuery,
                        app = app,
                        onOpen = ::open,
                        onScoreMarket = researchViewModel::scoreMarket,
                        onBack = ::leave,
                    )
                }

                is Detail.Changes -> com.abhinavxt.newsforge.ui.research.ChangesScreen(
                    app = app,
                    onOpen = { symbol, tab -> open(Detail.Symbol(symbol, tab)) },
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                )

                is Detail.Notes -> com.abhinavxt.newsforge.ui.research.NotesScreen(
                    app = app,
                    onOpenNote = { open(Detail.Note(it)) },
                    onOpenSymbol = pushSymbol,
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                )

                is Detail.Words -> com.abhinavxt.newsforge.ui.alerts.WordAlertsScreen(
                    app = app,
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                )

                is Detail.Note -> com.abhinavxt.newsforge.ui.research.NoteScreen(
                    app = app,
                    symbol = detail.symbol,
                    onOpenSymbol = pushSymbol,
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                )

                is Detail.Rankings -> {
                    val rankingViewModel: com.abhinavxt.newsforge.ui.research.RankingViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.research.RankingViewModel.factory(
                            research = researchRepository,
                            market = marketDataRepository,
                            candles = candleRepository,
                            quotes = quoteRepository,
                            news = repository,
                            strengths = strengthRepository,
                        ),
                    )
                    val ranking by rankingViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.research.RankingScreen(
                        state = ranking,
                        onSetUniverse = rankingViewModel::setUniverse,
                        onSetHorizon = rankingViewModel::setHorizon,
                        onSetByStrength = rankingViewModel::setByStrength,
                        onRerun = rankingViewModel::run,
                        onOpenResearch = pushSymbol,
                        onOpenSearch = { open(Detail.Research) },
                        onBack = ::leave,
                    )
                }

                is Detail.Ipos -> {
                    val ipoBoardViewModel: com.abhinavxt.newsforge.ui.ipo.IpoBoardViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.ipo.IpoBoardViewModel.factory(ipoRepository),
                    )
                    val ipoBoard by ipoBoardViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.ipo.IpoBoardScreen(
                        state = ipoBoard,
                        onRefresh = { ipoBoardViewModel.refresh() },
                        onSetFilter = ipoBoardViewModel::setFilter,
                        onSetTab = ipoBoardViewModel::setTab,
                        onOpenIpo = { row -> open(Detail.Ipo(row.id, row.name)) },
                        // Google News redirects are for the browser, not the reader.
                        onOpenLink = { link ->
                            if (link.contains("news.google.com")) Links.open(context, link) else openLink(link)
                        },
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Ipo -> {
                    val ipoViewModel: com.abhinavxt.newsforge.ui.ipo.IpoDetailViewModel = viewModel(
                        key = "ipo-${detail.id}",
                        factory = com.abhinavxt.newsforge.ui.ipo.IpoDetailViewModel.factory(
                            detail.id, detail.name, ipoRepository,
                        ),
                    )
                    val ipo by ipoViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.ipo.IpoDetailScreen(
                        state = ipo,
                        onRefresh = ipoViewModel::refresh,
                        onOpenLink = { link ->
                            val external = link.contains("news.google.com") ||
                                FilingLinks.kind(link) != LinkKind.PDF && (link.contains("sebi.gov.in") || link.contains("investorgain.com"))
                            if (external) Links.open(context, link) else openLink(link)
                        },
                        onOpenSymbol = pushSymbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Tools -> {
                    val cues by marketExtrasRepository.globalCues().collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { runCatching { marketExtrasRepository.refreshGlobal() } }
                    com.abhinavxt.newsforge.ui.tools.ToolsScreen(
                        cues = cues,
                        recentNames = appearancePreferences.recentTools,
                        onOpen = { tool ->
                            appearancePreferences.recentTools =
                                com.abhinavxt.newsforge.ui.tools.withRecent(appearancePreferences.recentTools, tool)
                            val next = when (tool) {
                                com.abhinavxt.newsforge.ui.tools.Tool.OPTIONS -> Detail.Options()
                                com.abhinavxt.newsforge.ui.tools.Tool.HEATMAP -> Detail.Heatmap
                                com.abhinavxt.newsforge.ui.tools.Tool.COMPARE -> Detail.Compare()
                                com.abhinavxt.newsforge.ui.tools.Tool.EARNINGS -> Detail.Earnings
                                com.abhinavxt.newsforge.ui.tools.Tool.INSIDERS -> Detail.Insiders
                                com.abhinavxt.newsforge.ui.tools.Tool.INVESTORS -> Detail.Investors
                                com.abhinavxt.newsforge.ui.tools.Tool.FUNDS -> Detail.Funds
                                com.abhinavxt.newsforge.ui.tools.Tool.STRENGTH -> Detail.Rankings
                                com.abhinavxt.newsforge.ui.tools.Tool.CHANGES -> Detail.Changes
                                com.abhinavxt.newsforge.ui.tools.Tool.NOTES -> Detail.Notes
                                com.abhinavxt.newsforge.ui.tools.Tool.WORDS -> Detail.Words
                                com.abhinavxt.newsforge.ui.tools.Tool.LISTS -> Detail.Lists()
                                com.abhinavxt.newsforge.ui.tools.Tool.SCORE_CHECK -> Detail.ScoreCheck
                                com.abhinavxt.newsforge.ui.tools.Tool.BACKTEST -> Detail.Backtest
                                com.abhinavxt.newsforge.ui.tools.Tool.HOLDINGS -> Detail.Holdings
                                com.abhinavxt.newsforge.ui.tools.Tool.LEARN -> Detail.Learn
                                com.abhinavxt.newsforge.ui.tools.Tool.IPOS -> Detail.Ipos
                                com.abhinavxt.newsforge.ui.tools.Tool.ASK -> Detail.Ask()
                                com.abhinavxt.newsforge.ui.tools.Tool.STRATEGY -> Detail.StrategyLab()
                                com.abhinavxt.newsforge.ui.tools.Tool.VALUE -> Detail.Value
                                com.abhinavxt.newsforge.ui.tools.Tool.DELIVERY -> Detail.Delivery
                                com.abhinavxt.newsforge.ui.tools.Tool.KITE -> Detail.Kite
                                com.abhinavxt.newsforge.ui.tools.Tool.FUND_XRAY -> Detail.FundXray
                                com.abhinavxt.newsforge.ui.tools.Tool.SWINGS -> Detail.Swings
                                com.abhinavxt.newsforge.ui.tools.Tool.BRIEF -> Detail.MorningBrief
                                com.abhinavxt.newsforge.ui.tools.Tool.PORTFOLIO -> Detail.Portfolio
                                com.abhinavxt.newsforge.ui.tools.Tool.FLOWS -> Detail.Flows
                                com.abhinavxt.newsforge.ui.tools.Tool.WEB -> Detail.Web()
                                com.abhinavxt.newsforge.ui.tools.Tool.REPLAY -> Detail.Replay
                                com.abhinavxt.newsforge.ui.tools.Tool.PAPER -> Detail.Paper()
                                com.abhinavxt.newsforge.ui.tools.Tool.AUTO_TRADER -> Detail.AutoTrader
                            }
                            open(next)
                        },
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Options -> {
                    val optionsViewModel: com.abhinavxt.newsforge.ui.options.OptionsViewModel = viewModel(
                        key = "options-${detail.symbol}",
                        factory = com.abhinavxt.newsforge.ui.options.OptionsViewModel.factory(detail.symbol, marketDataRepository, app.ivRepository),
                    )
                    val options by optionsViewModel.uiState.collectAsStateWithLifecycle()
                    LaunchedEffect(options.symbol) { shownSymbols[detail] = options.symbol }
                    com.abhinavxt.newsforge.ui.options.OptionsScreen(
                        state = options,
                        onSetSymbol = optionsViewModel::setSymbol,
                        onSetExpiry = optionsViewModel::setExpiry,
                        onSetTab = optionsViewModel::setTab,
                        onAddLeg = optionsViewModel::addLeg,
                        onChangeLots = optionsViewModel::changeLots,
                        onRemoveLeg = optionsViewModel::removeLeg,
                        onClearLegs = optionsViewModel::clearLegs,
                        onPreset = optionsViewModel::applyPreset,
                        onSetLot = optionsViewModel::setLot,
                        onRefresh = optionsViewModel::refresh,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Heatmap -> {
                    val heatmapViewModel: com.abhinavxt.newsforge.ui.heatmap.HeatmapViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.heatmap.HeatmapViewModel.factory(marketDataRepository, repository),
                    )
                    val heat by heatmapViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.heatmap.HeatmapScreen(
                        state = heat,
                        onSetUniverse = heatmapViewModel::setUniverse,
                        onToggleGrouped = heatmapViewModel::toggleGrouped,
                        onRefresh = heatmapViewModel::load,
                        onOpenSymbol = pushSymbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Compare -> {
                    val compareViewModel: com.abhinavxt.newsforge.ui.compare.CompareViewModel = viewModel(
                        key = "compare-" + detail.symbols.joinToString(","),
                        factory = com.abhinavxt.newsforge.ui.compare.CompareViewModel.factory(
                            detail.symbols, candleRepository, marketDataRepository,
                        ),
                    )
                    val compare by compareViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.compare.CompareScreen(
                        state = compare,
                        onAdd = compareViewModel::add,
                        onRemove = compareViewModel::remove,
                        onSetRange = compareViewModel::setRange,
                        onOpenSymbol = pushSymbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Earnings -> {
                    val earningsViewModel: com.abhinavxt.newsforge.ui.earnings.EarningsViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.earnings.EarningsViewModel.factory(
                            repository, candleRepository, quoteRepository, researchRepository,
                        ),
                    )
                    val earnings by earningsViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.earnings.EarningsScreen(
                        state = earnings,
                        onRefresh = earningsViewModel::refresh,
                        onOpenSymbol = pushSymbol,
                        onOpenLink = openLink,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Investors -> com.abhinavxt.newsforge.ui.investors.BigInvestorsScreen(
                    repository = app.shareholderRepository,
                    followed = app.followedInvestors,
                    nifty500 = { marketDataRepository.members("NIFTY 500") },
                    onOpenSymbol = pushSymbol,
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                )

                is Detail.Lists -> com.abhinavxt.newsforge.ui.lists.ListsScreen(
                    store = app.namedLists,
                    onOpenSymbol = pushSymbol,
                    onBack = ::leave,
                    openOn = detail.id,
                )

                is Detail.Insiders -> {
                    val insidersViewModel: com.abhinavxt.newsforge.ui.insiders.InsidersViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.insiders.InsidersViewModel.factory(marketExtrasRepository, repository),
                    )
                    val insiders by insidersViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.insiders.InsidersScreen(
                        state = insiders,
                        onSetTab = insidersViewModel::setTab,
                        onToggleAllMarket = insidersViewModel::toggleAllMarket,
                        onRefresh = insidersViewModel::refresh,
                        onOpenSymbol = pushSymbol,
                        // Filings are HTML and zip files on NSE's archive: the browser handles both.
                        onOpenLink = { openFile(it, null, null) },
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Learn -> {
                    com.abhinavxt.newsforge.ui.learn.LearnScreen(onBack = { Nav.pop(nav)?.let { nav = it } })
                }

                is Detail.ScoreCheck -> {
                    val scoreCheckViewModel: com.abhinavxt.newsforge.ui.research.ScoreCheckViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.research.ScoreCheckViewModel.factory(strengthRepository, backtestRepository),
                    )
                    val check by scoreCheckViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.research.ScoreCheckScreen(
                        state = check,
                        onRefresh = scoreCheckViewModel::refresh,
                        onClear = scoreCheckViewModel::clear,
                        onSetLearning = scoreCheckViewModel::setLearning,
                        onOpenRankings = { open(Detail.Rankings) },
                        onOpenBacktest = { open(Detail.Backtest) },
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Backtest -> {
                    val backtestViewModel: com.abhinavxt.newsforge.ui.research.BacktestViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.research.BacktestViewModel.factory(backtestRepository),
                    )
                    val backtest by backtestViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.research.BacktestScreen(
                        state = backtest,
                        vm = backtestViewModel,
                        onOpenSymbol = pushSymbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Ask -> {
                    val askViewModel: com.abhinavxt.newsforge.ui.ask.AskViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.ask.AskViewModel.factory(app),
                    )
                    val askState by askViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.ask.AskScreen(
                        state = askState,
                        vm = askViewModel,
                        symbol = detail.symbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                        draft = askDraft,
                        onDraftTaken = { askDraft = null },
                    )
                }

                is Detail.Portfolio -> com.abhinavxt.newsforge.ui.portfolio.PortfolioScreen(
                    app = app,
                    onOpenSymbol = { open(Detail.Symbol(it)) },
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                )

                is Detail.Web -> if (detail.symbol.isBlank()) {
                    com.abhinavxt.newsforge.ui.links.StockWebSearchScreen(
                        search = { symbolDirectory.search(it, 12) },
                        alerts = app.alertPreferences.linkAlerts,
                        onSetAlerts = { app.alertPreferences.linkAlerts = it },
                        onOpenMaterial = { open(Detail.MaterialUsers(it.name)) },
                        onOpen = { open(Detail.Web(it)) },
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                } else {
                    val webViewModel: com.abhinavxt.newsforge.ui.links.StockWebViewModel = viewModel(
                        key = "web-${detail.symbol}",
                        factory = com.abhinavxt.newsforge.ui.links.StockWebViewModel.factory(app.stockWebRepository, detail.symbol),
                    )
                    val webState by webViewModel.state.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.links.StockWebScreen(
                        symbol = detail.symbol,
                        state = webState,
                        onRefresh = webViewModel::refresh,
                        onOpenWeb = { open(Detail.Web(it)) },
                        onOpenMaterial = { open(Detail.MaterialUsers(it.name)) },
                        onOpenPeers = { open(Detail.Peers(detail.symbol)) },
                        onOpenSymbol = pushSymbol,
                        // Google News links are redirects the reader cannot follow.
                        onOpenLink = { link ->
                            if (link.contains("news.google.com")) Links.open(context, link) else openLink(link)
                        },
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.MaterialUsers -> {
                    val material = com.abhinavxt.newsforge.core.links.Material.entries.firstOrNull { it.name == detail.material }
                    if (material != null) {
                        com.abhinavxt.newsforge.ui.links.MaterialUsersScreen(
                            material, app.stockWebRepository,
                            onOpenWeb = { open(Detail.Web(it)) },
                            onBack = { Nav.pop(nav)?.let { nav = it } },
                        )
                    }
                }

                is Detail.Peers -> com.abhinavxt.newsforge.ui.links.PeersScreen(
                    detail.symbol, app.stockWebRepository,
                    figures = viewModel(
                        key = "peers-${detail.symbol}",
                        factory = com.abhinavxt.newsforge.ui.links.PeerFiguresViewModel.factory(app.researchRepository, detail.symbol),
                    ),
                    onOpenWeb = { open(Detail.Web(it)) },
                    onOpenSymbol = pushSymbol,
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                )

                is Detail.Chart -> com.abhinavxt.newsforge.ui.chart.FullChartScreen(
                    detail.symbol, symbolModel(detail.symbol), chartPreferences,
                    marks = com.abhinavxt.newsforge.core.plan.ChartMark.of(
                        detail.symbol,
                        tradingPreferences.journal.collectAsStateWithLifecycle().value,
                        app.paperRepository.book.collectAsStateWithLifecycle().value.second,
                    ),
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                )

                is Detail.MorningBrief -> com.abhinavxt.newsforge.ui.brief.MorningBriefScreen(
                    model = viewModel(
                        factory = com.abhinavxt.newsforge.ui.brief.MorningBriefViewModel.factory(app.morningBriefRepository, app.assistantRepository),
                    ),
                    onOpenResearch = pushSymbol,
                    onOpenLink = { link -> if (link.contains("news.google.com")) Links.open(context, link) else openLink(link) },
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                )

                is Detail.WeeklyReview -> com.abhinavxt.newsforge.ui.review.WeeklyReviewScreen(
                    model = viewModel(
                        factory = com.abhinavxt.newsforge.ui.review.WeeklyReviewViewModel.factory(app.weeklyReviewRepository),
                    ),
                    onOpenSymbol = pushSymbol,
                    onBack = ::leave,
                )

                is Detail.Swings -> {
                    val swingsViewModel: com.abhinavxt.newsforge.ui.scan.SwingsViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.scan.SwingsViewModel.factory(app),
                    )
                    val swings by swingsViewModel.state.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.scan.SwingsScreen(
                        state = swings,
                        onRefresh = swingsViewModel::refresh,
                        onOpenResearch = pushSymbol,
                        onOpenLink = { link -> if (link.contains("news.google.com")) Links.open(context, link) else openLink(link) },
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.StrategyLab -> com.abhinavxt.newsforge.ui.strategy.StrategyLabScreen(
                    viewModel(key = "strategy-${detail.symbol}", factory = com.abhinavxt.newsforge.ui.strategy.StrategyLabViewModel.factory(app.strategyRepository, backtestRepository, app.factsRepository, com.abhinavxt.newsforge.data.desk.DeskLookup(app)::held)),
                    app.strategyRepository, onOpenSymbol = pushSymbol, onBack = { Nav.pop(nav)?.let { nav = it } }, startSymbol = detail.symbol,
                    onShowing = { shownSymbols[detail] = it },
                )

                is Detail.Value -> com.abhinavxt.newsforge.ui.value.ValueScreen(app, onOpenSymbol = pushSymbol, onBack = { Nav.pop(nav)?.let { nav = it } })

                is Detail.Delivery -> com.abhinavxt.newsforge.ui.value.DeliveryScreen(app, onOpenSymbol = pushSymbol, onBack = { Nav.pop(nav)?.let { nav = it } })

                is Detail.ZerodhaLogin -> com.abhinavxt.newsforge.ui.kite.ZerodhaLoginScreen(
                    kite = app.kiteRepository,
                    onLoggedIn = {
                        android.widget.Toast.makeText(context, "Logged in to Zerodha for today", android.widget.Toast.LENGTH_SHORT).show()
                        app.notifier.cancelLoginReminder()
                        if (nav.current == Detail.ZerodhaLogin) Nav.pop(nav)?.let { nav = it }
                    },
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                )

                is Detail.Kite -> {
                    val live by quoteRepository.quotes().collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.kite.KiteScreen(app.kiteRepository, candleRepository, app.indicatorAlertRepository, live, onOpenSymbol = pushSymbol, onLogin = logInToZerodha, onBack = { Nav.pop(nav)?.let { nav = it } })
                }

                is Detail.FundXray -> com.abhinavxt.newsforge.ui.funds.FundXrayScreen(app, onBack = { Nav.pop(nav)?.let { nav = it } })

                is Detail.Replay -> com.abhinavxt.newsforge.ui.paper.ReplayScreen(app, onBack = { Nav.pop(nav)?.let { nav = it } })

                is Detail.Flows -> {
                    val flowsViewModel: com.abhinavxt.newsforge.ui.flows.FlowsViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.flows.FlowsViewModel.factory(app.flowsRepository),
                    )
                    val flowsState by flowsViewModel.state.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.flows.FlowsScreen(
                        state = flowsState,
                        onRefresh = { flowsViewModel.refresh() },
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.AutoTrader -> {
                    val trader = app.autoTrader
                    val page by trader.page.collectAsStateWithLifecycle()
                    // In the app's scope, so leaving the page does not stop what was asked.
                    val actions = remember(trader) {
                        fun run(block: suspend () -> Unit): suspend () -> Unit = { app.appScope.launch { block() }.join() }
                        com.abhinavxt.newsforge.ui.auto.AutoActions(
                            start = { s -> run { trader.start(s) }() },
                            change = { s -> run { trader.change(s) }() },
                            setPaused = { on -> run { trader.setPaused(on) }() },
                            learnAgain = run { trader.learnAgain() },
                            reset = run { trader.reset() },
                            undoReset = run { trader.undoReset() },
                        )
                    }
                    LaunchedEffect(Unit) { app.appScope.launch { trader.tick() } }
                    com.abhinavxt.newsforge.ui.auto.AutoTraderScreen(
                        page = page,
                        actions = actions,
                        onOpenSymbol = pushSymbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Paper -> com.abhinavxt.newsforge.ui.paper.PaperScreen(
                    app = app,
                    onOpenSymbol = { open(Detail.Symbol(it)) },
                    onBack = { Nav.pop(nav)?.let { nav = it } },
                    startSymbol = detail.symbol,
                    startPlan = detail.plan,
                )

                is Detail.Holdings -> HoldingsRoute(pushSymbol, onBack = { Nav.pop(nav)?.let { nav = it } })

                is Detail.Settings -> {
                    // The same instances the Desk tab and the Feeds screen use — view models
                    // are scoped to the activity.
                    val feedsViewModel: FeedManagerViewModel = viewModel(factory = feedsFactory)
                    val feedsState by feedsViewModel.uiState.collectAsStateWithLifecycle()
                    val deskViewModel: DeskViewModel = viewModel(
                        factory = DeskViewModel.factory(deskRepository, app.deskTerminal, deskPreferences, app.deskSuggestions, { app.deskShortcuts }, app.deskScheduling, app.deskAskSetup),
                    )
                    val deskState by deskViewModel.uiState.collectAsStateWithLifecycle()
                    SettingsScreen(
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                        appLock = app.appLock,
                        theme = ThemeState.current,
                        onSelectTheme = { theme ->
                            appearancePreferences.theme = theme
                            ThemeState.current = theme
                        },
                        mode = ThemeState.mode,
                        onSelectMode = { mode ->
                            appearancePreferences.mode = mode
                            ThemeState.mode = mode
                        },
                        textSize = appearancePreferences.textSize,
                        onSelectTextSize = { size ->
                            if (size != appearancePreferences.textSize) {
                                appearancePreferences.textSize = size
                                // MainActivity applies it as it is rebuilt.
                                activity?.recreate()
                            }
                        },
                        swipeStockTabs = appearancePreferences.swipeStockTabs.collectAsStateWithLifecycle().value,
                        onSetSwipeStockTabs = appearancePreferences::setSwipeStockTabs,
                        nowMillis = (state as? FeedUiState.Ready)?.nowMillis
                            ?: System.currentTimeMillis(),
                        alertsEnabled = alertsEnabled,
                        onToggleAlerts = { enabled ->
                            alertPreferences.enabled = enabled
                        },
                        loginReminder = loginReminder.takeIf { app.kiteRepository.hasKeys },
                        onToggleLoginReminder = { enabled ->
                            alertPreferences.loginReminder = enabled
                            loginReminder = enabled
                        },
                        resultsNotify = resultsNotify,
                        onToggleResultsNotify = { enabled ->
                            alertPreferences.resultsNotify = enabled
                            resultsNotify = enabled
                        },
                        weeklyNotify = weeklyNotify,
                        onToggleWeeklyNotify = { enabled ->
                            alertPreferences.weeklyNotify = enabled
                            weeklyNotify = enabled
                        },
                        sensitivity = sensitivity,
                        onSelectSensitivity = { level ->
                            alertPreferences.sensitivity = level
                            sensitivityName = level.name
                        },
                        quietHours = QuietHours(
                            enabled = quietEnabled,
                            from = LocalTime.ofSecondOfDay(quietFrom.toLong()),
                            until = LocalTime.ofSecondOfDay(quietUntil.toLong()),
                            digest = digestEnabled,
                        ),
                        onSetQuietHours = { quiet ->
                            alertPreferences.quietEnabled = quiet.enabled
                            alertPreferences.quietFrom = quiet.from
                            alertPreferences.quietUntil = quiet.until
                            alertPreferences.digestEnabled = quiet.digest
                            quietEnabled = quiet.enabled
                            quietFrom = quiet.from.toSecondOfDay()
                            quietUntil = quiet.until.toSecondOfDay()
                            digestEnabled = quiet.digest
                        },
                        watchEnabled = watchEnabled,
                        onToggleWatch = { enabled ->
                            watchPreferences.enabled = enabled
                            // Asked at the moment it is wanted, when the reason is
                            // obvious. Without it the watch only runs on days the
                            // app is open when a segment begins.
                            if (enabled && !BackgroundStart.isExempt(context)) {
                                BackgroundStart.request(context)
                            }
                            // Applied immediately rather than at next launch: a
                            // toggle that does nothing until restart reads as broken.
                            if (enabled) {
                                MarketWatchWorker.reschedule(context)
                            } else {
                                MarketWatchWorker.cancel(context)
                            }
                        },
                        recentCommands = deskState.recentCommands.size,
                        onClearRecentCommands = deskViewModel::clearRecentCommands,
                        feeds = feedsState,
                        onManageFeeds = { open(Detail.Feeds) },
                        onRemoveMute = feedsViewModel::removeMute,
                        onRefreshCompanyList = feedsViewModel::refreshCompanyList,
                        onExportTo = feedsViewModel::exportTo,
                        onImportFrom = feedsViewModel::importFrom,
                        onClearBackupMessage = feedsViewModel::clearBackupMessage,
                    )
                }

                is Detail.Feeds -> {
                    val feedsViewModel: FeedManagerViewModel = viewModel(factory = feedsFactory)
                    val feedsState by feedsViewModel.uiState.collectAsStateWithLifecycle()
                    FeedHealthScreen(
                        state = feedsState,
                        nowMillis = (state as? FeedUiState.Ready)?.nowMillis
                            ?: System.currentTimeMillis(),
                        onToggleFeed = feedsViewModel::setEnabled,
                        onSaveFeed = feedsViewModel::save,
                        onDeleteFeed = feedsViewModel::delete,
                        onResetFeed = feedsViewModel::reset,
                        onTestFeed = feedsViewModel::test,
                        onClearTest = feedsViewModel::clearTest,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Funds -> {
                    val fundsViewModel: com.abhinavxt.newsforge.ui.funds.FundsViewModel = viewModel(
                        factory = com.abhinavxt.newsforge.ui.funds.FundsViewModel.factory(marketExtrasRepository),
                    )
                    val funds by fundsViewModel.uiState.collectAsStateWithLifecycle()
                    com.abhinavxt.newsforge.ui.funds.FundsScreen(
                        state = funds,
                        onSetTab = fundsViewModel::setTab,
                        onQuery = fundsViewModel::setQuery,
                        onOpenFund = fundsViewModel::open,
                        onCloseFund = fundsViewModel::close,
                        onEtfFilter = fundsViewModel::setEtfFilter,
                        onEtfSort = fundsViewModel::setEtfSort,
                        onRefreshEtfs = fundsViewModel::loadEtfs,
                        onOpenCompany = { name ->
                            val clean = com.abhinavxt.newsforge.core.funds.FundHoldings.cleanName(name)
                            val match = symbolDirectory.search(clean, 10).firstOrNull { com.abhinavxt.newsforge.core.funds.FundHoldings.cleanName(it.name) == clean }
                            match?.let { pushSymbol(it.symbol) }
                            match != null
                        },
                        kept = app.fundHoldingsRepository.funds.collectAsStateWithLifecycle().value.keys.mapTo(HashSet()) { it.fund },
                        onKeep = { f -> app.fundHoldingsRepository.save(f.name, f.shares.map { com.abhinavxt.newsforge.core.funds.FundStake(it.name, null, it.percent) }) },
                        onOpenSymbol = pushSymbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                is Detail.Journal -> {
                    val journal by tradingPreferences.journal.collectAsStateWithLifecycle()
                    val exchangeQuotes by quoteRepository.quotes().collectAsStateWithLifecycle()
                    val openLogged = remember(journal) { journal.filter { it.open }.map { it.symbol }.toSet() }
                    LaunchedEffect(openLogged) {
                        while (openLogged.isNotEmpty()) {
                            runCatching { quoteRepository.refreshLive(openLogged) }
                            kotlinx.coroutines.delay(60_000)
                        }
                    }
                    val setupStats = remember(journal) { com.abhinavxt.newsforge.core.plan.Journal.stats(journal) }
                    val tracked by tradingPreferences.tracked.collectAsStateWithLifecycle()
                    val liveRecords by remember(tracked) {
                        candleRepository.dailySeries(tracked.map { it.symbol }.toSet())
                            .map { bars -> com.abhinavxt.newsforge.core.scan.SignalTracker.records(tracked, bars) }
                    }.collectAsStateWithLifecycle(emptyList())
                    val tradingSettings by tradingPreferences.settings.collectAsStateWithLifecycle()
                    val pairs by androidx.compose.runtime.produceState(emptyList<Triple<String, String, Double>>(), openLogged) {
                        value = if (openLogged.size < 2) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            val returns = openLogged.associateWith { s ->
                                val bars = runCatching { candleRepository.dailyBars(s, 260) }.getOrDefault(emptyList())
                                com.abhinavxt.newsforge.core.portfolio.Portfolio.returns(bars.map { (it.openTimeMillis + 19_800_000L) / 86_400_000L to it.close })
                            }
                            com.abhinavxt.newsforge.core.portfolio.Portfolio.pairs(returns, returns.values.flatMap { it.keys }.distinct())
                        }
                    }
                    com.abhinavxt.newsforge.ui.today.JournalScreen(
                        risk = remember(journal, tradingSettings, pairs) {
                            com.abhinavxt.newsforge.core.plan.OpenRisk.of(
                                journal, tradingSettings.totalCapital,
                                { com.abhinavxt.newsforge.core.tag.SeedSymbols.SECTORS.sectorOf(it)?.label }, pairs,
                            )
                        },
                        capital = tradingSettings.totalCapital,
                        onSetCapital = { rupees -> tradingPreferences.update { it.copy(totalCapital = rupees) } },
                        dayLossLimit = tradingSettings.dayLossLimit,
                        onSetDayLossLimit = { rupees -> tradingPreferences.update { it.copy(dayLossLimit = rupees) } },
                        entries = journal,
                        stats = setupStats,
                        quotes = exchangeQuotes,
                        report = remember(journal) { com.abhinavxt.newsforge.core.plan.JournalAnalytics.report(journal) },
                        comparisons = remember(setupStats, liveRecords) {
                            com.abhinavxt.newsforge.core.plan.JournalAnalytics.compare(setupStats, liveRecords)
                        },
                        onClose = { id, price -> tradingPreferences.closeTrade(id, price, System.currentTimeMillis()) },
                        onDelete = tradingPreferences::deleteTrade,
                        onRestore = tradingPreferences::putBackTrade,
                        onSetQuantity = tradingPreferences::setQuantity,
                        onSetMistakes = tradingPreferences::setMistakes,
                        onSetPlan = tradingPreferences::setPlan,
                        onOpenSymbol = pushSymbol,
                        onBack = { Nav.pop(nav)?.let { nav = it } },
                    )
                }

                null -> when (screen.tab) {
                    Tab.HOME -> com.abhinavxt.newsforge.ui.home.HomeRoute(
                        onOpenSettings = { open(Detail.Settings) },
                        onOpenStock = pushSymbol,
                        onOpenHoldings = { open(Detail.Holdings) },
                        onOpenZerodha = { open(Detail.Kite) },
                        onOpenPaper = { open(Detail.Paper()) },
                        onOpenIpo = { id, name -> open(Detail.Ipo(id, name)) },
                        onOpenIpos = { open(Detail.Ipos) },
                        onOpenCalendar = { nav = Nav.selectTab(nav, Tab.CALENDAR) },
                        onOpenScans = { open(Detail.Scans()) },
                        onOpenChart = { open(Detail.Chart(it)) },
                        onSignIn = logInToZerodha,
                        onOpenPin = { open(it) },
                        onOpenTab = { nav = Nav.selectTab(nav, it) },
                    )

                    Tab.NEWS -> FeedScreen(
                        state = state,
                        banner = { com.abhinavxt.newsforge.ui.kite.ZerodhaLoginCard(app.kiteRepository, alertPreferences, logInToZerodha) },
                        impacts = filingImpacts,
                        onOpenAsk = { open(Detail.Ask()) },
                        onOpenPortfolio = { open(Detail.Portfolio) },
                        symbolMatches = symbolMatches,
                        onOpenStory = openStory,
                        onMarkRead = { scored ->
                            feedViewModel.onStoryOpened(scored.article.clusterId)
                        },
                        onToggleRead = { scored ->
                            feedViewModel.setRead(
                                scored.article.clusterId,
                                !scored.article.read,
                            )
                        },
                        onShareStory = { scored ->
                            Share.text(
                                context,
                                StoryPresentation.shareText(scored.article),
                                subject = scored.article.title,
                            )
                        },
                        onToggleSave = { scored ->
                            feedViewModel.toggleSaved(scored.article.id, !scored.article.saved)
                        },
                        onSelectGroup = feedViewModel::selectGroup,
                        onOpenSectors = { open(Detail.Sectors) },
                        onOpenBoard = { open(Detail.Board) },
                        onOpenScans = { open(Detail.Scans()) },
                        onOpenToday = { open(Detail.Today) },
                        onOpenResearch = { open(Detail.Research) },
                        onOpenRankings = { open(Detail.Rankings) },
                        onOpenIpos = { open(Detail.Ipos) },
                        onOpenTools = { open(Detail.Tools) },
                        onToggleWatchlist = feedViewModel::toggleWatchlistOnly,
                        onToggleSymbol = feedViewModel::toggleWatchlist,
                        onSetTier = { symbol, tier ->
                            if (tier == null) {
                                feedViewModel.toggleWatchlist(symbol)
                            } else {
                                feedViewModel.setTier(symbol, tier)
                            }
                        },
                        onSelectSector = feedViewModel::setSector,
                        onMute = feedViewModel::mute,
                        onOpenSymbol = pushSymbol,
                        onCatchUp = { ids ->
                            catchUpIds = ids
                            open(Detail.CatchUp)
                        },
                        onQueryChange = feedViewModel::setQuery,
                        search = feedSearch,
                        onOpenSearch = feedViewModel::openSearch,
                        onCloseSearch = feedViewModel::closeSearch,
                        onToggleSaved = feedViewModel::toggleSavedOnly,
                        onToggleUnread = feedViewModel::toggleUnreadOnly,
                        onClearFilters = feedViewModel::clearFilters,
                        onToggleScreen = feedViewModel::toggleScreen,
                        onToggleList = feedViewModel::toggleList,
                        onSetMode = feedViewModel::setMode,
                        onRefresh = feedViewModel::refresh,
                    )

                    Tab.CALENDAR -> {
                        val calendarViewModel: CalendarViewModel =
                            viewModel(factory = CalendarViewModel.factory(repository))
                        val calendarState by calendarViewModel.uiState.collectAsStateWithLifecycle()
                        CalendarScreen(
                            state = calendarState,
                            onToggleFollowedOnly = calendarViewModel::toggleFollowedOnly,
                            onSelectSymbol = pushSymbol,
                            onOpenReview = { open(Detail.WeeklyReview) },
                        )
                    }

                    Tab.DESK -> {
                        val deskViewModel: DeskViewModel = viewModel(
                            factory = DeskViewModel.factory(deskRepository, app.deskTerminal, deskPreferences, app.deskSuggestions, { app.deskShortcuts }, app.deskScheduling, app.deskAskSetup),
                        )
                        val deskState by deskViewModel.uiState.collectAsStateWithLifecycle()

                        val deskSuggester by deskViewModel.suggester.collectAsStateWithLifecycle()

                        DeskScreen(
                            state = deskState,
                            suggester = deskSuggester,
                            onMarkAllRead = deskViewModel::markAllRead,
                            onSend = deskViewModel::send,
                            onCancel = deskViewModel::cancel,
                            onOpenSymbol = pushSymbol,
                            onOpenChart = { open(Detail.Chart(it)) },
                            onPaperTrade = { open(Detail.Paper(it)) },
                            onSetAlert = { symbol, kind, threshold ->
                                app.appScope.launch(Dispatchers.Main) {
                                    // Nothing on this tab lists alerts, so say that it was taken.
                                    val set = runCatching { app.priceAlertRepository.add(symbol, kind, threshold) }.isSuccess
                                    val said = if (set) "Alert set for $symbol" else "The alert could not be saved"
                                    android.widget.Toast.makeText(context, said, android.widget.Toast.LENGTH_SHORT).show()
                                }
                            },
                            lastPrice = { app.quoteRepository.quotes().value[it]?.ltp },
                            onFilter = deskViewModel::show,
                            onPin = deskViewModel::pin,
                            onUnpin = deskViewModel::unpin,
                            onMovePin = deskViewModel::movePin,
                            onPinsOpened = deskViewModel::forgetSaveFailure,
                            onAddSchedule = deskViewModel::addSchedule,
                            onChangeSchedule = deskViewModel::changeSchedule,
                            onSwitchSchedule = deskViewModel::switchSchedule,
                            onRemoveSchedule = deskViewModel::removeSchedule,
                            onAsk = {
                                askDraft = it
                                open(Detail.Ask())
                            },
                        )
                    }

                    Tab.PORTFOLIO -> HoldingsRoute(pushSymbol, onBack = null)

                }
            }
        } }
    }

    // Each screen is movable content of its own: going from the list pane to the only pane
    // and back keeps what it had on it, and its saved state is found again after a rotation
    // whichever pane it lands in.

    @Composable
    fun Pane(screen: Screen) {
        val stateKey = screenKey(screen.tab, screen.depth, screen.detail)
        val pane = remember(stateKey) {
            panesByKey.getOrPut(stateKey) {
                movableContentOf<Screen, @Composable (Screen) -> Unit> { shown, body ->
                    val key = screenKey(shown.tab, shown.depth, shown.detail)
                    // Declared before the provider, so it is disposed after the provider has saved.
                    DisposableEffect(key) {
                        composedScreens += key
                        onDispose {
                            composedScreens -= key
                            if (key !in nav.screenKeys()) {
                                screenStates.removeState(key)
                                panesByKey.remove(key)
                            }
                        }
                    }
                    screenStates.SaveableStateProvider(key) { body(shown) }
                }
            }
        }
        pane(screen) { ScreenBody(it) }
    }

    // The reader's own view model, so the bar knows whether there is an article to ask about.
    val articleReady = (nav.current as? Detail.Reader)?.let { page ->
        val reader: ReaderViewModel = viewModel(key = "reader-${page.url}", factory = ReaderViewModel.factory(readerDeps, page.url))
        val loaded by reader.uiState.collectAsStateWithLifecycle()
        (loaded as? ReaderUiState.Done)?.result is ReaderResult.Ready
    } == true
    val documentReady = (nav.current as? Detail.Filing)?.let { page ->
        val filing: FilingViewModel = viewModel(key = "filing-${page.url}", factory = FilingViewModel.factory(app, page.url, page.title))
        filing.uiState.collectAsStateWithLifecycle().value is FilingState.Ready
    } == true
    val onAsk = {
        when (val target = askTarget(nav.current, articleReady || documentReady, nav.current?.let(shownSymbols::get))) {
            AskTarget.Nothing -> Unit
            is AskTarget.Article -> askingUrl = target.url
            is AskTarget.Document -> askingUrl = target.url
            is AskTarget.Page -> nav = Nav.push(nav, Detail.Ask(target.symbol))
        }
    }

    val railShown = rail && nav.current !is Detail.Chart
    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (railShown) {
            NavRail(
                selected = nav.tab,
                onSelect = { tab -> nav = Nav.selectTab(nav, tab) },
                asking = nav.current is Detail.Ask,
                onAsk = onAsk,
            )
        }
        Scaffold(
            // Not on the chart: with no rail there, it has to pad for that side itself.
            modifier = if (railShown) Modifier.consumeWindowInsets(railInsets.only(WindowInsetsSides.Start)) else Modifier,
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                // With no dock under it, the player has to clear the navigation bar itself.
                Column(if (rail && listening.active) Modifier.navigationBarsPadding() else Modifier) {
                    ListenBar(
                        state = listening,
                        onToggle = narrator::toggle,
                        onNext = narrator::next,
                        onPrevious = narrator::previous,
                        onStop = narrator::stop,
                    )
                    if (!rail && nav.current !is Detail.Chart) {
                        NavDock(
                            selected = nav.tab,
                            onSelect = { tab -> nav = Nav.selectTab(nav, tab) },
                            asking = nav.current is Detail.Ask,
                            onAsk = onAsk,
                        )
                    }
                }
            },
        ) { padding ->
            val shown = sideBySide()
            val listScreen = shown?.let { (index, _) ->
                Screen(nav.tab, nav.stacks[nav.tab].orEmpty().getOrNull(index), index + 1)
            }
            val listKey by rememberUpdatedState(listScreen?.let { screenKey(it.tab, it.depth, it.detail) })
            Row(
                Modifier
                    .padding(padding)
                    // Declared as consumed, not merely applied. Everything below this asks the
                    // window for insets of its own — each screen's header, the Desk tab's command
                    // bar — and without this they get the full figure back and pad a second
                    // time for a system bar the container has already cleared. That is the
                    // doubled gap above every title, and it is also what would make the
                    // keyboard padding below overshoot by the height of the navigation bar
                    // instead of landing the composer on top of the keyboard.
                    .consumeWindowInsets(padding)
                    .fillMaxSize()
            ) {
                if (listScreen != null) {
                    val listWidth = maxOf(MIN_LIST_WIDTH, ((widthDp - RAIL_WIDTH_DP) * 2 / 5).dp)
                    Box(Modifier.width(listWidth).fillMaxHeight().clipToBounds()) { Pane(listScreen) }
                    // Back closes the detail beside a list before it unwinds anything inside
                    // the list, so this has to be added after the list's own handlers. Those
                    // are movable content, composed after the rest of the frame: hence a
                    // frame's wait. A stock or article page adds none of its own.
                    key(listKey) {
                        var listComposed by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { listComposed = true }
                        if (listComposed) BackHandler { Nav.pop(nav)?.let { nav = it } }
                    }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(Hairline))
                }
                AnimatedContent(
                    targetState = screen,
                    modifier = Modifier.weight(1f).fillMaxHeight().clipToBounds(),
                    // Keyed on where you are, not on the whole nav state: a change to some other
                    // tab's stack must not replay an animation on the screen being looked at.
                    // A string, because saved state is found again by this key's hash, and an enum's
                    // hash differs in the process that restores it.
                    contentKey = { screenKey(it.tab, it.depth, it.detail) },
                    transitionSpec = { screenTransition(initialState, targetState, listScreen != null) },
                    label = "screen",
                ) { screen ->
                    // Text and lists stop at a readable width; charts and tables take the window.
                    val capped = listKey == null && capsWidth(screen.tab, screen.detail)
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box((if (capped) Modifier.widthIn(max = MAX_CONTENT_WIDTH) else Modifier).fillMaxSize()) {
                            // A screen that has just moved to the list pane is not drawn twice.
                            if (screenKey(screen.tab, screen.depth, screen.detail) != listKey) Pane(screen)
                        }
                    }
                }
            }
        }
    }
}

private val MAX_CONTENT_WIDTH = 840.dp
private val MIN_LIST_WIDTH = 360.dp
/** Taken off the window before the list gets its share. */
private const val RAIL_WIDTH_DP = 80

/** Where the app is, reduced to what decides which screen is drawn. */
private data class Screen(val tab: Tab, val detail: Detail?, val depth: Int)

/**
 * Pushes slide in from the right and pops slide back out, the direction Android has
 * trained everyone to read as "deeper" and "back". Tab switches only fade: tabs are
 * siblings, and sliding between them would claim an order they do not have.
 */
private fun screenTransition(from: Screen, to: Screen, beside: Boolean): ContentTransform {
    if (from.tab != to.tab) {
        return (fadeIn(tween(220, delayMillis = 60)) + scaleIn(tween(220, delayMillis = 60), initialScale = 0.98f))
            .togetherWith(fadeOut(tween(90)))
    }
    // Another row picked from a list beside the detail comes in the way the first one did.
    val forward = to.depth > from.depth || (beside && to.depth == from.depth)
    val slide = tween<IntOffset>(300, easing = FastOutSlowInEasing)
    return if (forward) {
        (slideInHorizontally(slide) { it / 4 } + fadeIn(tween(220)))
            .togetherWith(slideOutHorizontally(slide) { -it / 8 } + fadeOut(tween(160)))
    } else {
        (slideInHorizontally(slide) { -it / 8 } + fadeIn(tween(220)))
            .togetherWith(slideOutHorizontally(slide) { it / 4 } + fadeOut(tween(160)))
    }
}

/**
 * The tab bar: a full-width strip on the page colour with a hairline along its top, the
 * way TickerForge and OrderBlock set theirs on a phone.
 *
 * The selected tab is lit in the accent and gets a short bar along the top edge that
 * grows in, so a change of tab is visible out of the corner of an eye without reading.
 */
@Composable
private fun NavDock(selected: Tab, onSelect: (Tab) -> Unit, asking: Boolean, onAsk: () -> Unit) {
    val density = LocalDensity.current
    // Six labels share one row: past this scale "Calendar" and "Portfolio" no longer fit.
    val cap = dockFontCap(LocalWindowInfo.current.containerSize.width / density.density, Tab.entries.size + 1, NAV_MAX_FONT_SCALE)
    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, cap))) {
        DockRow(selected, onSelect, asking, onAsk)
    }
}

@Composable
private fun DockRow(selected: Tab, onSelect: (Tab) -> Unit, asking: Boolean, onAsk: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(60.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (tab in Tab.entries) {
                val isSelected = tab == selected
                DockItem(
                    tab.label, tabIcon(tab), lit = isSelected, marked = isSelected,
                    Modifier.selectable(
                        selected = isSelected,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                    ) { onSelect(tab) },
                )
            }
            DockItem(
                ASK_LABEL, R.drawable.ic_ask, lit = asking, marked = false,
                Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = onAsk,
                ),
            )
        }
    }
}

/** @param marked whether the bar of the selected tab grows in above it. */
@Composable
private fun RowScope.DockItem(label: String, @DrawableRes icon: Int, lit: Boolean, marked: Boolean, action: Modifier) {
    val tint by animateColorAsState(
        if (lit) MaterialTheme.colorScheme.primary else Chalk500,
        label = "dock-tint",
    )
    val barWidth by animateDpAsState(
        if (marked) 24.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 600f),
        label = "dock-bar-width",
    )
    Column(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .then(action),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .width(barWidth)
                .height(2.dp)
                .clip(RoundedCornerShape(bottomStart = 2.dp, bottomEnd = 2.dp))
                .background(MaterialTheme.colorScheme.primary)
        )
        Spacer(Modifier.weight(1f))
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(21.dp),
        )
        Text(
            text = label,
            maxLines = 1,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (lit) FontWeight.Bold else FontWeight.SemiBold,
            color = tint,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.weight(1f))
    }
}

/**
 * Saves nav across process death as a flat list of strings.
 *
 * `NavState` holds a map of lists, which the default saver cannot bundle. Flattening keeps
 * a rotation on a symbol screen from dumping the user back at Home.
 */
internal val NavSaver = androidx.compose.runtime.saveable.listSaver<NavState, String>(
    save = { state ->
        buildList {
            add(state.tab.name)
            for ((tab, stack) in state.stacks) {
                for (detail in stack) {
                    // tab:kind:payload. The kind is carried explicitly rather than
                    // inferred from the payload's shape, because the second destination
                    // has no payload and a bare "NEWS:" would be indistinguishable from
                    // a symbol screen for a company with an empty name.
                    when (detail) {
                        is Detail.Symbol -> add("${tab.name}:SYMBOL:${detail.symbol}")
                        is Detail.Chart -> add("${tab.name}:CHART:${detail.symbol}")
                        is Detail.Sectors -> add("${tab.name}:SECTORS:")
                        is Detail.Board -> add("${tab.name}:BOARD:")
                        is Detail.Scans -> add("${tab.name}:SCANS:${detail.scan.orEmpty()}")
                        is Detail.Today -> add("${tab.name}:TODAY:")
                        is Detail.Journal -> add("${tab.name}:JOURNAL:")
                        is Detail.Research -> add("${tab.name}:RESEARCH:")
                        is Detail.Accounts -> add("${tab.name}:ACCOUNTS:${detail.symbol}")
                        is Detail.Documents -> add("${tab.name}:DOCUMENTS:${detail.symbol}")
                        is Detail.Rankings -> add("${tab.name}:RANKINGS:")
                        is Detail.Changes -> add("${tab.name}:CHANGES:")
                        is Detail.Notes -> add("${tab.name}:NOTES:")
                        is Detail.Words -> add("${tab.name}:WORDS:")
                        is Detail.Lists -> add("${tab.name}:LISTS:${detail.id.orEmpty()}")
                        is Detail.Note -> add("${tab.name}:NOTE:${detail.symbol}")
                        is Detail.Ipos -> add("${tab.name}:IPOS:")
                        // The name may hold anything but a newline; the id goes first.
                        is Detail.Ipo -> add("${tab.name}:IPO:${detail.id}|${detail.name}")
                        // The URL's own colons are safe: the split below stops at three parts.
                        is Detail.Reader -> add("${tab.name}:READER:${detail.url}")
                        // A link holds no newline and a symbol none either; the title goes last.
                        is Detail.Filing -> add("${tab.name}:FILING:${detail.symbol.orEmpty()}\n${detail.url}\n${detail.title.orEmpty()}")
                        is Detail.CatchUp -> add("${tab.name}:CATCHUP:")
                        is Detail.Tools -> add("${tab.name}:TOOLS:")
                        is Detail.Options -> add("${tab.name}:OPTIONS:${detail.symbol}")
                        is Detail.Heatmap -> add("${tab.name}:HEATMAP:")
                        is Detail.Compare -> add("${tab.name}:COMPARE:${detail.symbols.joinToString(",")}")
                        is Detail.Earnings -> add("${tab.name}:EARNINGS:")
                        is Detail.Insiders -> add("${tab.name}:INSIDERS:")
                        is Detail.Investors -> add("${tab.name}:INVESTORS:")
                        is Detail.Funds -> add("${tab.name}:FUNDS:")
                        is Detail.Learn -> add("${tab.name}:LEARN:")
                        is Detail.ScoreCheck -> add("${tab.name}:SCORECHECK:")
                        is Detail.Backtest -> add("${tab.name}:BACKTEST:")
                        is Detail.Holdings -> add("${tab.name}:HOLDINGS:")
                        is Detail.Feeds -> add("${tab.name}:FEEDS:")
                        is Detail.Settings -> add("${tab.name}:SETTINGS:")
                        is Detail.Ask -> add("${tab.name}:ASK:${detail.symbol.orEmpty()}")
                        is Detail.StrategyLab -> add("${tab.name}:STRATEGY:${detail.symbol}")
                        is Detail.Value -> add("${tab.name}:VALUE:")
                        is Detail.Delivery -> add("${tab.name}:DELIVERY:")
                        is Detail.Kite -> add("${tab.name}:KITE:")
                        is Detail.ZerodhaLogin -> add("${tab.name}:ZERODHA_LOGIN:")
                        is Detail.FundXray -> add("${tab.name}:FUND_XRAY:")
                        is Detail.Swings -> add("${tab.name}:SWINGS:")
                        is Detail.WeeklyReview -> add("${tab.name}:WEEKLY_REVIEW:")
                        is Detail.MorningBrief -> add("${tab.name}:BRIEF:")
                        is Detail.Portfolio -> add("${tab.name}:PORTFOLIO:")
                        is Detail.Flows -> add("${tab.name}:FLOWS:")
                        is Detail.Web -> add("${tab.name}:WEB:${detail.symbol}")
                        is Detail.MaterialUsers -> add("${tab.name}:MATERIAL:${detail.material}")
                        is Detail.Peers -> add("${tab.name}:PEERS:${detail.symbol}")
                        is Detail.Replay -> add("${tab.name}:REPLAY:")
                        is Detail.Paper -> add("${tab.name}:PAPER:${com.abhinavxt.newsforge.core.plan.PaperPrefill.route(detail.symbol, detail.plan)}")
                        is Detail.AutoTrader -> add("${tab.name}:AUTO_TRADER:")
                    }
                }
            }
        }
    },
    restore = { saved ->
        val tab = Tab.entries.firstOrNull { it.name == saved.firstOrNull() } ?: Tab.HOME
        val stacks = LinkedHashMap<Tab, MutableList<Detail>>()
        for (entry in saved.drop(1)) {
            val parts = entry.split(':', limit = 3)
            if (parts.size < 3) continue
            val owner = Tab.entries.firstOrNull { it.name == parts[0] } ?: continue
            // An unrecognised kind is dropped rather than guessed at. It means state
            // saved by a different build, and restoring it wrongly would land the reader
            // on a screen they never opened.
            val detail = when (parts[1]) {
                "SYMBOL" -> Detail.Symbol(parts[2])
                "CHART" -> Detail.Chart(parts[2])
                "SECTORS" -> Detail.Sectors
                "BOARD" -> Detail.Board
                "SCANS" -> Detail.Scans(parts[2].ifEmpty { null })
                "TODAY" -> Detail.Today
                "JOURNAL" -> Detail.Journal
                // Older versions kept a stock's report here; it is part of the stock's page now.
                "RESEARCH" -> if (parts[2].isBlank()) Detail.Research else Detail.Symbol(parts[2])
                "RANKINGS" -> Detail.Rankings
                "ACCOUNTS" -> Detail.Accounts(parts[2])
                "DOCUMENTS" -> Detail.Documents(parts[2])
                "CHANGES" -> Detail.Changes
                "NOTES" -> Detail.Notes
                "WORDS" -> Detail.Words
                "LISTS" -> Detail.Lists(parts[2].ifEmpty { null })
                "NOTE" -> Detail.Note(parts[2])
                "IPOS" -> Detail.Ipos
                "IPO" -> parts[2].substringBefore('|').toIntOrNull()
                    ?.let { Detail.Ipo(it, parts[2].substringAfter('|', "")) } ?: continue
                "READER" -> Detail.Reader(parts[2])
                "FILING" -> {
                    val fields = parts[2].split('\n', limit = 3)
                    if (fields.size < 3) continue
                    Detail.Filing(fields[1], fields[2].ifEmpty { null }, fields[0].ifEmpty { null })
                }
                "CATCHUP" -> Detail.CatchUp
                "TOOLS" -> Detail.Tools
                "OPTIONS" -> Detail.Options(parts[2].ifBlank { "NIFTY" })
                "HEATMAP" -> Detail.Heatmap
                "COMPARE" -> Detail.Compare(parts[2].split(',').filter(String::isNotBlank))
                "EARNINGS" -> Detail.Earnings
                "INSIDERS" -> Detail.Insiders
                "INVESTORS" -> Detail.Investors
                "FUNDS" -> Detail.Funds
                "LEARN" -> Detail.Learn
                "SCORECHECK" -> Detail.ScoreCheck
                "BACKTEST" -> Detail.Backtest
                "HOLDINGS" -> Detail.Holdings
                "FEEDS" -> Detail.Feeds
                "SETTINGS" -> Detail.Settings
                "ASK" -> Detail.Ask(parts[2].ifEmpty { null })
                "STRATEGY" -> Detail.StrategyLab(parts[2])
                "VALUE" -> Detail.Value
                "DELIVERY" -> Detail.Delivery
                "KITE" -> Detail.Kite
                "ZERODHA_LOGIN" -> Detail.ZerodhaLogin
                "FUND_XRAY" -> Detail.FundXray
                "SWINGS" -> Detail.Swings
                "WEEKLY_REVIEW" -> Detail.WeeklyReview
                "BRIEF" -> Detail.MorningBrief
                "PORTFOLIO" -> Detail.Portfolio
                "FLOWS" -> Detail.Flows
                "WEB" -> Detail.Web(parts[2])
                "MATERIAL" -> Detail.MaterialUsers(parts[2])
                "PEERS" -> Detail.Peers(parts[2])
                "REPLAY" -> Detail.Replay
                "PAPER" -> com.abhinavxt.newsforge.core.plan.PaperPrefill.fromRoute(parts[2]).let { Detail.Paper(it.first, it.second) }
                "AUTO_TRADER" -> Detail.AutoTrader
                else -> continue
            }
            stacks.getOrPut(owner) { ArrayList() }.add(detail)
        }
        NavState(tab, stacks.mapValues { it.value.toList() })
    },
)
