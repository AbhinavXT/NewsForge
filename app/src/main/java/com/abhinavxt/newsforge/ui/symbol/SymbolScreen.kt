@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.abhinavxt.newsforge.ui.components.AlertHealthLine
import com.abhinavxt.newsforge.ui.util.Links
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.TextButton
import androidx.compose.foundation.clickable
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.notify.CompanyAlertLevel
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.quote.EventOutcome
import com.abhinavxt.newsforge.core.quote.EventStudyResult
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.PriceSummary
import com.abhinavxt.newsforge.core.quote.ResultsEvent
import com.abhinavxt.newsforge.core.quote.TargetConsensus
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.ta.OrderBlocks
import com.abhinavxt.newsforge.core.tag.SymbolEntry
import com.abhinavxt.newsforge.data.PriceAlertItem
import com.abhinavxt.newsforge.data.model.ScoredArticle
import com.abhinavxt.newsforge.ui.chart.ChartRange
import com.abhinavxt.newsforge.ui.chart.RangeBar
import com.abhinavxt.newsforge.ui.chart.ResearchSkeleton
import com.abhinavxt.newsforge.ui.chart.VolumePane
import com.abhinavxt.newsforge.ui.chart.formatPrice
import com.abhinavxt.newsforge.ui.chart.formatVolume
import com.abhinavxt.newsforge.ui.components.NfBottomSheet
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconBadge
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.Monogram
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.components.leftRail
import com.abhinavxt.newsforge.ui.components.moveColor
import com.abhinavxt.newsforge.ui.desk.QuotePanel
import com.abhinavxt.newsforge.ui.desk.StatusPill
import com.abhinavxt.newsforge.ui.feed.StoryCard
import com.abhinavxt.newsforge.ui.feed.accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.EyebrowStyle
import com.abhinavxt.newsforge.ui.theme.Mono
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import com.abhinavxt.newsforge.ui.util.RelativeTime

