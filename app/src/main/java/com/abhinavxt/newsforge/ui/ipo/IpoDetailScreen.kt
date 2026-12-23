package com.abhinavxt.newsforge.ui.ipo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.ipo.BidBookRow
import com.abhinavxt.newsforge.core.ipo.Financials
import com.abhinavxt.newsforge.core.ipo.GmpPoint
import com.abhinavxt.newsforge.core.ipo.IpoBoard
import com.abhinavxt.newsforge.core.ipo.IpoCheck
import com.abhinavxt.newsforge.core.ipo.IpoDetail
import com.abhinavxt.newsforge.core.ipo.SubscriptionDay
import com.abhinavxt.newsforge.core.ipo.TextTable
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.PriceStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.time.LocalDate
import java.util.Locale

@Composable
fun IpoDetailScreen(
    state: IpoDetailUiState,
    onRefresh: () -> Unit,
    onOpenLink: (String) -> Unit,
    onOpenSymbol: (String) -> Unit,
    onBack: () -> Unit,
) {
    val d = state.detail
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = d?.name ?: state.name,
            subtitle = d?.let { listOfNotNull(it.sector, it.city).joinToString(" · ").ifEmpty { null } } ?: "IPO",
            onBack = onBack,
            actions = { IconCircleButton(R.drawable.ic_refresh, "Refresh", onRefresh) },
        )
        if (d == null) {
            if (state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                EmptyState(
                    icon = R.drawable.ic_ipo,
                    title = "Could not load this issue",
                    body = "investorgain did not answer. Try again in a moment.",
                    actionLabel = "Try again",
                    onAction = onRefresh,
                )
            }
            return
        }
        Body(state, d, onOpenLink, onOpenSymbol)
    }
}

@Composable
private fun Body(state: IpoDetailUiState, d: IpoDetail, onOpenLink: (String) -> Unit, onOpenSymbol: (String) -> Unit) {
    val today = LocalDate.now(MarketClock.ZONE)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        item("head") { Headline(d) }
        if (state.checks.isNotEmpty()) {
            item("checks-t") { SectionTitle("What stands out") }
            item("checks") { Checks(state.checks) }
        }
        if (d.gmpHistory.isNotEmpty()) {
            item("gmp-t") { SectionTitle("Grey-market premium", trailing = { Pill("unofficial", Chalk500) }) }
            item("gmp") { GmpCard(d) }
        }
        if (d.subscription.isNotEmpty()) {
            item("sub-t") { SectionTitle("Subscription", trailing = { Pill("times", Chalk500, monospace = true) }) }
            item("sub") { SubscriptionCard(d.subscription) }
        }
        if (state.bidBook.isNotEmpty()) {
            item("book-t") { SectionTitle("NSE bid book", trailing = { Pill("exchange", Chalk500) }) }
            item("book") { BidBookCard(state.bidBook) }
        }
        item("tl-t") { SectionTitle("Timeline") }
        item("tl") { Timeline(d, today) }
        item("issue-t") { SectionTitle("Issue details") }
        item("issue") { IssueCard(d) }
        if (d.reservation.isNotEmpty()) {
            item("res-t") { SectionTitle("Who gets the shares") }
            item("res") { ReservationCard(d) }
        }
        item("val-t") { SectionTitle("Valuation and ratios") }
        item("val") { ValuationCard(d) }
        d.financials?.let { f ->
            item("fin-t") { SectionTitle("Financials", trailing = { Pill("₹ Cr", Chalk500, monospace = true) }) }
            item("fin") { FinancialsCard(f) }
        }
        if (d.objects.isNotEmpty()) {
            item("obj-t") { SectionTitle("What the money is for") }
            item("obj") { ObjectsCard(d) }
        }
        d.peers?.let { peers ->
            item("peer-t") { SectionTitle("Listed peers") }
            item("peer") { TableCard(peers, dropLast = 1) }
        }
        if (d.about.isNotBlank() || d.description.isNotBlank()) {
            item("about-t") { SectionTitle("About the company") }
            item("about") { AboutCard(d) }
        }
        item("people-t") { SectionTitle("Promoters, managers, registrar") }
        item("people") { PeopleCard(d) }
        d.anchors?.let { anchors ->
            item("anchor-t") { SectionTitle("Anchor investors", count = anchors.rows.size) }
            item("anchor") { AnchorCard(d, anchors) }
        }
        if (d.reviews.isNotEmpty()) {
            item("rev-t") { SectionTitle("Reviews") }
            item("rev") {
                NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                    d.reviews.forEach { r ->
                        Row(
                            Modifier.fillMaxWidth().then(if (r.link != null) Modifier.clickable { onOpenLink(r.link) } else Modifier)
                                .padding(vertical = 4.dp),
                        ) {
                            Text(r.reviewer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Text(r.recommendation, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = reviewColor(r.recommendation))
                        }
                    }
                }
            }
        }
        item("docs-t") { SectionTitle("Documents and links") }
        item("docs") { LinksCard(d, onOpenLink) }
        d.symbol?.takeIf { d.listingPrice != null }?.let { symbol ->
            item("open") {
                TonalButton(
                    "Open $symbol: chart, alerts and planner",
                    onClick = { onOpenSymbol(symbol) },
                    icon = R.drawable.ic_chart,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 12.dp),
                )
            }
        }
        if (state.news.isNotEmpty()) {
            item("news-t") { SectionTitle("In the news", count = state.news.size) }
            items(state.news, key = { "n:" + it.link }) { StoryRow(it, onOpenLink) }
        }
        item("foot") {
            Note(
                "Issue data from investorgain.com" + (d.updated?.let { " (updated $it)" } ?: "") +
                    ", bid book from NSE, news from Google News. The grey-market premium is hearsay, " +
                    "and the checks above are rules on public numbers, not advice. Read the RHP before applying.",
            )
        }
    }
}

