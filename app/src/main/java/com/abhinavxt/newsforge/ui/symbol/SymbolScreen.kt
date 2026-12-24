@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.abhinavxt.newsforge.ui.symbol

import com.abhinavxt.newsforge.ui.theme.EyebrowStyle
import com.abhinavxt.newsforge.ui.theme.Mono
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.core.ta.OrderBlocks
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.Delta
import androidx.compose.ui.unit.sp
import com.abhinavxt.newsforge.ui.components.IconBadge
import com.abhinavxt.newsforge.ui.components.Monogram
import com.abhinavxt.newsforge.ui.components.leftRail
import com.abhinavxt.newsforge.ui.components.moveColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.notify.CompanyAlertLevel
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.data.model.ScoredArticle
import com.abhinavxt.newsforge.core.quote.PriceSummary
import com.abhinavxt.newsforge.core.quote.TargetConsensus
import com.abhinavxt.newsforge.ui.chart.ChartRange
import com.abhinavxt.newsforge.ui.chart.formatPrice
import com.abhinavxt.newsforge.ui.chart.formatVolume
import com.abhinavxt.newsforge.ui.chart.MacdPane
import com.abhinavxt.newsforge.ui.chart.PriceChart
import com.abhinavxt.newsforge.ui.chart.RangeBar
import com.abhinavxt.newsforge.ui.chart.ResearchSkeleton
import com.abhinavxt.newsforge.ui.chart.RsiPane
import com.abhinavxt.newsforge.ui.chart.VolumePane
import com.abhinavxt.newsforge.ui.desk.QuotePanel
import com.abhinavxt.newsforge.core.quote.EventOutcome
import com.abhinavxt.newsforge.core.quote.EventStudyResult
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.ResultsEvent
import com.abhinavxt.newsforge.core.tag.SymbolEntry
import com.abhinavxt.newsforge.data.PriceAlertItem
import com.abhinavxt.newsforge.ui.feed.StoryCard
import com.abhinavxt.newsforge.ui.feed.accent
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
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
    /** Listing flags, futures open interest and deals from the exchange's files. */
    exchangeFacts: SymbolExchangeFacts? = null,
    riskRupees: Double = 0.0,
    maxCapital: Double = 0.0,
    onLogTrade: ((com.abhinavxt.newsforge.core.plan.TradePlan, String) -> Unit)? = null,
    /** Sections another source adds below the alerts — TickerForge's, when connected. */
    extraItems: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = state.symbol,
                subtitle = state.summary?.let { "${it.storyCount} stories stored" },
                onBack = onBack,
                badge = {
                    Monogram(
                        text = state.symbol,
                        color = state.quote?.changePercent?.let { moveColor(it) }
                            ?: MaterialTheme.colorScheme.primary,
                        size = 38.dp,
                    )
                },
            )
        },
    ) { padding ->
        // The chart counts as content. A company tapped from a filing may have no stored
        // coverage at all and still be exactly what the reader came to look at, so the
        // empty state only applies when there is nothing of any kind to show.
        if (state.loaded && state.summary?.storyCount == 0 && state.events.isEmpty() &&
            chart.candles.isEmpty() && !chart.awaiting
        ) {
            EmptyState(
                icon = R.drawable.ic_chart,
                title = "Nothing stored for ${state.symbol} yet",
                body = "Stories and prices will appear here as they arrive.",
                modifier = Modifier.padding(padding),
            )
            return@Scaffold
        }

        LazyColumn(
            Modifier.padding(padding).imePadding().fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item {
                Header(state, onSetTier, onSetAlertLevel)
            }
            item {
                NfCard(
                    modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp),
                    contentPadding = PaddingValues(vertical = 12.dp),
                ) {
                    // Nothing yet and something on the way: show the shape of what is
                    // coming rather than a price header with no price above a chart saying
                    // there is no history. Both of those are true for about ten seconds
                    // and read as permanent.
                    if (chart.awaiting && chart.candles.isEmpty() && chart.price == null) {
                        RangeChips(chart.range, onSetRange)
                        ResearchSkeleton()
                    } else {
                        // Only where the header above has nothing to show. QuotePanel
                        // already renders a live quote in full — price, day range, VWAP,
                        // levels — so this is for the case that used to render nothing at
                        // all: a company outside the watchlist, where no quote is fetched
                        // and the only price the app holds is the close of the newest bar.
                        if (state.quote == null) PriceHeader(chart.price, state.nowMillis)
                        RelativeStrength(state)
                        ChartSection(
                            chart = chart,
                            symbol = state.symbol,
                            settings = chartSettings,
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
                        SignalsCard(signals, Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp))
                    }
                }
            }
            if (exchangeLive != null) {
                item(key = "exchange-live") { ExchangeLiveCard(exchangeLive) }
            }
            if (exchangeFacts != null) {
                item(key = "exchange-facts") { ExchangeFactsCard(exchangeFacts) }
            }
            if (onLogTrade != null && riskRupees > 0) {
                item(key = "planner") {
                    TradePlannerCard(
                        symbol = state.symbol,
                        levels = planner,
                        riskRupees = riskRupees,
                        maxCapital = maxCapital,
                        onLog = onLogTrade,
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
                PriceAlertsCard(
                    alerts = priceAlerts,
                    lastPrice = state.quote?.ltp ?: chart.price?.last,
                    nowMillis = state.nowMillis,
                    onAdd = onAddPriceAlert,
                    onRemove = onRemovePriceAlert,
                    onRearm = onRearmPriceAlert,
                    presets = presets,
                )
            }
            extraItems()
            item(key = "results") { ResultsHistoryCard(earnings) }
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
                            // Symbols are inert here: you are already looking at this
                            // company, so navigating to it again would be a no-op that
                            // looks broken.
                            onSelectSymbol = {},
                            onToggleSymbol = {},
                            // Grouped by date here, not by kind, so nothing above the card
                            // says what sort of story it is.
                            showCategory = true,
                            prices = chart.prices,
                        )
                        studies[scored.article.id]?.let { EventStudyLine(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(
    state: SymbolUiState,
    onSetTier: (WatchTier?) -> Unit,
    onSetAlertLevel: (CompanyAlertLevel) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp)) {

        // The tape, when the desk has pushed one. Above everything else: it is the
        // only thing here that is true right now.
        state.quote?.let {
            QuotePanel(it, state.nowMillis, Modifier.padding(bottom = 10.dp))
        }

        state.summary?.nextEvent?.let { event ->
            // The next date leads. It is the one thing on this screen that is about the
            // future, and it is what decides whether holding over tonight is a decision.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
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
                    text = RelativeTime.dayLabel(event.dateMillis, state.nowMillis),
                    style = NumStyle,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        HeaderLabel("Watch")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (tier in WatchTier.entries) {
                NfChip(
                    label = tier.label,
                    selected = state.tier == tier,
                    onClick = { onSetTier(if (state.tier == tier) null else tier) },
                )
            }
        }

        // Under the tiers, because it qualifies them. A chip says what kind of exposure
        // this is; the figure says whether it is a position that can move the account or
        // one bought to have a reason to pay attention — and every story below reads
        // differently depending on which. The desk has been sending it all along.
        state.positionWeight?.let { weight ->
            Pill(
                text = String.format(java.util.Locale.US, "%.1f%% of book", weight),
                color = Accent,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        // Only while followed: the level decides how the watchlist treats a company, and
        // for one that is not on it there is nothing to decide.
        if (state.tier != null) {
            HeaderLabel("Alerts")
            SegmentedControl(
                options = CompanyAlertLevel.entries.map { it.label },
                selectedIndex = CompanyAlertLevel.entries.indexOf(state.alertLevel),
                onSelect = { onSetAlertLevel(CompanyAlertLevel.entries[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        val counts = state.summary?.byCategory.orEmpty()
        if (counts.isNotEmpty()) {
            // The point of the screen: four regulatory items in a quarter reads very
            // differently from four headlines met a fortnight apart.
            HeaderLabel("Coverage")
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for ((category, count) in counts) {
                    Pill("$count ${category.label.lowercase()}", category.accent)
                }
            }
        }

        if (state.events.size > 1) {
            Text(
                text = "${state.events.size} dated events on file",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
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
    compareRow: @Composable () -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        RangeChips(chart.range, onSetRange)

        // Analysed from the very bars of the range, so the zone indices line up with the
        // window; the chart shifts them onto the full history it draws.
        var showZones by rememberSaveable { mutableStateOf(false) }
        val zones = remember(chart.candles, chart.price?.last) {
            OrderBlocks.analyze(chart.candles, chart.price?.last)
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
            compareRow()
        }

        // The whole stored series, so studies are warmed up from the first visible bar
        // and the reader can scroll back past the range.
        val history = chart.history.ifEmpty { chart.candles }
        val overlayStart = (history.size - chart.candles.size).coerceAtLeast(0)
        if (history.size >= 2) {
            com.abhinavxt.newsforge.ui.chart.StudyChart(
                candles = history,
                visibleBars = chart.candles.size.coerceAtLeast(20),
                instances = studies,
                intraday = chart.range.interval.isIntraday,
                title = "$symbol · ${if (chart.range.interval.isIntraday) "5m" else "1D"} · NSE",
                modifier = Modifier.padding(start = 10.dp, top = 6.dp),
                yearHigh = chart.yearRange?.high,
                yearLow = chart.yearRange?.low,
                storyTimes = chart.storyTimes,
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

        if (chart.candles.isEmpty()) {
            // Said once, plainly. The desk is the only source of bars, and a reader whose
            // bridge is not set up would otherwise be left staring at an empty frame
            // wondering whether it is loading.
            Text(
                text = "Price history comes from the desk. Ask it for candles from the Desk tab, " +
                    "or check the bridge is set up.",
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

/**
 * The stock's move, and the market's, on one line.
 *
 * The number a reader arrives with is "it is up four per cent". The number that answers
 * whether the story mattered is "and everything else is up three". Without the second,
 * every rising-tide day reads as a company-specific event, which is the single most
 * common way a news feed misleads.
 *
 * Drawn only when both halves are there. Half of a comparison is worse than none — a lone
 * percentage under a heading about the market invites the reader to supply the missing
 * side themselves.
 */
@Composable
private fun RelativeStrength(state: SymbolUiState) {
    val breadth = state.breadth ?: return
    val change = state.quote?.changePercent ?: return
    val relative = breadth.relativeTo(change) ?: return

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                text = "vs ${breadth.index}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "market ${breadth.formattedMedian()} · " +
                    "${breadth.advances} up, ${breadth.declines} down",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
            )
        }
        Text(
            // Percentage points, said out loud. The gap between a 4% move and a 3% one is
            // one point, and writing it as a percentage would be defensible arithmetic
            // and unreadable in context.
            text = String.format(java.util.Locale.US, "%+.2f pp", relative),
            style = MaterialTheme.typography.titleSmall,
            color = if (relative >= 0) QuoteUp else QuoteDown,
        )
    }
}

/**
 * Price, change and the day's numbers, directly under the title.
 *
 * The screen used to open with a chart and no price on it, because the only price it knew
 * how to show came from a quote and a quote only exists for followed names. The number a
 * reader wants first was the one thing missing.
 *
 * Laid out as one large line and a quiet grid, rather than an even row of six figures.
 * Price and change are what gets read on arrival; open, high, low and volume are what gets
 * read second, if at all, and giving them equal weight makes the first pair harder to find
 * rather than the second pair easier.
 */
@Composable
private fun PriceHeader(price: PriceSummary?, nowMillis: Long) {
    if (price == null) return
    val up = (price.change ?: 0.0) >= 0
    val tint = if (up) QuoteUp else QuoteDown

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "₹${formatPrice(price.last)}",
                style = com.abhinavxt.newsforge.ui.theme.PriceStyle.copy(fontSize = 30.sp, lineHeight = 34.sp),
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(10.dp))
            price.changePercent?.let { percent ->
                Column(Modifier.padding(bottom = 3.dp)) {
                    Delta(percent, style = NumStyle.copy(fontSize = 14.sp))
                    Text(
                        text = String.format(java.util.Locale.US, "%+.2f", price.change ?: 0.0),
                        style = NumStyle.copy(fontSize = 11.sp),
                        color = tint,
                    )
                }
            }
        }

        // Said plainly, because the difference matters and no styling conveys it. A
        // six-month-old chart with a live price and a six-month-old chart with Thursday's
        // close look identical, and only one of them is worth acting on.
        Text(
            text = when (price.source) {
                // Relative for a live price — "2m ago" is what tells you whether to trust
                // it. A day label for a close, because "18 Sep" is the fact and "3 days
                // ago" makes the reader do the subtraction to get back to it.
                PriceSummary.Source.LIVE ->
                    "Live · ${RelativeTime.format(price.asOfMillis ?: nowMillis, nowMillis)}"
                PriceSummary.Source.LAST_CLOSE ->
                    "Last close · ${RelativeTime.dayLabel(price.asOfMillis ?: nowMillis, nowMillis)}"
            },
            style = NumStyle.copy(fontSize = 11.sp),
            color = Chalk500,
            modifier = Modifier.padding(top = 4.dp),
        )

        val cells = buildList {
            price.open?.let { add("Open" to formatPrice(it)) }
            price.high?.let { add("High" to formatPrice(it)) }
            price.low?.let { add("Low" to formatPrice(it)) }
            price.vwap?.let { add("VWAP" to formatPrice(it)) }
            price.volume?.let { add("Volume" to formatVolume(it)) }
        }
        if (cells.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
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
        height = 32.dp,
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
@Composable
private fun TargetStrip(consensus: TargetConsensus, last: Double?) {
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
