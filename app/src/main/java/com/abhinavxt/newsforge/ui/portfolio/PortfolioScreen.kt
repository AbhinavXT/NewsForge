package com.abhinavxt.newsforge.ui.portfolio

import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.portfolio.DividendLine
import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.Harvest
import com.abhinavxt.newsforge.core.portfolio.Portfolio
import com.abhinavxt.newsforge.core.portfolio.Risk
import com.abhinavxt.newsforge.core.portfolio.TaxYear
import com.abhinavxt.newsforge.core.portfolio.Weight
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

private val IST = ZoneId.of("Asia/Kolkata")

private data class Xray(
    val invested: Double,
    val value: Double,
    val unrealised: Double,
    val xirr: Double?,
    val niftyXirr: Double?,
    val niftyValue: Double?,
    val stocks: List<Weight>,
    val sectors: List<Weight>,
    val effective: Double?,
    val risk: Risk?,
    val years: List<TaxYear>,
    val harvest: List<Harvest>,
    val fromTradebook: Boolean,
    val missingPrices: List<String>,
    val adjustments: List<String> = emptyList(),
    /** Shares held now, and the cash flows behind [xirr]. */
    val shares: Map<String, Double> = emptyMap(),
    val flows: List<Pair<LocalDate, Double>> = emptyList(),
)

private fun rupees(v: Double) = (if (v < 0) "−₹" else "₹") + String.format(Locale.US, "%,.0f", kotlin.math.abs(v))
private fun pct(v: Double) = String.format(Locale.US, "%+.1f%%", v)

/**
 * The portfolio X-ray. With a tradebook it reads lots, XIRR against the same money put in
 * the Nifty, and tax; with only typed-in holdings it still reads concentration and risk.
 */