@Composable
private fun Headline(d: IpoDetail) {
    val gmp = d.latestGmp
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill(if (d.board == IpoBoard.SME) "SME" else "Mainboard", if (d.board == IpoBoard.SME) CatPolicy else Accent)
            d.statusText?.let { Pill(it, Chalk500) }
            d.listingAt?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500) }
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                when {
                    d.finalPrice != null -> rupees(d.finalPrice)
                    d.priceLow != null && d.priceHigh != null && d.priceLow != d.priceHigh ->
                        "₹%s–%s".format(Locale.US, plain(d.priceLow), plain(d.priceHigh))
                    else -> d.priceHigh?.let { rupees(it) } ?: "—"
                },
                style = PriceStyle,
            )
            Text(if (d.finalPrice != null) "issue price" else "price band", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(bottom = 4.dp))
        }
        d.listingPrice?.let { lp ->
            val gain = d.listingGainPercent
            Text(
                "Listed at ${rupees(lp)}" + (gain?.let { " (%+.1f%%)".format(Locale.US, it) } ?: ""),
                style = NumStyle,
                color = if ((gain ?: 0.0) >= 0) QuoteUp else QuoteDown,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        StatStrip(
            listOfNotNull(
                gmp?.let { Stat("GMP", rupees(it.gmp, signed = true), d.gmpPercent?.let { p -> "%+.1f%%".format(Locale.US, p) }, gmpColor(it.gmp)) },
                gmp?.estimatedListing?.let { Stat("Est. listing", rupees(it)) },
                d.latestSubscription?.total?.let { Stat("Subscribed", "%.2f×".format(Locale.US, it)) },
                d.sizeCrore?.let { Stat("Size", "₹%,.0f".format(Locale.US, it), "crore") },
            ),
            Modifier.padding(top = 12.dp),
        )
        val perLot = gmp?.gmp?.let { g -> d.lotSize?.let { g * it } }
        val lines = listOfNotNull(
            d.lotSize?.let { lot -> "Lot $lot shares" + (d.minAmount?.let { " · min ${compactRupees(it)}" } ?: "") },
            perLot?.let { "Grey market implies ${rupees(it, signed = true)} a lot on listing" },
        )
        lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp)) }
        if (d.summary.isNotBlank()) {
            Text(d.summary.lineSequence().first(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun Checks(checks: List<IpoCheck>) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        checks.forEach { c ->
            Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when (c.tone) { 1 -> "▲"; -1 -> "▼"; else -> "•" },
                    color = when (c.tone) { 1 -> QuoteUp; -1 -> QuoteDown; else -> Chalk500 },
                    style = MaterialTheme.typography.bodySmall,
                )
                Column {
                    Text(c.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Text(c.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun GmpCard(d: IpoDetail) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        if (d.gmpHistory.size >= 2) {
            GmpChart(d.gmpHistory, Modifier.fillMaxWidth().height(120.dp))
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(day(d.gmpHistory.first().date), style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.weight(1f))
                Text(day(d.gmpHistory.last().date), style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Header("Date", 1.2f); Header("GMP", 1f); Header("Est. listing", 1.2f); Header("Sauda", 1.3f)
        }
        d.gmpHistory.asReversed().forEach { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(day(p.date), style = NumStyle, modifier = Modifier.weight(1.2f))
                Text(rupees(p.gmp, signed = true), style = NumStyle, color = gmpColor(p.gmp), modifier = Modifier.weight(1f))
                Text(p.estimatedListing?.let { rupees(it) } ?: "—", style = NumStyle, modifier = Modifier.weight(1.2f))
                Text(p.subjectToSauda ?: "—", style = NumStyle, color = Chalk500, modifier = Modifier.weight(1.3f))
            }
        }
        d.gmpTrendNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 8.dp)) }
        Text(
            "Sauda: what dealers pay for a whole application before allotment, for small / big HNI forms.",
            style = MaterialTheme.typography.labelSmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** The premium day by day, with a dashed zero line: above it dealers expect a gain. */
@Composable
private fun GmpChart(points: List<GmpPoint>, modifier: Modifier) {
    val up = QuoteUp
    val down = QuoteDown
    val grid = Hairline
    Canvas(modifier) {
        val values = points.map { it.gmp }
        val hi = maxOf(values.max(), 0.0)
        val lo = minOf(values.min(), 0.0)
        val span = (hi - lo).takeIf { it > 0 } ?: 1.0
        val pad = 6.dp.toPx()
        fun x(i: Int) = pad + (size.width - 2 * pad) * i / (points.size - 1).coerceAtLeast(1)
        fun y(v: Double) = pad + ((hi - v) / span * (size.height - 2 * pad)).toFloat()
        drawLine(grid, Offset(0f, y(0.0)), Offset(size.width, y(0.0)), strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        val color = if (values.last() >= 0) up else down
        val path = Path()
        values.forEachIndexed { i, v -> if (i == 0) path.moveTo(x(i), y(v)) else path.lineTo(x(i), y(v)) }
        drawPath(path, color, style = Stroke(width = 2.dp.toPx()))
        values.forEachIndexed { i, v -> drawCircle(color, radius = 3.dp.toPx(), center = Offset(x(i), y(v))) }
    }
}

@Composable
private fun SubscriptionCard(days: List<SubscriptionDay>) {
    val last = days.last()
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        Eyebrow("As of ${last.at}")
        val bars = listOfNotNull(
            last.qib?.let { "QIB" to it },
            last.nii?.let { "NII" to it },
            last.bigNii?.let { "  bNII" to it },
            last.smallNii?.let { "  sNII" to it },
            last.retail?.let { "Retail" to it },
            last.employee?.let { "Employee" to it },
            last.shareholder?.let { "Shareholder" to it },
            last.total?.let { "Total" to it },
        )
        val max = bars.maxOfOrNull { it.second }?.coerceAtLeast(1.0) ?: 1.0
        bars.forEach { (label, times) -> TimesBar(label, times, max, bold = label == "Total") }
        last.bidAmountCrore?.let {
            Text("Bids worth ₹%,.0f Cr".format(Locale.US, it), style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
        }
        if (days.size > 1) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Header("Day", 1.6f); Header("QIB", 1f); Header("NII", 1f); Header("Retail", 1f); Header("Total", 1f)
            }
            days.forEach { s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(s.at.substringBeforeLast(' ').let { it.substringBeforeLast(' ') }, style = NumStyle, maxLines = 1, modifier = Modifier.weight(1.6f))
                    listOf(s.qib, s.nii, s.retail, s.total).forEach { v ->
                        Text(v?.let { "%.2f".format(Locale.US, it) } ?: "—", style = NumStyle, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun TimesBar(label: String, times: Double, max: Double, bold: Boolean = false) {
    val color = when {
        times >= 1 -> QuoteUp
        else -> CatPolicy
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = if (bold) FontWeight.Bold else null, modifier = Modifier.width(92.dp))
        Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Hairline)) {
            Box(
                Modifier.fillMaxHeight().fillMaxWidth((times / max).toFloat().coerceIn(0.02f, 1f))
                    .clip(RoundedCornerShape(4.dp)).background(color),
            )
        }
        Text("%.2f×".format(Locale.US, times), style = NumStyle, fontWeight = if (bold) FontWeight.Bold else null, modifier = Modifier.width(72.dp).padding(start = 8.dp))
    }
}

@Composable
private fun BidBookCard(rows: List<BidBookRow>) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        Row(Modifier.fillMaxWidth()) { Header("Category", 2.4f); Header("Offered", 1f); Header("Bid", 1f); Header("×", 0.7f) }
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp, horizontal = 0.dp)) {
                Text(
                    r.category,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (r.depth == 0) MaterialTheme.colorScheme.onSurface else Chalk500,
                    fontWeight = if (r.depth == 0) FontWeight.Bold else null,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(2.4f).padding(start = (r.depth * 10).dp),
                )
                Text(r.offered?.let(::shares) ?: "", style = NumStyle, modifier = Modifier.weight(1f))
                Text(r.bid?.let(::shares) ?: "—", style = NumStyle, modifier = Modifier.weight(1f))
                Text(r.times?.let { "%.2f".format(Locale.US, it) } ?: "", style = NumStyle, modifier = Modifier.weight(0.7f))
            }
        }
        Text("NSE's book only; BSE bids are not in it, so totals run below the combined figure.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Timeline(d: IpoDetail, today: LocalDate) {
    val steps = d.dates.milestones()
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        if (steps.isEmpty()) Text("Dates not announced yet.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
        val next = steps.firstOrNull { !it.second.isBefore(today) }
        steps.forEach { (label, date) ->
            val past = date.isBefore(today)
            val isNext = next?.first == label
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(10.dp).clip(RoundedCornerShape(5.dp))
                        .background(if (isNext) Accent else if (past) Chalk500 else Hairline),
                )
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (past) Chalk500 else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (isNext) FontWeight.Bold else null,
                    modifier = Modifier.weight(1f).padding(start = 10.dp),
                )
                Text(
                    fullDay(date) + if (date == today) " · today" else "",
                    style = NumStyle,
                    color = if (isNext) Accent else if (past) Chalk500 else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun IssueCard(d: IpoDetail) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        d.method?.let { KeyValue("Issue type", it) }
        d.sizeCrore?.let { size ->
            KeyValue("Issue size", "₹%,.2f Cr".format(Locale.US, size) + (d.sharesOffered?.let { " (${shares(it)} sh)" } ?: ""))
        }
        d.freshCrore?.let { KeyValue("Fresh issue", "₹%,.2f Cr".format(Locale.US, it)) }
        d.ofsCrore?.let { KeyValue("Offer for sale", "₹%,.2f Cr".format(Locale.US, it)) }
        d.faceValue?.let { KeyValue("Face value", rupees(it) + " a share") }
        d.lotSize?.let { KeyValue("Lot", "$it shares") }
        d.minAmount?.let { KeyValue("Retail minimum", compactRupees(it)) }
        d.retailMax?.let { KeyValue("Retail maximum", it) }
        d.smallHniMin?.let { KeyValue("sNII minimum", it + (d.smallHniMinAmount?.let { a -> " · ${compactRupees(a)}" } ?: "")) }
        d.bigHniMin?.let { KeyValue("bNII minimum", it + (d.bigHniMinAmount?.let { a -> " · ${compactRupees(a)}" } ?: "")) }
        d.listingAt?.let { KeyValue("Lists on", it) }
        d.symbol?.let { KeyValue("NSE symbol", it) }
        d.bseCode?.let { KeyValue("BSE code", it) }
        d.isin?.let { KeyValue("ISIN", it) }
    }
}

@Composable
private fun ReservationCard(d: IpoDetail) {
    val total = d.reservation.filterNot { it.category.startsWith(" ") }.sumOf { it.shares }.takeIf { it > 0 }
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        d.reservation.forEach { r ->
            val pct = total?.let { r.shares * 100.0 / it }
            KeyValue(r.category, shares(r.shares) + (pct?.let { "  %.1f%%".format(Locale.US, it) } ?: ""))
        }
        if (d.promoterPre != null || d.promoterPost != null) {
            KeyValue(
                "Promoter holding",
                listOfNotNull(d.promoterPre?.let { "%.2f%%".format(Locale.US, it) }, d.promoterPost?.let { "%.2f%%".format(Locale.US, it) }).joinToString(" → "),
            )
        }
    }
}

@Composable
private fun ValuationCard(d: IpoDetail) {
    val k = d.kpis
    Column(Modifier.padding(horizontal = ScreenGutter), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StatStrip(
            listOfNotNull(
                d.marketCapCrore?.let { Stat("Mkt cap", "₹%,.0f Cr".format(Locale.US, it)) },
                (d.pePost ?: d.pePre)?.let { Stat(if (d.pePost != null) "P/E post" else "P/E", "%.1f".format(Locale.US, it)) },
                k.roe?.let { Stat("ROE", "%.1f%%".format(Locale.US, it)) },
                k.debtEquity?.let { Stat("Debt/eq", "%.2f".format(Locale.US, it)) },
            ),
        )
        NfCard {
            d.pePre?.let { KeyValue("P/E on pre-issue EPS", "%.2f".format(Locale.US, it)) }
            d.pePost?.let { KeyValue("P/E on post-issue EPS", "%.2f".format(Locale.US, it)) }
            k.priceToBook?.let { KeyValue("Price / book", "%.2f".format(Locale.US, it)) }
            k.roce?.let { KeyValue("ROCE", "%.2f%%".format(Locale.US, it)) }
            k.ronw?.let { KeyValue("RoNW", "%.2f%%".format(Locale.US, it)) }
            k.patMargin?.let { KeyValue("PAT margin", "%.2f%%".format(Locale.US, it)) }
            k.ebitdaMargin?.let { KeyValue("EBITDA margin", "%.2f%%".format(Locale.US, it)) }
            k.epsPre?.let { KeyValue("EPS pre / post", "%.2f".format(Locale.US, it) + (k.epsPost?.let { p -> " / %.2f".format(Locale.US, p) } ?: "")) }
            k.navPerShare?.let { KeyValue("Book value a share", rupees(it)) }
            k.asOf?.let { Text("KPIs as of ${fullDay(it)}.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp)) }
        }
    }
}

@Composable
private fun FinancialsCard(f: Financials) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Column {
                Text("", style = NumStyle, modifier = Modifier.padding(vertical = 3.dp))
                f.rows.forEach { (label, _) ->
                    Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1, modifier = Modifier.width(128.dp).padding(vertical = 3.dp))
                }
            }
            f.periods.forEachIndexed { i, period ->
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 12.dp)) {
                    Text(period.replace(Regex("^\\d+\\s+"), ""), style = NumStyle, color = Chalk500, modifier = Modifier.padding(vertical = 3.dp))
                    f.rows.forEach { (_, values) ->
                        val v = values.getOrNull(i)
                        Text(
                            v?.let { "%,.1f".format(Locale.US, it) } ?: "—",
                            style = NumStyle,
                            color = if ((v ?: 0.0) < 0) QuoteDown else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(vertical = 3.dp),
                        )
                    }
                }
            }
        }
        f.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 8.dp)) }
    }
}