@Composable
fun SymbolScreen(
    state: SymbolUiState,
    chart: SymbolChartState,
    onSetRange: (ChartRange) -> Unit,
    onOpenChart: () -> Unit,
    /** The chart's indicators; null draws the default set, not editable. */
    chartSettings: com.abhinavxt.newsforge.data.ChartPreferences? = null,
    onSetTier: (WatchTier?) -> Unit,
    onSetAlertLevel: (CompanyAlertLevel) -> Unit,
    onOpenStory: (ScoredArticle) -> Unit,
    onOpenSymbol: (String) -> Unit,
    onToggleSave: (ScoredArticle) -> Unit,
    onBack: () -> Unit,
    /** Measured aftermath per article id; absent for anything older than the samples. */
    studies: Map<String, EventStudyResult> = emptyMap(),
    earnings: List<ResultsEvent> = emptyList(),
    priceAlerts: List<PriceAlertItem> = emptyList(),
    compareMatches: List<SymbolEntry> = emptyList(),
    onSearchCompare: (String) -> Unit = {},
    onSetCompare: (String?) -> Unit = {},
    onAddPriceAlert: (PriceAlertKind, Double) -> Unit = { _, _ -> },
    onRemovePriceAlert: (Long) -> Unit = {},
    onRearmPriceAlert: (Long) -> Unit = {},
    signals: com.abhinavxt.newsforge.core.scan.SymbolSignals = com.abhinavxt.newsforge.core.scan.SymbolSignals(),
    planner: PlannerLevels = PlannerLevels(),
    exchangeLive: com.abhinavxt.newsforge.core.quote.SymbolSnapshot? = null,
    /** When the last request for the live quote was asked, if NSE did not answer it. */
    exchangeSilentAt: Long? = null,
    onRetryExchange: () -> Unit = {},
    /** Listing flags, futures open interest and deals from the exchange's files. */
    exchangeFacts: SymbolExchangeFacts? = null,
    riskRupees: Double = 0.0,
    maxCapital: Double = 0.0,
    onLogTrade: ((com.abhinavxt.newsforge.core.plan.TradePlan, String, Set<com.abhinavxt.newsforge.core.plan.PreTrade>) -> Unit)? = null,
    onPaperPlan: (com.abhinavxt.newsforge.core.plan.PaperPrefill) -> Unit = {},
    preTradeFacts: suspend () -> com.abhinavxt.newsforge.core.plan.PreTrade.Companion.Facts = { com.abhinavxt.newsforge.core.plan.PreTrade.Companion.Facts() },
    companyName: String? = null,
    /** Whether a swipe left or right changes the tab, as well as a tap. */
    swipeTabs: Boolean = true,
    /** Kept by the caller, so coming back from a tool lands on the tab it was opened from. */
    startTab: Int = 0,
    onTab: (Int) -> Unit = {},
    /** Shares the reader owns, when they do. */
    holding: Holding? = null,
    zerodhaCost: suspend (Boolean, Int, Double) -> Pair<Double?, Map<String, com.abhinavxt.newsforge.core.kite.KiteCost>>? = { _, _, _ -> null },
    /** The buy score in short, for the top of the page; called with what opens the Score tab. */
    scoreCard: @Composable (onOpen: () -> Unit) -> Unit = {},
    /** The reader's own note, on the Overview. */
    noteCard: @Composable () -> Unit = {},
    /** A freshly filed quarter, near the top of the Overview; draws nothing otherwise. */
    resultsCard: @Composable () -> Unit = {},
    scoreItems: LazyListScope.() -> Unit = {},
    ownerItems: LazyListScope.() -> Unit = {},
    newsItems: LazyListScope.() -> Unit = {},
    /** What other sources add to a tab, after its own cards. */
    tradeItems: LazyListScope.() -> Unit = {},
    alertItems: LazyListScope.() -> Unit = {},
    companyItems: LazyListScope.() -> Unit = {},
    /** The market's bonus, split and similar ex-dates, for the chart; null while not known. */
    priceEvents: com.abhinavxt.newsforge.data.PriceEvents? = null,
    modifier: Modifier = Modifier,
) {
    val pager = key(state.symbol) { rememberPagerState(startTab) { StockTab.entries.size } }
    LaunchedEffect(pager.settledPage) { onTab(pager.settledPage) }
    val scope = rememberCoroutineScope()
    // One place kept per tab, so coming back to the news does not start it again.
    val places = StockTab.entries.associateWith { rememberLazyListState() }
    val last = state.quote?.ltp ?: chart.price?.last
    var alertsOpen by rememberSaveable(state.symbol) { mutableStateOf(false) }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = state.symbol,
                subtitle = companyName,
                onBack = onBack,
                badge = {
                    Monogram(
                        text = state.symbol,
                        color = state.quote?.changePercent?.let { moveColor(it) }
                            ?: MaterialTheme.colorScheme.primary,
                        size = 38.dp,
                    )
                },
                actions = {
                    val armed = priceAlerts.any { it.triggeredAt == null }
                    IconCircleButton(
                        icon = R.drawable.ic_ipo,
                        contentDescription = if (armed) "Alerts, price alert set" else "Alerts",
                        onClick = { alertsOpen = true },
                        container = if (armed) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        tint = if (armed) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    )
                    FollowButton(state.tier, onSetTier)
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).imePadding().fillMaxSize()) {
            PriceBar(state, chart.price)
            val open: (StockTab) -> Unit = { scope.launch { if (swipeTabs) pager.animateScrollToPage(it.ordinal) else pager.scrollToPage(it.ordinal) } }
            // A fifth of the width each, so all five show; scrollable so large fonts grow instead of clipping.
            BoxWithConstraints(Modifier.padding(top = 4.dp)) {
                SecondaryScrollableTabRow(pager.targetPage, containerColor = Color.Transparent, edgePadding = 0.dp, minTabWidth = maxWidth / StockTab.entries.size) {
                    StockTab.entries.forEach { tab ->
                        Tab(tab.ordinal == pager.targetPage, { open(tab) }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant) {
                            Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                                Text(tab.label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                            }
                        }
                    }
                }
            }
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = swipeTabs) { page ->
                LazyColumn(Modifier.fillMaxSize(), state = places.getValue(StockTab.entries[page]), contentPadding = PaddingValues(bottom = 16.dp)) {
                    when (StockTab.entries[page]) {
                        StockTab.OVERVIEW -> {
                            state.summary?.nextEvent?.let { event -> item(key = "event") { NextEvent(event, state.nowMillis) } }
                            if (holding?.quantity != null || state.positionWeight != null) item(key = "holding") { HoldingCard(holding, state.positionWeight, last) }
                            // Never of no height: a list passes over such a first row, and the card would arrive out of sight above.
                            item(key = "results-day") { Box(Modifier.heightIn(min = 1.dp)) { resultsCard() } }
                            item(key = "figures") { com.abhinavxt.newsforge.ui.research.OwnFigures(state.symbol, modifier = Modifier.padding(horizontal = ScreenGutter)) }
                            item(key = "score-card") { scoreCard { open(StockTab.SCORE) } }
                            item(key = "note") { noteCard() }
                            item(key = "lists") { com.abhinavxt.newsforge.ui.lists.AddToList(state.symbol, Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) }
                            item(key = "chart") {
                                NfCard(
                                    modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp),
                                    contentPadding = PaddingValues(vertical = 12.dp),
                                ) {
                                    // Nothing yet and something on the way: show the shape of what is
                                    // coming rather than a chart saying there is no history. Both are
                                    // true for about ten seconds and read as permanent.
                                    if (chart.awaiting && chart.candles.isEmpty() && chart.price == null) {
                                        RangeChips(chart.range, onSetRange)
                                        ResearchSkeleton()
                                    } else {
                                        ChartSection(
                                            chart = chart,
                                            symbol = state.symbol,
                                            settings = chartSettings,
                                            priceEvents = priceEvents,
                                            onSetRange = onSetRange,
                                            onOpenChart = onOpenChart,
                                            compareRow = {
                                                CompareRow(
                                                    symbol = state.symbol,
                                                    compare = chart.compare,
                                                    matches = compareMatches,
                                                    onSearch = onSearchCompare,
                                                    onSetCompare = onSetCompare,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                            item(key = "day") {
                                val quote = state.quote
                                if (quote != null) QuotePanel(quote, state.nowMillis, Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp), showPrice = false)
                                else DayNumbers(chart.price)
                            }
                            item(key = "signals") { SignalsCard(signals.copy(pivots = null), Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) }
                        }

                        StockTab.SCORE -> scoreItems()

                        StockTab.TRADE -> {
                            if (onLogTrade != null && riskRupees > 0) item(key = "planner") {
                                TradePlannerCard(
                                    symbol = state.symbol,
                                    levels = planner,
                                    riskRupees = riskRupees,
                                    maxCapital = maxCapital,
                                    onLog = onLogTrade,
                                    onPaper = onPaperPlan,
                                    facts = preTradeFacts,
                                    zerodhaCost = zerodhaCost,
                                )
                            }
                            if (exchangeLive != null) item(key = "exchange-live") { ExchangeLiveCard(exchangeLive) }
                            else if (exchangeSilentAt != null) item(key = "exchange-silent") { ExchangeSilentCard(exchangeSilentAt, onRetryExchange) }
                            if (exchangeFacts != null) item(key = "exchange-facts") { ExchangeFactsCard(exchangeFacts) }
                            item(key = "pivots") {
                                SignalsCard(
                                    com.abhinavxt.newsforge.core.scan.SymbolSignals(pivots = signals.pivots, pivotsFromMillis = signals.pivotsFromMillis),
                                    Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp),
                                )
                            }
                            tradeItems()
                        }

                        StockTab.COMPANY -> {
                            companyItems()
                            item(key = "results") { ResultsHistoryCard(earnings) }
                            ownerItems()
                        }

                        StockTab.NEWS -> {
                            val counts = state.summary?.byCategory.orEmpty()
                            if (counts.isNotEmpty()) item(key = "coverage") {
                                // Four regulatory items in a quarter reads very differently from four
                                // headlines met a fortnight apart.
                                FlowRow(
                                    Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    for ((category, count) in counts) Pill("$count ${category.label.lowercase()}", category.accent)
                                }
                            }
                            if (state.loaded && state.sections.isEmpty()) item(key = "no-news") {
                                EmptyState(icon = R.drawable.ic_news, title = "No stories about ${state.symbol} yet", body = "They appear here as they arrive.")
                            }
                            for (section in state.sections) {
                                item(key = "h-${section.label}") {
                                    SectionTitle(section.label, count = section.stories.size)
                                }
                                items(section.stories, key = { it.article.clusterId }) { scored ->
                                    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                                        StoryCard(
                                            article = scored.article,
                                            nowMillis = state.nowMillis,
                                            watchlist = state.tier?.let { setOf(state.symbol) }.orEmpty(),
                                            onOpen = { onOpenStory(scored) },
                                            onToggleSave = { onToggleSave(scored) },
                                            // This company's own symbol is inert: opening the page you are
                                            // already on would look broken.
                                            onSelectSymbol = { if (it != state.symbol) onOpenSymbol(it) },
                                            onToggleSymbol = {},
                                            // Grouped by date here, not by kind, so nothing above the
                                            // card says what sort of story it is.
                                            showCategory = true,
                                            prices = chart.prices,
                                        )
                                        studies[scored.article.id]?.let { EventStudyLine(it) }
                                    }
                                }
                            }
                            newsItems()
                        }
                    }
                }
            }
        }
    }
    if (alertsOpen) NfBottomSheet(onDismiss = { alertsOpen = false }) {
        LazyColumn(Modifier.fillMaxWidth().imePadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
            // Only while followed: the level decides how the watchlist treats a company,
            // and for one that is not on it there is nothing to decide.
            if (state.tier != null) item(key = "news-level") {
                Column(Modifier.padding(horizontal = ScreenGutter)) {
                    HeaderLabel("News alerts")
                    SegmentedControl(
                        options = CompanyAlertLevel.entries.map { it.label },
                        selectedIndex = CompanyAlertLevel.entries.indexOf(state.alertLevel),
                        onSelect = { onSetAlertLevel(CompanyAlertLevel.entries[it]) },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    )
                }
            }
            item(key = "price-alerts") {
                // One tap sets an alert at a level the trader already watches.
                val presets = buildList {
                    state.quote?.dayHigh?.let { add("Day high" to it) }
                    state.quote?.dayLow?.let { add("Day low" to it) }
                    planner.previousLow?.let { add("Prev. low" to it) }
                    signals.pivots?.let {
                        add("R1" to it.r1)
                        add("S1" to it.s1)
                    }
                    planner.blockBottom?.let { add("Demand zone" to it) }
                }
                AlertHealthLine()
                PriceAlertsCard(
                    alerts = priceAlerts,
                    lastPrice = last,
                    nowMillis = state.nowMillis,
                    onAdd = onAddPriceAlert,
                    onRemove = onRemovePriceAlert,
                    onRearm = onRearmPriceAlert,
                    presets = presets,
                )
            }
            alertItems()
        }
    }
}

