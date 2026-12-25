package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.research.Factor
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Horizon
import com.abhinavxt.newsforge.core.research.StockScore
import com.abhinavxt.newsforge.core.research.Technicals
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.data.WebStory
import com.abhinavxt.newsforge.ui.components.ChangePill
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.PrimaryButton
import com.abhinavxt.newsforge.ui.components.ScoreBar
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.components.moveColor
import com.abhinavxt.newsforge.ui.feed.SearchField
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.PriceStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ResearchScreen(
    state: ResearchUiState,
    onQueryChange: (String) -> Unit,
    onOpenCompany: (symbol: String, name: String?) -> Unit,
    onCloseReport: () -> Unit,
    onRefresh: () -> Unit,
    onToggleFollow: () -> Unit,
    onOpenSymbol: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onOpenRankings: () -> Unit,
    onBack: () -> Unit,
    onOpenLearn: () -> Unit = {},
    tuning: com.abhinavxt.newsforge.data.StrengthTuning = com.abhinavxt.newsforge.data.StrengthTuning(),
    onOpenBacktest: () -> Unit = {},
    onOpenChart: (String) -> Unit = {},
    onScoreMarket: () -> Unit = {},
    /** Worth, soundness and trend checks, drawn under the price and technicals. */
    insights: @Composable (StockReport) -> Unit = {},
) {
    val report = state.report
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = report?.symbol ?: "Research",
            subtitle = report?.name ?: if (report == null) "Any NSE stock, from public sources" else null,
            onBack = if (report != null) onCloseReport else onBack,
            actions = {
                if (report != null) {
                    IconCircleButton(R.drawable.ic_search, "Search another stock", onCloseReport)
                    IconCircleButton(
                        if (report.symbol in state.followed) R.drawable.ic_star else R.drawable.ic_star_border,
                        if (report.symbol in state.followed) "Unfollow" else "Follow",
                        onToggleFollow,
                    )
                    IconCircleButton(R.drawable.ic_refresh, "Refresh", onRefresh)
                } else {
                    IconCircleButton(R.drawable.ic_rank, "Rankings", onOpenRankings)
                }
            },
        )
        if (report == null) {
            SearchPane(state, onQueryChange, onOpenCompany, onOpenRankings, tuning, onScoreMarket)
        } else {
            ReportPane(report, onOpenSymbol, onOpenChart, onOpenLink, onOpenLearn, tuning, onOpenBacktest, insights)
        }
    }
}

@Composable
private fun SearchPane(
    state: ResearchUiState,
    onQueryChange: (String) -> Unit,
    onOpen: (String, String?) -> Unit,
    onOpenRankings: () -> Unit,
    tuning: com.abhinavxt.newsforge.data.StrengthTuning,
    onScoreMarket: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = ScreenGutter)) {
            SearchField(state.query, onQueryChange, placeholder = "Search a company or ticker", autoFocus = false)
        }
        // A fixed slot, so the bar coming and going between keystrokes never shifts the
        // results under the reader's finger.
        Box(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp).height(4.dp)) {
            if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (state.query.isBlank()) {
            FindsPane(state.finds, tuning, { onOpen(it, null) }, onScoreMarket, onOpenRankings)
            return
        }
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            items(state.matches, key = { it.symbol }) { match ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpen(match.symbol, match.name) }
                        .padding(horizontal = ScreenGutter + 2.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(match.symbol, style = NumStyle, fontWeight = FontWeight.Bold, modifier = Modifier.width(110.dp))
                    Text(
                        match.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.matches.isEmpty() && !state.searching && state.query.trim().length >= 2) {
                item {
                    Text(
                        "No company matches. Try the NSE ticker.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Chalk500,
                        modifier = Modifier.padding(ScreenGutter),
                    )
                }
            }
        }
    }
}

