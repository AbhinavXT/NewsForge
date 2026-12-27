package com.abhinavxt.newsforge.ui.research

import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.core.research.Periods
import com.abhinavxt.newsforge.core.research.ResultReadings
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScoreBar
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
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

/** Finds a stock: search by name or ticker, or pick from the best scores. Each opens its own page. */
@Composable
fun ResearchScreen(
    state: ResearchUiState,
    onQueryChange: (String) -> Unit,
    onOpenSymbol: (String) -> Unit,
    onOpenRankings: () -> Unit,
    onScoreMarket: () -> Unit,
    onBack: () -> Unit,
    tuning: com.abhinavxt.newsforge.data.StrengthTuning,
) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = "Research",
            subtitle = "Any NSE stock, from public sources",
            onBack = onBack,
            actions = { IconCircleButton(R.drawable.ic_rank, "Rankings", onOpenRankings) },
        )
        SearchPane(state, onQueryChange, onOpenSymbol, onOpenRankings, tuning, onScoreMarket)
    }
}

@Composable
private fun SearchPane(
    state: ResearchUiState,
    onQueryChange: (String) -> Unit,
    onOpen: (String) -> Unit,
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
            FindsPane(state.finds, tuning, onOpen, onScoreMarket, onOpenRankings)
            return
        }
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            items(state.matches, key = { it.symbol }) { match ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpen(match.symbol) }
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

/** The buy-strength score with every point behind it, the rule scores for each horizon, and the technicals they read. */
internal fun LazyListScope.scoreItems(
    report: StockReport,
    horizon: Horizon,
    onHorizon: (Horizon) -> Unit,
    tuning: com.abhinavxt.newsforge.data.StrengthTuning,
    onOpenLearn: () -> Unit,
    onOpenBacktest: () -> Unit,
    onRefresh: () -> Unit,
) {
    item("score-status") {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = ScreenGutter + 2.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (report.loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(
                if (report.loading) "Gathering from NSE, Screener.in and the news…"
                else report.updatedAtMillis?.let { "Scored at " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) }.orEmpty(),
                style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.weight(1f),
            )
            IconCircleButton(R.drawable.ic_refresh, "Score again", onRefresh)
        }
    }
    buyStrengthItems(report.strength, report.strengthComplete, horizon, onHorizon, onOpenLearn, tuning, report.updatedAtMillis)
    strengthRecordItems(report.strength[horizon], report.scoreHistory, tuning, onOpenBacktest)
    if (report.scores.isNotEmpty()) {
        item("scores-title") { SectionTitle("Rule scores by horizon") }
        item("scores") { ScoresOverview(report.scores, onHorizon) }
    }
    report.scores[horizon]?.let { score -> item("reasons") { ReasonsCard(score) } }
    report.technicals?.let { t ->
        item("tech-title") { SectionTitle("Price and technicals") }
        item("tech") { TechnicalsCard(t, report) }
    }
    item("disclaimer") {
        Text(
            "Scores are rules applied to public data, not advice. Check the numbers, size the " +
                "risk and decide for yourself.",
            style = MaterialTheme.typography.bodySmall,
            color = Chalk500,
            modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp),
        )
    }
}

/** The company's accounts, results, strengths, concerns and what it does, from Screener. */
internal fun LazyListScope.accountItems(report: StockReport) {
    val f = report.fundamentals
    if (f != null) {
        item("fund-title") { SectionTitle("Fundamentals", trailing = { Pill("Screener.in", Chalk500) }) }
        item("fund") { FundamentalsCard(f) }
        if (f.quarters.isNotEmpty()) {
            item("quarters-title") {
                val title = when (Periods.noun(f.quarters)) { "quarter" -> "Quarterly results"; "half year" -> "Half-yearly results"; else -> "Results" }
                SectionTitle(title, trailing = { Pill("₹ Cr", Chalk500, monospace = true) })
            }
            item("quarters") { QuartersCard(f) }
        }
        trendItems(f)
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
}

/** What the web says about the company, beyond the app's own feeds. */
internal fun LazyListScope.webNewsItems(report: StockReport, onOpenLink: (String) -> Unit) {
    if (report.webNews.isEmpty()) return
    item("web-title") { SectionTitle("Across the web", count = report.webNews.size) }
    items(report.webNews, key = { "web:" + it.link }) { story -> WebStoryRow(story, onOpenLink) }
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
    var sales by rememberSaveable { mutableStateOf(false) }
    val lines = remember(f) { ResultReadings.lines(f.quarters) }
    val pick: (com.abhinavxt.newsforge.core.research.Quarter) -> Double? = { if (sales) it.sales else it.netProfit }
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        ResultReadings.of(f.quarters)?.let { r ->
            Text(r.text, style = MaterialTheme.typography.titleSmall, color = when (r.good) { true -> QuoteUp; false -> QuoteDown; null -> MaterialTheme.colorScheme.onSurface })
            Text("${r.period}, against a year earlier", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NfChip("Profit", selected = !sales, onClick = { sales = false })
            NfChip("Sales", selected = sales, onClick = { sales = true })
        }
        // The table under it says the same to a screen reader.
        val biggest = f.quarters.maxOf { kotlin.math.abs(pick(it) ?: 0.0) }.takeIf { it > 0 } ?: 1.0
        Row(Modifier.fillMaxWidth().height(96.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
            f.quarters.forEachIndexed { i, q ->
                val v = pick(q) ?: 0.0
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.fillMaxWidth().height((76 * kotlin.math.abs(v) / biggest).coerceAtLeast(2.0).dp)
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(if (v < 0) QuoteDown else MaterialTheme.colorScheme.primary.copy(alpha = if (i == f.quarters.lastIndex) 1f else 0.45f)),
                    )
                    Text(q.period.take(3), style = MaterialTheme.typography.labelSmall, color = Chalk500, maxLines = 1)
                }
            }
        }
        if (f.quarters.any { (pick(it) ?: 0.0) < 0 }) Text("Red bars are losses.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Text("", Modifier.weight(1.1f))
            for (label in listOf("Sales", "Profit")) Text(label, style = NumStyle, color = Chalk500, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
        lines.takeLast(5).reversed().forEach { l ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(l.quarter.period, style = NumStyle, modifier = Modifier.weight(1.1f))
                QuarterCell(l.quarter.sales, l.salesYoY)
                QuarterCell(l.quarter.netProfit, l.profitYoY)
            }
        }
        Text("The small figure is the change on the same ${Periods.noun(f.quarters)} a year before.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
internal fun RowScope.QuarterCell(value: Double?, growth: Double?) = Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
    Text(value?.let { "%,.0f".format(Locale.US, it) } ?: "—", style = NumStyle, color = if ((value ?: 0.0) < 0) QuoteDown else MaterialTheme.colorScheme.onSurface)
    growth?.let { Text("%+.0f%%".format(Locale.US, it), style = MaterialTheme.typography.labelSmall, color = if (it >= 0) QuoteUp else QuoteDown) }
}

@Composable
private fun ProsConsCard(f: Fundamentals) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        f.pros.forEach { BulletLine(it, QuoteUp, "▲") }
        f.cons.forEach { BulletLine(it, QuoteDown, "▼") }
        Text("Screener.in's automatic checklist.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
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