/** For opening a stock's page on its Company tab. */
internal val COMPANY_TAB: Int get() = StockTab.COMPANY.ordinal

private enum class StockTab(val label: String) { OVERVIEW("Overview"), NEWS("News"), SCORE("Score"), TRADE("Trade"), COMPANY("Company") }

/** Whether this company is followed, and as what; one tap away on every tab. */
@Composable
private fun FollowButton(tier: WatchTier?, onSetTier: (WatchTier?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        NfChip(label = tier?.label ?: "Follow", selected = tier != null, onClick = { open = true })
        DropdownMenu(open, { open = false }) {
            for (option in WatchTier.entries) DropdownMenuItem({ Text(option.label) }, { open = false; onSetTier(option) })
            if (tier != null) DropdownMenuItem({ Text("Stop following") }, { open = false; onSetTier(null) })
        }
    }
}

/** The price, how it moved, how that compares with the market, and how old it is: on screen whichever tab is open. */
@Composable
private fun PriceBar(state: SymbolUiState, price: PriceSummary?) {
    val quote = state.quote
    val last = quote?.ltp ?: price?.last ?: return
    val change = quote?.changePercent ?: price?.changePercent
    // The age drops below the price when both do not fit, rather than squeeze the move off the screen.
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = ScreenGutter + 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            // Stacked at large fonts, where one line has no room for both.
            FlowRow(itemVerticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("₹${formatPrice(last)}", style = com.abhinavxt.newsforge.ui.theme.PriceStyle, fontWeight = FontWeight.Bold)
                change?.let { Delta(it, Modifier.padding(bottom = 3.dp), style = NumStyle.copy(fontSize = 14.sp)) }
            }
            // "Up four per cent" only means something beside what everything else did.
            val market = state.breadth
            change?.let { market?.relativeTo(it) }?.let { gap ->
                Text(
                    "%+.1f points against the %s".format(java.util.Locale.US, gap, market?.index),
                    style = MaterialTheme.typography.labelSmall, color = if (gap >= 0) QuoteUp else QuoteDown,
                )
            }
        }
        if (quote != null) StatusPill(quote, state.nowMillis)
        else Text("Last close · ${RelativeTime.dayLabel(price?.asOfMillis ?: state.nowMillis, state.nowMillis)}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
    }
}