/** What the app found by itself: the best scores in the Nifty 200, and how such calls have done. */
@Composable
private fun FindsPane(
    finds: Finds,
    tuning: com.abhinavxt.newsforge.data.StrengthTuning,
    onOpen: (String) -> Unit,
    onScoreMarket: () -> Unit,
    onOpenRankings: () -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item("title") { SectionTitle("Good scores right now", count = finds.picks.size.takeIf { it > 0 }, accent = QuoteUp) }
        item("about") {
            Column(Modifier.padding(horizontal = ScreenGutter + 2.dp)) {
                Text(
                    when {
                        finds.scored == 0 -> "After each close the app scores the Nifty 200 by itself and lists the best here. Nothing is scored yet."
                        finds.picks.isEmpty() -> "None of the ${finds.scored} stocks scored clears a favourable score. Waiting is a position too."
                        else -> "The best of ${finds.scored} stocks scored from the Nifty 200. A shortlist to research, not advice."
                    },
                    style = MaterialTheme.typography.bodySmall, color = Chalk500,
                )
                val (right, wrong) = listOf(Verdict.STRONG, Verdict.FAVOURABLE).mapNotNull { tuning.record[it] }
                    .fold(0 to 0) { sum, r -> sum.first + r.first to sum.second + r.second }
                Text(
                    if (right + wrong > 0) {
                        "Track record: %d of %d earlier good scores beat the Nifty over the next five sessions.".format(Locale.US, right, right + wrong)
                    } else {
                        "Track record: none yet. Each score is checked against the Nifty five sessions later, and the weights learn from it."
                    },
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
            }
        }
        items(finds.picks, key = { it.symbol }) { s ->
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpen(s.symbol) }, rail = verdictColor(s.verdict)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.symbol, style = NumStyle, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text("${s.score} ${s.verdict.label}", style = NumStyle, fontWeight = FontWeight.Bold, color = verdictColor(s.verdict))
                }
                s.topFor?.let { Text("▲ $it", style = MaterialTheme.typography.bodySmall) }
                s.topAgainst?.let { Text("▼ $it", style = MaterialTheme.typography.bodySmall, color = Chalk500) }
            }
        }
        item("actions") {
            Column(Modifier.padding(horizontal = ScreenGutter, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (finds.left != null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(
                        if (finds.left > 0) "Scoring the Nifty 200: ${finds.left} to go" else "Scoring the Nifty 200…",
                        style = MaterialTheme.typography.labelSmall, color = Chalk500,
                    )
                } else {
                    TonalButton("Score the Nifty 200 now", onScoreMarket, Modifier.fillMaxWidth(), icon = R.drawable.ic_refresh)
                }
                TonalButton("Full rankings", onOpenRankings, Modifier.fillMaxWidth(), icon = R.drawable.ic_rank)
            }
        }
    }
}