@Composable
fun PortfolioScreen(app: AppContainer, onOpenSymbol: (String) -> Unit, onBack: () -> Unit) {
    val trades by app.portfolioRepository.trades.collectAsStateWithLifecycle()
    val holdings by app.holdingsRepository.holdings.collectAsStateWithLifecycle()
    val quotes by app.quoteRepository.quotes().collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var xray by remember { mutableStateOf<Xray?>(null) }
    var income by remember { mutableStateOf<Income?>(null) }
    var busy by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull() }
            val added = text?.let { app.portfolioRepository.import(it) } ?: 0
            note = when {
                text == null -> "Couldn't read that file."
                added == 0 && Portfolio.parseTradebook(text).isEmpty() -> "No equity trades found. Export the tradebook as CSV (Zerodha Console → Reports → Tradebook)."
                added == 0 -> "Nothing new: those trades are already in."
                else -> "Added $added trade${if (added == 1) "" else "s"}."
            }
            reload++
        }
    }

    LaunchedEffect(trades, holdings, reload) {
        busy = true
        xray = runCatching { compute(app, trades, holdings, quotes.mapNotNull { (k, v) -> v.ltp?.let { k to it } }.toMap()) }.getOrNull()
        busy = false
        val x = xray ?: return@LaunchedEffect
        income = try {
            incomeOf(app, trades, x)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "Portfolio X-ray",
                subtitle = if (trades.isNotEmpty()) "${trades.size} trades imported" else "From your holdings",
                onBack = onBack,
                actions = {
                    IconCircleButton(R.drawable.ic_add, "Import tradebook", onClick = { picker.launch(arrayOf("text/*", "application/vnd.ms-excel", "application/octet-stream")) })
                    IconCircleButton(R.drawable.ic_refresh, "Refresh", onClick = { reload++ })
                },
            )
        },
    ) { padding ->
        NfPullToRefresh(busy, { reload++ }, Modifier.padding(padding)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                note?.let { n -> item(key = "note") { Text(n, color = Accent, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp)) } }
                val x = xray
                if (x == null && busy) return@LazyColumn
                if (x == null || (x.stocks.isEmpty() && !busy)) {
                    item(key = "empty") {
                        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                            Text("Nothing to X-ray yet", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Import your broker's tradebook CSV with + (Zerodha Console → Reports → Tradebook, equity, all dates; other brokers' " +
                                    "CSVs with symbol, date, buy/sell, quantity and price columns work too). Or add holdings on the Holdings page for a " +
                                    "concentration and risk read without returns or tax.",
                                style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    return@LazyColumn
                }
                item(key = "returns") { ReturnsCard(x) }
                if (x.missingPrices.isNotEmpty()) {
                    item(key = "missing") {
                        Text("No price yet for ${x.missingPrices.joinToString()}; valued at cost.", style = MaterialTheme.typography.labelSmall, color = Chalk500,
                            modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 2.dp))
                    }
                }
                if (x.adjustments.isNotEmpty()) {
                    item(key = "adjust") {
                        Text("Adjusted for splits and bonuses: ${x.adjustments.joinToString()}. Older ones aren't detected.", style = MaterialTheme.typography.labelSmall, color = Chalk500,
                            modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 2.dp))
                    }
                }
                item(key = "conc-title") { SectionTitle("Concentration") }
                item(key = "conc") { ConcentrationCard(x, onOpenSymbol) }
                x.risk?.let { r -> item(key = "risk-title") { SectionTitle("Risk, last year") }; item(key = "risk") { RiskCard(r, x.value) } }
                income?.let { i ->
                    item(key = "income-title") { SectionTitle("Dividends") }
                    item(key = "income") { IncomeCard(i, x) }
                }
                if (x.fromTradebook) {
                    item(key = "tax-title") { SectionTitle("Capital gains (estimate)") }
                    item(key = "tax") { TaxCard(x.years) }
                    item(key = "harvest-title") { SectionTitle("Tax-loss harvesting", count = x.harvest.size) }
                    if (x.harvest.isEmpty()) {
                        item(key = "harvest-none") { Text("No open lot is under water.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp)) }
                    }
                    // No key: one order filled in parts gives identical lots, and duplicate keys crash.
                    items(x.harvest.take(12)) { h -> HarvestRow(h, onOpenSymbol) }
                    item(key = "clear") { TextButton(onClick = { app.portfolioRepository.clear(); note = "Tradebook cleared." }, modifier = Modifier.padding(horizontal = ScreenGutter)) { Text("Clear imported trades") } }
                }
                item(key = "disclaim") {
                    Text(
                        "Tax: 20% short-term, 12.5% long-term above ₹1.25 lakh a year, before surcharge and cess; grandfathering and STT ignored. " +
                            "A wash sale isn't barred in India today, but check with your adviser before selling only to book a loss.",
                        style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

private suspend fun compute(app: AppContainer, trades: List<com.abhinavxt.newsforge.core.portfolio.Trade>, holdings: List<com.abhinavxt.newsforge.core.research.Holding>, live: Map<String, Double>): Xray =
    withContext(Dispatchers.Default) {
        val today = LocalDate.now(IST)
        val fromTradebook = trades.isNotEmpty()
        // Splits and bonuses found in two years of as-traded bars restate the older fills.
        val actions = if (!fromTradebook) emptyMap() else coroutineScope {
            trades.map { it.symbol }.distinct().map { s ->
                async {
                    s to runCatching { app.marketDataRepository.rawHistory(s, 480) }.getOrNull().orEmpty().let { raw ->
                        com.abhinavxt.newsforge.core.quote.CorporateActions.actions(raw).map { (ms, f) -> Instant.ofEpochMilli(ms).atZone(IST).toLocalDate() to f }
                    }
                }
            }.awaitAll().toMap()
        }
        val adjusted = Portfolio.adjust(trades, actions)
        val (lots, realised) = Portfolio.match(adjusted)
        // Quantities and costs per symbol: lots when there is a tradebook, else the typed holdings.
        val positions: Map<String, Pair<Double, Double>> = if (fromTradebook) {
            lots.groupBy { it.symbol }.mapValues { (_, ls) -> ls.sumOf { it.quantity } to ls.sumOf { it.quantity * it.price } }
        } else {
            holdings.filter { (it.quantity ?: 0.0) > 0 }.associate { it.symbol to (it.quantity!! to it.quantity * (it.averagePrice ?: 0.0)) }
        }.filterValues { it.first > 1e-9 }
        val symbols = positions.keys
        val bars = coroutineScope {
            symbols.map { s -> async { s to runCatching { app.candleRepository.dailyBars(s, 260) }.getOrDefault(emptyList()) } }.awaitAll().toMap()
        }
        val prices = symbols.associateWith { s -> live[s] ?: bars[s]?.lastOrNull()?.close }
        val missing = prices.filterValues { it == null }.keys.sorted()
        val values = positions.mapValues { (s, p) -> prices[s]?.let { it * p.first } ?: p.second }
        val invested = positions.values.sumOf { it.second }
        val value = values.values.sum()

        val nifty = runCatching { app.marketDataRepository.indexYear("NIFTY 50", if (fromTradebook && trades.first().date.isBefore(today.minusYears(4))) "10Y" else "5Y") }.getOrDefault(emptyList())
        val niftyByDay = nifty.associate { Instant.ofEpochMilli(it.first).atZone(IST).toLocalDate() to it.second }
        fun closeOn(d: LocalDate): Double? = (0..7).firstNotNullOfOrNull { niftyByDay[d.minusDays(it.toLong())] }
        val xirr = if (fromTradebook) Portfolio.xirr(Portfolio.flows(adjusted, value, today)) else null
        val niftyNow = nifty.lastOrNull()?.second
        val niftyValue = if (fromTradebook && niftyNow != null) Portfolio.benchmarkValue(adjusted, ::closeOn, niftyNow) else null
        val niftyXirr = niftyValue?.let { Portfolio.xirr(Portfolio.flows(adjusted, it, today)) }

        val stockWeights = Portfolio.weights(values)
        val sectorWeights = Portfolio.weights(values.entries.groupBy { SeedSymbols.SECTORS.sectorOf(it.key)?.label ?: "Other" }.mapValues { e -> e.value.sumOf { it.value } })
        val shares = stockWeights.associate { it.name to it.share }
        val dayOf = { ms: Long -> ms / 86_400_000L }
        val risk = if (symbols.isEmpty()) null else Portfolio.risk(
            bars.mapValues { (_, b) -> b.map { dayOf(it.openTimeMillis + 19_800_000L) to it.close } },
            shares,
            nifty.map { dayOf(it.first + 19_800_000L) to it.second },
        )
        val years = Portfolio.taxYears(realised)
        val thisFy = Portfolio.fyLabel(Portfolio.fyOf(today))
        val harvest = Portfolio.harvest(lots, prices.filterValues { it != null }.mapValues { it.value!! }, years.firstOrNull { it.label == thisFy }, today)
        val notes = actions.flatMap { (s, xs) -> xs.map { (d, f) -> "$s ×${if (f % 1.0 == 0.0) f.toInt().toString() else String.format(Locale.US, "%.2f", f)} on $d" } }
        Xray(invested, value, value - invested, xirr, niftyXirr, niftyValue, stockWeights, sectorWeights, Portfolio.effectivePositions(stockWeights), risk, years, harvest, fromTradebook, missing, notes,
            positions.mapValues { it.value.first }, if (fromTradebook) Portfolio.flows(adjusted, value, today) else emptyList())
    }

private data class Income(
    val received: List<DividendLine>,
    val due: List<DividendLine>,
    val yearly: Double,
    /** XIRR once the dividends received are counted; null without a tradebook. */
    val xirr: Double?,
    /** Companies NSE would not answer for, so missing from every figure here. */
    val unread: List<String>,
)

private suspend fun incomeOf(app: AppContainer, trades: List<com.abhinavxt.newsforge.core.portfolio.Trade>, x: Xray): Income = withContext(Dispatchers.Default) {
    val today = LocalDate.now(IST)
    val gate = Semaphore(4)
    val firstBuy = trades.groupBy { it.symbol }.mapValues { (_, ts) -> ts.minOf { it.date } }
    val found = coroutineScope {
        (firstBuy.keys + x.shares.keys).map { s ->
            // A year back at least, for the expected income.
            val from = minOf(firstBuy[s] ?: today, today.minusYears(1))
            async { s to gate.withPermit { app.marketExtrasRepository.shareEvents(s, from) } }
        }.awaitAll()
    }
    val events = found.mapNotNull { (s, e) -> e?.let { s to it } }.toMap()
    val received = Dividends.received(trades, events, today)
    Income(
        received, Dividends.due(x.shares, events, today), Dividends.yearly(x.shares, events, today),
        if (received.isEmpty()) null else Portfolio.xirr(x.flows + received.map { it.payout.exDate to it.rupees }),
        found.filter { it.second == null }.map { it.first }.sorted(),
    )
}

@Composable
private fun IncomeCard(i: Income, x: Xray) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        StatStrip(
            listOfNotNull(
                if (x.fromTradebook) Stat("Received", rupees(i.received.sumOf { it.rupees }), caption = "so far") else null,
                Stat("Next year", rupees(i.yearly), caption = if (x.value > 0) String.format(Locale.US, "%.1f%% of value", i.yearly / x.value * 100) else null),
                i.xirr?.let { Stat("With XIRR", pct(it * 100), color = if (it >= 0) QuoteUp else QuoteDown) },
            ),
        )
        for ((title, lines) in listOf("Coming up" to i.due, "Latest received" to i.received.take(5))) {
            if (lines.isEmpty()) continue
            Text(title, style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = Modifier.padding(top = 8.dp))
            for (d in lines) Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                Text("${d.payout.symbol} · ₹${d.payout.perShare} a share · ${d.payout.exDate}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Text(rupees(d.rupees), style = NumStyle)
            }
        }
        Text(
            "Before tax, dated by ex-date. The next 12 months assume each company repeats last year's payouts." +
                (if (i.xirr != null) " The Nifty figure above has no dividends in it, so compare it with the plain XIRR." else "") +
                (if (i.unread.isNotEmpty()) " Could not be read, so not counted: ${i.unread.joinToString()}." else ""),
            style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun ReturnsCard(x: Xray) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        StatStrip(
            listOf(
                Stat("Value", rupees(x.value)),
                Stat("Cost of held", rupees(x.invested)),
                Stat("Unrealised", rupees(x.unrealised), caption = if (x.invested > 0) pct(x.unrealised / x.invested * 100) else null, color = if (x.unrealised >= 0) QuoteUp else QuoteDown),
            ),
        )
        if (x.fromTradebook) {
            StatStrip(
                listOfNotNull(
                    Stat("XIRR", x.xirr?.let { pct(it * 100) } ?: "—", color = x.xirr?.let { if (it >= 0) QuoteUp else QuoteDown }),
                    Stat("In Nifty", x.niftyXirr?.let { pct(it * 100) } ?: "—", caption = x.niftyValue?.let { "worth ${rupees(it)}" }),
                    x.xirr?.let { a -> x.niftyXirr?.let { b -> Stat("Edge", String.format(Locale.US, "%+.1f pts", (a - b) * 100), color = if (a >= b) QuoteUp else QuoteDown) } },
                ),
            )
            Text(
                "Nifty column: every buy and sale made in the index on the same day instead, so the gap is what stock picking added.",
                style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun ConcentrationCard(x: Xray, onOpenSymbol: (String) -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        val top = x.stocks.firstOrNull()
        StatStrip(
            listOfNotNull(
                Stat("Holdings", x.stocks.size.toString()),
                x.effective?.let { Stat("Behaves like", String.format(Locale.US, "%.1f equal", it), caption = "positions") },
                top?.let { Stat("Largest", it.name, caption = String.format(Locale.US, "%.0f%%", it.share * 100), color = if (it.share > 0.25) CatPolicy else null) },
            ),
        )
        Text("Stocks", style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = Modifier.padding(top = 8.dp))
        for (w in x.stocks.take(10)) WeightBar(w, onClick = { onOpenSymbol(w.name) })
        Text("Sectors", style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = Modifier.padding(top = 8.dp))
        for (w in x.sectors) WeightBar(w, onClick = null)
        val heavy = x.sectors.firstOrNull { it.share > 0.4 && it.name != "Other" }
        if (heavy != null) Text("${heavy.name} is ${String.format(Locale.US, "%.0f", heavy.share * 100)}% of the book: one sector's bad news moves the whole portfolio.", style = MaterialTheme.typography.bodySmall, color = CatPolicy, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun WeightBar(w: Weight, onClick: (() -> Unit)?) {
    val accent = Accent
    val track = Hairline
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButtonOrText(w.name, onClick, Modifier.width(110.dp))
        Canvas(Modifier.weight(1f).height(8.dp)) {
            drawRect(track, size = size)
            drawRect(accent, size = Size((w.share * size.width).toFloat(), size.height))
        }
        Text(String.format(Locale.US, "%.1f%%", w.share * 100), style = NumStyle, modifier = Modifier.width(52.dp).padding(start = 6.dp))
    }
}

@Composable
private fun TextButtonOrText(text: String, onClick: (() -> Unit)?, modifier: Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 1, modifier = if (onClick != null) modifier.clickable(onClick = onClick) else modifier)
}

@Composable
private fun RiskCard(r: Risk, value: Double) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        StatStrip(
            listOf(
                Stat("Beta", r.beta?.let { String.format(Locale.US, "%.2f", it) } ?: "—", caption = r.beta?.let { if (it > 1.15) "swings more than Nifty" else if (it < 0.85) "steadier than Nifty" else "moves with Nifty" }),
                Stat("Volatility", r.volatility?.let { String.format(Locale.US, "%.0f%%", it) } ?: "—", caption = "a year"),
                Stat("Nifty's", r.niftyVolatility?.let { String.format(Locale.US, "%.0f%%", it) } ?: "—"),
            ),
        )
        r.beta?.let { beta ->
            Text("If the Nifty falls", style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = Modifier.padding(top = 8.dp))
            StatStrip(listOf(5, 10, 20).map { fall -> Stat("$fall%", rupees(-beta * fall / 100 * value), caption = String.format(Locale.US, "about %+.0f%%", -beta * fall)) })
            Text("From the last year's beta. In a real crash stocks fall together, so expect worse.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
        }
        if (r.pairs.isNotEmpty()) {
            Text("Move together most", style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = Modifier.padding(top = 8.dp))
            for ((a, b, c) in r.pairs) {
                Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                    Text("$a · $b", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text(String.format(Locale.US, "%.2f", c), style = NumStyle, color = if (c > 0.7) CatPolicy else Chalk500)
                }
            }
            if (r.pairs.first().third > 0.7) Text("Above 0.7 the two act like one bigger position.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
    }
}

@Composable
private fun TaxCard(years: List<TaxYear>) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        if (years.isEmpty()) {
            Text("No sales yet, so nothing realised.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            return@NfCard
        }
        for (y in years.asReversed().take(4)) {
            Column(Modifier.padding(vertical = 4.dp)) {
                Text(y.label, style = MaterialTheme.typography.titleSmall)
                Text(
                    "Short-term ${rupees(y.shortTermGain)} · long-term ${rupees(y.longTermGain)} · " +
                        if (y.currentRates) "tax about ${rupees(y.tax)}" else "older tax rates, no estimate",
                    style = MaterialTheme.typography.bodySmall, color = Chalk500,
                )
            }
        }
    }
}

@Composable
private fun HarvestRow(h: Harvest, onOpenSymbol: (String) -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = { onOpenSymbol(h.lot.symbol) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${h.lot.symbol} · ${String.format(Locale.US, "%,.0f", h.lot.quantity)} from ${h.lot.bought}", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Bought ${String.format(Locale.US, "₹%,.2f", h.lot.price)}, now ${String.format(Locale.US, "₹%,.2f", h.last)} · ${if (h.longTerm) "long-term" else "short-term"}",
                    style = MaterialTheme.typography.labelSmall, color = Chalk500,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(rupees(h.loss), style = NumStyle, color = QuoteDown)
                Text(if (h.taxSaved > 0) "saves ${rupees(h.taxSaved)}" else "no gain to offset", style = MaterialTheme.typography.labelSmall, color = if (h.taxSaved > 0) QuoteUp else Chalk500)
            }
        }
    }
}