@Composable
private fun ObjectsCard(d: IpoDetail) {
    val total = d.objects.mapNotNull { it.amountCrore }.sum().takeIf { it > 0 }
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        d.objects.forEachIndexed { i, o ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${i + 1}.", style = NumStyle, color = Chalk500)
                Text(o.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Text(o.amountCrore?.let { "%,.1f".format(Locale.US, it) } ?: "", style = NumStyle)
            }
        }
        total?.let { Text("₹%,.1f Cr earmarked".format(Locale.US, it), style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp)) }
    }
}

@Composable
private fun TableCard(table: TextTable, dropLast: Int = 0) {
    val keep = (table.headers.size - dropLast).coerceAtLeast(1)
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for (col in 0 until keep) {
                Column(horizontalAlignment = if (col == 0) Alignment.Start else Alignment.End, modifier = Modifier.padding(end = 12.dp)) {
                    Text(table.headers.getOrNull(col).orEmpty(), style = MaterialTheme.typography.labelSmall, color = Chalk500, maxLines = 1, modifier = Modifier.padding(vertical = 3.dp))
                    table.rows.forEachIndexed { r, row ->
                        Text(
                            row.getOrNull(col).orEmpty().ifBlank { "—" },
                            style = if (col == 0) MaterialTheme.typography.bodySmall else NumStyle,
                            fontWeight = if (r == 0) FontWeight.Bold else null,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(vertical = 3.dp).then(if (col == 0) Modifier.width(150.dp) else Modifier),
                        )
                    }
                }
            }
        }
        Text("First row is the issuer. Scroll sideways for more columns.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun AboutCard(d: IpoDetail) {
    var expanded by rememberSaveable(d.id) { mutableStateOf(false) }
    val full = listOf(d.about, d.description).filter { it.isNotBlank() }.distinct().joinToString("\n\n")
    NfCard(Modifier.padding(horizontal = ScreenGutter), onClick = { expanded = !expanded }) {
        listOfNotNull(d.sector, d.incorporated?.let { "since $it" }, d.city, d.state).takeIf { it.isNotEmpty() }?.let {
            Eyebrow(it.joinToString(" · "))
        }
        Text(
            full,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = if (expanded) Int.MAX_VALUE else 8,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(if (expanded) "Show less" else "Read more", style = MaterialTheme.typography.labelMedium, color = Accent, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun PeopleCard(d: IpoDetail) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        if (d.promoters.isNotEmpty()) Stacked("Promoters", d.promoters.joinToString(", "))
        if (d.leadManagers.isNotEmpty()) Stacked("Lead managers", d.leadManagers.joinToString(", "))
        d.registrar?.let { Stacked("Registrar", it) }
        d.registrarEmail?.let { Stacked("Registrar email", it) }
        d.address?.let { Stacked("Registered office", it) }
        d.phone?.let { Stacked("Phone", it) }
        d.email?.let { Stacked("Email", it) }
    }
}

/** Label over value, for text too long to share a row with its label. */
@Composable
private fun Stacked(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Chalk500)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AnchorCard(d: IpoDetail, anchors: TextTable) {
    var expanded by rememberSaveable(d.id) { mutableStateOf(false) }
    val nameCol = anchors.headers.indexOfFirst { it.contains("Anchor", ignoreCase = true) }.takeIf { it >= 0 } ?: 1
    val amountCol = anchors.headers.indexOfFirst { it.contains("Amt", ignoreCase = true) }
    val shown = if (expanded) anchors.rows else anchors.rows.take(8)
    NfCard(Modifier.padding(horizontal = ScreenGutter), onClick = { expanded = !expanded }) {
        d.anchorNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(bottom = 6.dp)) }
        shown.forEach { row ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(row.getOrNull(nameCol).orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (amountCol >= 0) Text("₹" + row.getOrNull(amountCol).orEmpty() + " Cr", style = NumStyle)
            }
        }
        if (anchors.rows.size > 8) {
            Text(if (expanded) "Show fewer" else "Show all ${anchors.rows.size}", style = MaterialTheme.typography.labelMedium, color = Accent, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun LinksCard(d: IpoDetail, onOpenLink: (String) -> Unit) {
    val links = listOfNotNull(
        d.rhp?.let { "Red herring prospectus (RHP)" to it },
        d.drhp?.let { "Draft prospectus (DRHP)" to it },
        d.anchorList?.let { "Anchor investor list" to it },
        d.website?.let { "Company website" to it },
        "Full page on investorgain" to d.pageUrl,
    )
    NfCard(Modifier.padding(horizontal = ScreenGutter), contentPadding = PaddingValues(vertical = 6.dp)) {
        links.forEach { (label, url) ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpenLink(url) }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = Accent, modifier = Modifier.weight(1f))
                Text("↗", color = Chalk500)
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Header(text: String, weight: Float) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.weight(weight))
}

@Composable
private fun reviewColor(text: String): Color = when {
    text.contains("avoid", ignoreCase = true) || text.contains("not", ignoreCase = true) -> QuoteDown
    text.contains("apply", ignoreCase = true) || text.contains("subscribe", ignoreCase = true) -> QuoteUp
    else -> Chalk500
}

private fun plain(v: Double) = if (v == Math.floor(v)) "%,.0f".format(Locale.US, v) else "%,.2f".format(Locale.US, v)