@Composable
private fun ReportPane(
    report: StockReport,
    onOpenSymbol: (String) -> Unit,
    onOpenChart: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onOpenLearn: () -> Unit,
    tuning: com.abhinavxt.newsforge.data.StrengthTuning,
    onOpenBacktest: () -> Unit,
    insights: @Composable (StockReport) -> Unit,
) {
    var horizon by rememberSaveable { mutableStateOf(Horizon.SWING) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item("price") { PriceCard(report, { onOpenChart(report.symbol) }, { onOpenSymbol(report.symbol) }) }
        if (report.loading) {
            item("loading") {
                Row(
                    Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                    Text("Gathering from NSE, Screener.in and the news…", style = MaterialTheme.typography.bodySmall, color = Chalk500)
                }
            }
        }
        buyStrengthItems(report.strength, report.strengthComplete, horizon, { horizon = it }, onOpenLearn)
        strengthRecordItems(report.strength[horizon], report.scoreHistory, tuning, onOpenBacktest)
        item("scores-title") { SectionTitle("Rule scores by horizon") }
        item("scores") { ScoresOverview(report.scores) { horizon = it } }
        report.scores[horizon]?.let { score ->
            item("horizon") {
                SegmentedControl(
                    options = Horizon.entries.map { it.label },
                    selectedIndex = horizon.ordinal,
                    onSelect = { horizon = Horizon.entries[it] },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp),
                )
            }
            item("reasons") { ReasonsCard(score) }
        }
        report.technicals?.let { t ->
            item("tech-title") { SectionTitle("Price and technicals") }
            item("tech") { TechnicalsCard(t, report) }
        }
        item("insights") { insights(report) }
        val f = report.fundamentals
        if (f != null) {
            item("fund-title") { SectionTitle("Fundamentals", trailing = { Pill("Screener.in", Chalk500) }) }
            item("fund") { FundamentalsCard(f) }
            if (f.quarters.isNotEmpty()) {
                item("quarters-title") { SectionTitle("Quarterly results", trailing = { Pill("₹ Cr", Chalk500, monospace = true) }) }
                item("quarters") { QuartersCard(f) }
            }
            if (f.pros.isNotEmpty() || f.cons.isNotEmpty()) {
                item("proscons-title") { SectionTitle("Strengths and concerns") }
                item("proscons") { ProsConsCard(f) }
            }
            f.about?.let { about ->
                item("about-title") { SectionTitle("About") }
                item("about") {
                    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                        listOfNotNull(f.broadIndustry, f.industry).takeIf { it.isNotEmpty() }?.let {
                            Eyebrow(it.joinToString(" › "))
                        }
                        Text(about, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        } else if (report.fundamentalsMissing) {
            item("fund-missing") {
                Text(
                    "Screener.in had no page for ${report.symbol}, or could not be reached.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                    modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 12.dp),
                )
            }
        }
        if (report.webNews.isNotEmpty()) {
            item("web-title") { SectionTitle("In the news", count = report.webNews.size) }
            items(report.webNews, key = { "web:" + it.link }) { story -> WebStoryRow(story, onOpenLink) }
        }
        if (report.appStories.isNotEmpty()) {
            item("app-title") { SectionTitle("From your feeds", count = report.appStories.size) }
            items(report.appStories, key = { "app:" + it.article.id }) { scored ->
                WebStoryRow(
                    WebStory(scored.article.title, scored.article.sourceName, scored.article.link, scored.article.publishedAt),
                    onOpenLink,
                )
            }
        }
        item("disclaimer") {
            Text(
                "Scores are rules applied to public data, not advice. Check the numbers, size the " +
                    "risk and decide for yourself. Fundamentals come from Screener.in, prices from NSE, " +
                    "news from Google News.",
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp),
            )
        }
    }
}

@Composable
private fun PriceCard(report: StockReport, onOpenChart: () -> Unit, onOpenSymbol: () -> Unit) {
    val last = report.snapshot?.ltp ?: report.quote?.ltp ?: report.technicals?.last
    val change = report.quote?.changePercent
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                last?.let { "₹%,.2f".format(Locale.US, it) } ?: "—",
                style = PriceStyle,
            )
            change?.let { ChangePill(it) }
        }
        val sector = report.fundamentals?.industry ?: report.snapshot?.sectorIndex
        if (sector != null) {
            Text(sector, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
        }
        if (report.recent.size >= 2) {
            CloseLine(
                report.recent.map { it.close },
                Modifier.fillMaxWidth().height(72.dp).padding(top = 10.dp).clickable(onClickLabel = "Open the full chart", onClick = onOpenChart),
            )
            Text("Six months", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Open chart", onOpenChart, Modifier.weight(1f), icon = R.drawable.ic_chart)
            TonalButton("Alerts & plan", onOpenSymbol, Modifier.weight(1f))
        }
    }
}