/** What the reader owns and how it is doing. */
@Composable
private fun HoldingCard(holding: Holding?, weight: Double?, last: Double?) = NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
    Eyebrow("You own this")
    val shares = holding?.quantity
    if (shares != null) {
        val cost = holding.averagePrice
        KeyValue("Shares", "%,.0f".format(java.util.Locale.US, shares) + (cost?.let { " at ₹${formatPrice(it)}" } ?: ""))
        if (last != null) KeyValue("Worth", "₹%,.0f".format(java.util.Locale.US, shares * last))
        if (last != null && cost != null && cost > 0) KeyValue(
            if (last >= cost) "Gain" else "Loss", "₹%,.0f (%+.1f%%)".format(java.util.Locale.US, kotlin.math.abs(last - cost) * shares, (last / cost - 1) * 100),
            valueColor = if (last >= cost) QuoteUp else QuoteDown,
        )
    }
    weight?.let { KeyValue("Share of your portfolio", "%.1f%%".format(java.util.Locale.US, it)) }
}

/** The next date: the one thing here about the future, and what decides whether holding over tonight is a decision. */
@Composable
private fun NextEvent(event: UpcomingEvent, nowMillis: Long) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenGutter, vertical = 6.dp)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
            .leftRail(MaterialTheme.colorScheme.primary)
            .padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        IconBadge(R.drawable.ic_calendar, MaterialTheme.colorScheme.primary, size = 30.dp)
        Column(Modifier.weight(1f)) {
            Eyebrow(event.type.label, color = MaterialTheme.colorScheme.primary)
            Text(
                text = event.title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Text(
            text = RelativeTime.dayLabel(event.dateMillis, nowMillis),
            style = NumStyle,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** A small caps label over one group of header controls. */
@Composable
private fun HeaderLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = EyebrowStyle,
        color = Chalk500,
        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
    )
}

/**
 * Chart, levels and indicators, in the order they get read.
 *
 * One scroller with the timeline rather than a tab beside it. The whole point of this
 * screen is that the price and the coverage are the same story, and a tab makes the
 * reader hold one in their head while looking at the other.
 */
@Composable
private fun ChartSection(
    chart: SymbolChartState,
    symbol: String,
    settings: com.abhinavxt.newsforge.data.ChartPreferences?,
    onSetRange: (ChartRange) -> Unit,
    onOpenChart: () -> Unit,
    priceEvents: com.abhinavxt.newsforge.data.PriceEvents? = null,
    compareRow: @Composable () -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        RangeChips(chart.range, onSetRange)

        // Analysed from the range's closed sessions, as the planner and score are. They start on
        // the window's first bar, so the chart can shift the zone indices onto its full history.
        var showZones by rememberSaveable { mutableStateOf(false) }
        val zones = remember(chart.closed, chart.price?.last) {
            OrderBlocks.analyze(chart.closed, chart.price?.last)
        }
        val studies = settings?.studies?.collectAsStateWithLifecycle()?.value
            ?: com.abhinavxt.newsforge.core.ta.ChartStudies.defaults
        val favourites = settings?.favourites?.collectAsStateWithLifecycle()?.value.orEmpty()
        var picking by rememberSaveable { mutableStateOf(false) }
        var editing by remember { mutableStateOf<com.abhinavxt.newsforge.core.ta.StudyInstance?>(null) }

        ChipStrip {
            NfChip(label = "Full screen", selected = false, onClick = onOpenChart)
            if (settings != null) {
                NfChip(label = "ƒx Indicators", selected = false, onClick = { picking = true }, count = studies.size)
            }
            if (zones != null) {
                NfChip(label = "Order blocks", selected = showZones, onClick = { showZones = !showZones })
            }
            if (!chart.range.weekly) compareRow()
        }

        // The whole stored series, so studies are warmed up from the first visible bar
        // and the reader can scroll back past the range.
        val history = chart.history.ifEmpty { chart.candles }
        val overlayStart = (history.size - chart.candles.size).coerceAtLeast(0)
        val frame = when {
            chart.range.weekly -> com.abhinavxt.newsforge.core.ta.Timeframe.WEEK
            chart.range.interval.isIntraday -> com.abhinavxt.newsforge.core.ta.Timeframe.M5
            else -> com.abhinavxt.newsforge.core.ta.Timeframe.DAY
        }
        if (chart.range.weekly && history.size < 2) {
            Text(
                if (chart.longLoading && chart.longSlow) "Loading, about 25 seconds from NSE."
                else if (chart.longLoading) "Loading…"
                else "No price history for this range. Tap it again to retry.",
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (history.size >= 2) {
            com.abhinavxt.newsforge.ui.chart.StudyChart(
                candles = history,
                visibleBars = chart.candles.size.coerceAtLeast(20),
                instances = studies,
                intraday = chart.range.interval.isIntraday,
                title = "$symbol · ${frame.label} · NSE",
                modifier = Modifier.padding(start = 10.dp, top = 6.dp),
                yearHigh = chart.yearRange?.high,
                yearLow = chart.yearRange?.low,
                storyTimes = chart.storyTimes,
                notes = com.abhinavxt.newsforge.ui.chart.priceNotes(priceEvents, symbol, history, frame, chart.longEvents),
                compare = chart.compare?.line.orEmpty(),
                compareColor = CompareColor,
                compareLabel = chart.compare?.symbol,
                zones = zones?.takeIf { showZones },
                overlayStart = overlayStart,
                onStudyClick = { if (settings != null) editing = it },
            )
            Text(
                "Drag to scroll · pinch to zoom · hold for crosshair · tap a name to edit",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        chart.longNotes.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
        }

        if (chart.range.weekly && chart.longFailed) {
            // Choosing the range again reads it again.
            if (chart.longLoading) Text("Loading…", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(horizontal = 16.dp))
            else NfChip(label = "Retry", selected = false, onClick = { onSetRange(chart.range) }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }

        if (picking && settings != null) {
            com.abhinavxt.newsforge.ui.chart.IndicatorSheet(
                active = studies,
                favourites = favourites,
                onAdd = settings::add,
                onRemove = settings::remove,
                onEdit = { editing = it },
                onToggleFavourite = settings::toggleFavourite,
                onReset = settings::reset,
                onDismiss = { picking = false },
            )
        }
        editing?.let { inst ->
            com.abhinavxt.newsforge.ui.chart.StudyEditor(
                instance = inst,
                onSave = { params -> settings?.update(inst.key, params); editing = null },
                onRemove = { settings?.remove(inst.key); editing = null },
                onDismiss = { editing = null },
            )
        }

        if (zones != null && showZones) {
            ZoneCard(zones, Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp))
        }

        // Drawn before the empty-chart notice, because it does not need candles: with no
        // bars at all the exchange's own figures still fill it in, and a screen that can
        // show something useful should not lead with an apology.
        chart.yearRange?.let { RangeBar("52-week range", it) }
        chart.targets?.let { TargetStrip(it, chart.price?.last) }

        if (chart.candles.isEmpty() && !chart.range.weekly) {
            // Said once, plainly. The desk is the only source of bars, and a reader whose
            // bridge is not set up would otherwise be left staring at an empty frame
            // wondering whether it is loading.
            Text(
                text = "Price history comes from Zerodha when you are signed in, otherwise from NSE. " +
                    "Neither has sent any for this stock yet.",
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            return
        }

        // Today's volume against a normal session: the chart's bars cannot say "unusual".
        chart.volume?.let { VolumePane(it) }
    }
}

/** The last session in figures, for a company no quote is fetched for. */
@Composable
private fun DayNumbers(price: PriceSummary?) {
    if (price == null) return
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        val cells = buildList {
            price.open?.let { add("Open" to formatPrice(it)) }
            price.high?.let { add("High" to formatPrice(it)) }
            price.low?.let { add("Low" to formatPrice(it)) }
            price.vwap?.let { add("VWAP" to formatPrice(it)) }
            price.volume?.let { add("Volume" to formatVolume(it)) }
        }
        if (cells.isNotEmpty()) {
            // Three to a row: four is too tight for a five-digit price on a narrow phone,
            // and two wastes half the width on the common case.
            for (row in cells.chunked(3)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    for (cell in row) {
                        Column(Modifier.weight(1f)) {
                            Eyebrow(cell.first)
                            Text(
                                text = cell.second,
                                style = NumStyle.copy(fontSize = 13.5.sp),
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 3.dp),
                            )
                        }
                    }
                    // Keeps a short final row aligned with the one above instead of
                    // spreading two cells across the full width.
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/**
 * The range selector, shared by the chart and the skeleton that stands in for it.
 *
 * Live during the wait on purpose. The ranges are known before any data is, and a reader
 * who opens on 1M and wants 1Y should not have to wait for the first to arrive before
 * asking for the second.
 */
@Composable
private fun RangeChips(selected: ChartRange, onSetRange: (ChartRange) -> Unit) {
    SegmentedControl(
        options = ChartRange.entries.map { it.label },
        selectedIndex = ChartRange.entries.indexOf(selected),
        onSelect = { onSetRange(ChartRange.entries[it]) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        // Less the control's own padding, 48 dp to touch.
        height = 54.dp,
        spoken = ChartRange.entries.map { it.spoken },
    )
}

/**
 * Where the brokers covering this name think it should trade.
 *
 * A band rather than a number, because the number is read out of a headline and could be
 * wrong. Shown with the count, so a consensus of two reads as the thin evidence it is,
 * and with the gap to the current price, which is the only part anyone acts on.
 *
 * Placed under the 52-week bar on purpose: one says where the price has been, the other
 * where somebody is paid to say it is going, and reading them together is the point.
 */
private val NOTE_DAY = java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.US).withZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE)

@Composable
private fun TargetStrip(consensus: TargetConsensus, last: Double?) {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    val gap = last?.takeIf { it > 0 }?.let { (consensus.median - it) / it * 100.0 }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Broker targets · ${consensus.count} note" +
                    if (consensus.count == 1) "" else "s",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = gap?.let { String.format(java.util.Locale.US, "%+.1f%%", it) } ?: "—",
                style = MaterialTheme.typography.labelMedium,
                color = when {
                    gap == null -> Chalk500
                    gap >= 0 -> QuoteUp
                    else -> QuoteDown
                },
            )
        }
        Text(
            text = "${formatPrice(consensus.low)} – ${formatPrice(consensus.high)} " +
                "· median ${formatPrice(consensus.median)}",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 2.dp),
        )
        // Said out loud, because nothing else on this screen is guessed from prose and a
        // reader should know which one is.
        Text(
            text = "Read from headlines — treat as approximate",
            style = MaterialTheme.typography.labelSmall,
            color = Chalk500,
        )
        TextButton(onClick = { open = !open }) { Text(if (open) "Hide the notes" else "See the notes") }
        if (open) for (note in consensus.notes) {
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button, enabled = note.link.isNotEmpty()) { Links.open(context, note.link) }.padding(vertical = 8.dp)) {
                Text(
                    formatPrice(note.price) + (last?.takeIf { it > 0 }?.let { String.format(java.util.Locale.US, " (%+.0f%% from now)", (note.price - it) / it * 100) } ?: "") +
                        " · ${NOTE_DAY.format(java.time.Instant.ofEpochMilli(note.publishedAt))} · ${note.source}",
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(note.title, style = MaterialTheme.typography.bodySmall, color = Chalk500)
            }
        }
    }
}