@Composable
private fun CloseLine(closes: List<Double>, modifier: Modifier) {
    val color = if (closes.last() >= closes.first()) QuoteUp else QuoteDown
    Canvas(modifier) {
        val low = closes.min()
        val span = (closes.max() - low).takeIf { it > 0 } ?: 1.0
        val line = Path()
        closes.forEachIndexed { i, c ->
            val x = size.width * i / (closes.size - 1)
            val y = (size.height * (1 - (c - low) / span)).toFloat()
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        drawPath(line, color, style = Stroke(2.dp.toPx()))
    }
}

@Composable
private fun ScoresOverview(scores: Map<Horizon, StockScore>, onSelect: (Horizon) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = ScreenGutter),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Horizon.entries.forEach { h ->
            val score = scores[h]
            NfCard(Modifier.weight(1f), onClick = { onSelect(h) }, contentPadding = PaddingValues(12.dp)) {
                Eyebrow(h.label)
                Text(
                    score?.takeIf { it.verdict != Verdict.UNKNOWN }?.score?.toString() ?: "—",
                    style = PriceStyle,
                    color = score?.let { verdictColor(it.verdict) } ?: Chalk500,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    score?.verdict?.label ?: "…",
                    style = MaterialTheme.typography.labelSmall,
                    color = score?.let { verdictColor(it.verdict) } ?: Chalk500,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ReasonsCard(score: StockScore) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), rail = verdictColor(score.verdict)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(score.horizon.blurb, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.weight(1f))
        }
        ScoreBar(score.score / 100f, verdictColor(score.verdict), Modifier.fillMaxWidth().padding(vertical = 10.dp))
        if (score.verdict == Verdict.UNKNOWN) {
            Text(
                "Only %.0f%% of what this horizon reads was available.".format(Locale.US, score.coverage * 100),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        score.reasonsFor.forEach { FactorLine(it, up = true) }
        score.reasonsAgainst.forEach { FactorLine(it, up = false) }
        score.factors.filter { it.points in -0.05..0.05 }.forEach { FactorLine(it, up = null) }
    }
}

@Composable
internal fun FactorLine(factor: Factor, up: Boolean?) {
    Row(Modifier.padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            when (up) {
                true -> "▲"
                false -> "▼"
                null -> "•"
            },
            color = when (up) {
                true -> QuoteUp
                false -> QuoteDown
                null -> Chalk500
            },
            style = MaterialTheme.typography.bodySmall,
        )
        Column {
            Text(factor.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            Text(factor.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TechnicalsCard(t: Technicals, report: StockReport) {
    Column(Modifier.padding(horizontal = ScreenGutter), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val returns = Technicals.PERIODS.mapNotNull { (label, _) -> t.returns[label]?.let { label to it } }
        if (returns.isNotEmpty()) {
            StatStrip(returns.take(4).map { (label, r) -> Stat(label, "%+.1f%%".format(Locale.US, r), color = moveColor(r, 1)) })
        }
        NfCard {
            t.rsi?.let { KeyValue("RSI (14)", "%.0f".format(Locale.US, it)) }
            listOf("20-day avg" to t.sma20, "50-day avg" to t.sma50, "200-day avg" to t.sma200).forEach { (label, value) ->
                value?.let {
                    KeyValue(label, "%,.2f %s".format(Locale.US, it, if (t.last >= it) "▲" else "▼"), valueColor = if (t.last >= it) QuoteUp else QuoteDown)
                }
            }
            if (t.yearHigh != null && t.yearLow != null) {
                KeyValue("52-week range", "%,.0f – %,.0f".format(Locale.US, t.yearLow, t.yearHigh))
            }
            t.belowHighPercent?.let { KeyValue("Below 52-week high", "%.1f%%".format(Locale.US, it)) }
            t.atrPercent?.let { KeyValue("Typical daily range", "%.1f%%".format(Locale.US, it)) }
            t.volumeRatio?.let { KeyValue("Volume, 5 days vs 50", "%.2f×".format(Locale.US, it)) }
            report.snapshot?.deliveryPercent?.let { KeyValue("Delivery today", "%.0f%%".format(Locale.US, it)) }
            report.quote?.relativeVolume?.let { KeyValue("Volume vs normal now", "%.1f×".format(Locale.US, it)) }
            report.snapshot?.vwap?.let { vwap ->
                val above = (report.snapshot.ltp) >= vwap
                KeyValue("VWAP", "%,.2f %s".format(Locale.US, vwap, if (above) "▲" else "▼"), valueColor = if (above) QuoteUp else QuoteDown)
            }
            if (report.hits.isNotEmpty()) {
                Text(
                    "Scans firing: " + report.hits.joinToString { it.rule.name },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun FundamentalsCard(f: Fundamentals) {
    Column(Modifier.padding(horizontal = ScreenGutter), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StatStrip(
            listOfNotNull(
                f.marketCapCrore?.let { Stat("Mkt cap", crore(it)) },
                f.pe?.let { Stat("P/E", "%.1f".format(Locale.US, it)) },
                f.roe?.let { Stat("ROE", "%.1f%%".format(Locale.US, it)) },
                f.roce?.let { Stat("ROCE", "%.1f%%".format(Locale.US, it)) },
            )
        )
        NfCard {
            f.priceToBook?.let { KeyValue("Price / book", "%.2f".format(Locale.US, it)) }
            f.dividendYield?.let { KeyValue("Dividend yield", "%.2f%%".format(Locale.US, it)) }
            growthLine("Sales growth", f.salesGrowth)
            growthLine("Profit growth", f.profitGrowth)
            growthLine("Return on equity", f.roeHistory)
            growthLine("Share price CAGR", f.priceCagr)
            f.promoterHolding?.let { held ->
                val change = f.promoterChange
                KeyValue(
                    "Promoters",
                    "%.1f%%".format(Locale.US, held) + (change?.let { " (%+.1f in a year)".format(Locale.US, it) } ?: ""),
                    valueColor = when {
                        change == null -> MaterialTheme.colorScheme.onSurface
                        change <= -1 -> QuoteDown
                        change >= 1 -> QuoteUp
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                )
            }
            f.fiiHolding?.let { KeyValue("Foreign institutions", "%.1f%%".format(Locale.US, it)) }
            f.diiHolding?.let { KeyValue("Domestic institutions", "%.1f%%".format(Locale.US, it)) }
        }
    }
}

@Composable
private fun growthLine(label: String, table: Map<String, Double>) {
    if (table.isEmpty()) return
    val order = listOf("3 Years", "5 Years", "TTM", "Last Year", "1 Year", "10 Years")
    val parts = order.mapNotNull { k -> table[k]?.let { "${shortPeriod(k)} %.0f%%".format(Locale.US, it) } }.take(3)
    KeyValue(label, parts.joinToString("  "))
}

private fun shortPeriod(label: String): String = when (label) {
    "10 Years" -> "10y"
    "5 Years" -> "5y"
    "3 Years" -> "3y"
    "1 Year", "Last Year" -> "1y"
    else -> label
}

@Composable
private fun QuartersCard(f: Fundamentals) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        Row(Modifier.fillMaxWidth()) {
            Text("", Modifier.weight(1.2f))
            Text("Sales", style = NumStyle, color = Chalk500, modifier = Modifier.weight(1f))
            Text("Profit", style = NumStyle, color = Chalk500, modifier = Modifier.weight(1f))
        }
        f.quarters.takeLast(5).reversed().forEach { q ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(q.period, style = NumStyle, modifier = Modifier.weight(1.2f))
                Text(q.sales?.let { "%,.0f".format(Locale.US, it) } ?: "—", style = NumStyle, modifier = Modifier.weight(1f))
                Text(
                    q.netProfit?.let { "%,.0f".format(Locale.US, it) } ?: "—",
                    style = NumStyle,
                    color = if ((q.netProfit ?: 0.0) < 0) QuoteDown else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        val yoy = listOfNotNull(
            f.salesYoY?.let { "sales %+.0f%%".format(Locale.US, it) },
            f.profitYoY?.let { "profit %+.0f%%".format(Locale.US, it) },
        )
        if (yoy.isNotEmpty()) {
            Text(
                "Latest quarter on a year ago: " + yoy.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun ProsConsCard(f: Fundamentals) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        f.pros.forEach { BulletLine(it, QuoteUp, "▲") }
        f.cons.forEach { BulletLine(it, QuoteDown, "▼") }
        Text("Screener's automatic checklist.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun BulletLine(text: String, color: Color, mark: String) {
    Row(Modifier.padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(mark, color = color, style = MaterialTheme.typography.bodySmall)
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun WebStoryRow(story: WebStory, onOpenLink: (String) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { onOpenLink(story.link) }
            .padding(horizontal = ScreenGutter + 2.dp, vertical = 10.dp),
    ) {
        Text(story.title, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        val meta = listOfNotNull(
            story.source,
            story.publishedAtMillis?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) },
        )
        if (meta.isNotEmpty()) {
            Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

internal fun verdictColor(verdict: Verdict): Color = when (verdict) {
    Verdict.STRONG, Verdict.FAVOURABLE -> QuoteUp
    Verdict.NEUTRAL -> Accent
    Verdict.WEAK -> CatPolicy
    Verdict.AVOID -> QuoteDown
    Verdict.UNKNOWN -> Chalk500
}

/** ₹ crore in the Indian way: 10,02,646 Cr reads as ₹10.0 L Cr. */
internal fun crore(value: Double): String = when {
    value >= 100_000 -> "₹%.1fL Cr".format(Locale.US, value / 100_000)
    value >= 1_000 -> "₹%,.0fk Cr".format(Locale.US, value / 1_000)
    else -> "₹%,.0f Cr".format(Locale.US, value)
}