/**
 * What the stock did after this story, in one line.
 *
 * Under the card rather than inside it, because it is a claim of a different kind: the
 * card reports what was published and this reports what followed, and the two should not
 * read as one sentence.
 *
 * The abnormal figure leads where there is one. "Up 2.1%" after a filing on a morning the
 * whole market is up 2% is a stock that did nothing, and the raw number alone would say
 * the opposite — which is the mistake this whole feature exists to prevent.
 */
@Composable
private fun EventStudyLine(study: EventStudyResult) {
    val outcome = study.settled ?: study.outcomes.lastOrNull() ?: return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "AFTER",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = Chalk500,
        )
        Text(
            text = signed(outcome.percent),
            style = MaterialTheme.typography.labelMedium,
            fontFamily = Mono,
            fontWeight = FontWeight.SemiBold,
            color = if (outcome.percent >= 0) QuoteUp else QuoteDown,
        )
        Text(
            text = detail(outcome),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun detail(outcome: EventOutcome): String = buildString {
    append("in ")
    append(outcome.horizon.label)
    outcome.abnormalPercent?.let { abnormal ->
        append(" · ")
        append(String.format(java.util.Locale.US, "%+.1f", abnormal))
        append(" pts vs market")
    }
    // Said plainly rather than left to be inferred from the clock. A figure taken before
    // its window closed is a partial reading, and reporting it as though it were the
    // answer is how a 09:35 glance becomes a decision.
    if (!outcome.complete) append(" · so far")
}

private fun signed(percent: Double): String = String.format(java.util.Locale.US, "%+.1f%%", percent)
