package com.abhinavxt.newsforge.ui.strategy

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.desk.TestAnswers
import com.abhinavxt.newsforge.core.plan.StrategyTrades
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.strategy.BatchSort
import com.abhinavxt.newsforge.core.strategy.BtTrade
import com.abhinavxt.newsforge.core.strategy.Exits
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.strategy.FormulaStrategy
import com.abhinavxt.newsforge.core.strategy.HeatCell
import com.abhinavxt.newsforge.core.strategy.Heatmap
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import com.abhinavxt.newsforge.data.BacktestRepository
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.core.ta.ChartEvent
import com.abhinavxt.newsforge.data.StrategyRepository
import com.abhinavxt.newsforge.ui.chart.StudyChart
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.ExcelButton
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.PrimaryButton
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.SymbolField
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("d MMM yy", Locale.ENGLISH).withZone(MarketClock.ZONE)
private fun day(millis: Long) = DAY.format(Instant.ofEpochMilli(millis))
private fun pc(v: Double, digits: Int = 1) = "%+.${digits}f%%".format(Locale.US, v)
private fun plain(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else v.toString()

/** Test a trading rule on one stock's five years or across an index, and see whether to believe the answer. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StrategyLabScreen(vm: StrategyLabViewModel, strategies: StrategyRepository, onOpenSymbol: (String) -> Unit, onBack: () -> Unit, startSymbol: String = "", onShowing: (String) -> Unit = {}) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val watchedList by strategies.watched.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(0) }
    var symbol by rememberSaveable { mutableStateOf(startSymbol) }
    // What is half typed is no stock yet, and with many stocks there is no one stock.
    var picked by rememberSaveable { mutableStateOf(startSymbol) }
    val showing = if (tab == 0 && symbol == picked) picked else ""
    LaunchedEffect(showing) { onShowing(showing) }
    var universe by rememberSaveable { mutableStateOf(ScanUniverse.NIFTY_50) }
    // Which of the many-stocks choices: an index or the followed, those held, or those typed.
    var source by rememberSaveable { mutableStateOf(0) }
    var typedStocks by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(BatchSort.AGAINST_HOLDING) }
    var strategy by rememberSaveable { mutableStateOf(Strategy.SMA_CROSS) }
    var params by rememberSaveable(strategy) { mutableStateOf(strategy.defaults.map(::plain)) }
    // Stop %, target %, trail in ATRs, most days held, cost each way in %, account risked on each trade in %.
    var exits by rememberSaveable { mutableStateOf(StrategyTrades.TESTER_FIELDS) }
    var typed by rememberSaveable { mutableStateOf(false) }
    var buyText by rememberSaveable { mutableStateOf("") }
    var sellText by rememberSaveable { mutableStateOf("") }
    var marketFilter by rememberSaveable { mutableStateOf(false) }

    val values = params.map { it.toDoubleOrNull() }
    val buy = remember(buyText) { Formula.parse(buyText) }
    val sell = remember(sellText) { if (sellText.isBlank()) null else Formula.parse(sellText) }
    fun exit(i: Int) = exits[i].toDoubleOrNull()?.takeIf { it > 0 }
    val problem = when {
        exit(5) != null && exit(0) == null && exit(2) == null -> "Risk per trade needs a stop or a trail to measure from"
        typed && buyText.isBlank() -> "Write when to buy"
        typed -> listOfNotNull(buy, sell).firstNotNullOfOrNull { p -> when (p) { is Formula.Parsed.Error -> p.message; is Formula.Parsed.Ok -> FormulaStrategy.problem(p.query) } }
        values.any { it == null } -> "Fill in every setting"
        else -> strategy.problem(values.filterNotNull())
    }
    val watched = if (problem == null && !typed) Watched(strategy, values.filterNotNull()) else null
    val rule = watched?.let(::LabRule) ?: (buy as? Formula.Parsed.Ok)?.takeIf { typed && problem == null }?.let { b ->
        val out = (sell as? Formula.Parsed.Ok)?.query
        LabRule(Formula.format(b.query) + (out?.let { ", out on ${Formula.format(it)}" } ?: ""), null) { FormulaStrategy.positions(it, b.query, out) }
    }
    val rules = StrategyTrades.tester(exits)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader("Strategy tester", subtitle = "Would this rule have made money?", onBack = onBack) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item("tabs") { SegmentedControl(listOf("One stock", "Many stocks"), tab, { tab = it }, Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp)) }
            item("where") {
                if (tab == 0) SymbolField(symbol, { symbol = it }, "Stock", Modifier.padding(horizontal = ScreenGutter), onPick = { symbol = it; picked = it })
                else Column {
                    ChipStrip {
                        ScanUniverse.QUICK.forEach { NfChip(it.label, source == 0 && it == universe, { universe = it; source = 0 }) }
                        NfChip("Held", source == 1, { source = 1 })
                        NfChip("Typed", source == 2, { source = 2 })
                    }
                    if (source == 2) OutlinedTextField(typedStocks, { typedStocks = it }, label = { Text("Stocks, such as BEL, HAL") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter))
                }
            }
            item("strategies") { ChipStrip(Modifier.padding(top = 6.dp)) {
                NfChip("My own formula", typed, { typed = true })
                Strategy.entries.forEach { NfChip(it.label, !typed && it == strategy, { strategy = it; typed = false }) }
            } }
            item("settings") {
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                    if (typed) {
                        Text("The same language as Scans. With no selling rule it holds while the buying one is true.", style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(buyText, { buyText = it.take(400) }, label = { Text("Buy when") }, placeholder = { Text("rsi(14) crosses above 30 and close > sma(200)") }, textStyle = NumStyle, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                        OutlinedTextField(sellText, { sellText = it.take(400) }, label = { Text("Sell when (optional)") }, placeholder = { Text("rsi(14) > 65") }, textStyle = NumStyle, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                    } else {
                        Text(strategy.blurb, style = MaterialTheme.typography.bodyMedium)
                        Fields(strategy.params.map { it.name }, params) { params = it }
                    }
                    Text("Leave a box empty to skip that exit.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 10.dp))
                    Fields(listOf("Stop %", "Target %", "Trail (ATRs)", "Most days", "Cost % each way", "Risk % a trade"), exits) { exits = it }
                    Text(
                        "A signal at the close is bought or sold at the next session's open. Cost starts at charges and slippage on a ₹25,000 trade. " +
                            "Results are stricter than they used to be.",
                        style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp),
                    )
                    Text(
                        "Risk % buys only as much as would lose that share of the account at the stop, and never borrows. Empty puts everything into each trade.",
                        style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(vertical = 6.dp),
                    )
                    NfChip("Only while the Nifty is above its 200-day average", marketFilter, { marketFilter = !marketFilter })
                    if (marketFilter) Text("Judged on the day before. The first 200 days of the test are sat out while the average forms.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
                    problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 6.dp)) }
                    PrimaryButton(
                        if (tab == 0) "Test it" else "Test them all",
                        { rule?.let {
                            val stocks = when (source) { 1 -> LabStocks.Held; 2 -> LabStocks.Typed(typedStocks); else -> LabStocks.Listed(universe) }
                            if (tab == 0) vm.run(symbol.trim(), it, rules, marketFilter) else vm.batch(stocks, it, rules, marketFilter)
                        } },
                        Modifier.fillMaxWidth().padding(top = 10.dp),
                        enabled = rule != null && state.busy == null && (tab == 1 || symbol.isNotBlank()),
                    )
                    watched?.let { w ->
                        TonalButton(if (w in watchedList) "Stop following these settings" else "Follow it: alerts and paper trades", { strategies.toggle(w) }, Modifier.fillMaxWidth().padding(top = 6.dp))
                    }
                }
            }
            if (watchedList.isNotEmpty()) item("watched") {
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                    Text("Checked after each close on stocks you follow or hold. Each flip also trades ₹25,000 on paper: see Paper trading, Strategies. Tap one to stop it.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) { watchedList.forEach { w -> NfChip(w.title, true, { strategies.toggle(w) }) } }
                }
            }
            state.busy?.let { text ->
                item("busy") {
                    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
                        Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500)
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
                        TonalButton("Stop", vm::stop)
                    }
                }
            }
            state.error?.let { text -> item("error") { Text(text, style = MaterialTheme.typography.bodyMedium, color = QuoteDown, modifier = Modifier.padding(ScreenGutter)) } }
            if (tab == 0) state.result?.let { resultItems(it, vm::heat, onOpenSymbol) } else state.batch?.let { batchItems(it, sort, { s -> sort = s }, onOpenSymbol) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Fields(names: List<String>, values: List<String>, onChange: (List<String>) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp), maxItemsInEachRow = 3) {
        names.forEachIndexed { i, name ->
            OutlinedTextField(
                value = values.getOrElse(i) { "" },
                onValueChange = { text -> onChange(values.mapIndexed { n, v -> if (n == i) text.filter { it.isDigit() || it == '.' || it == '-' } else v }) },
                label = { Text(name, maxLines = 1) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun LazyListScope.resultItems(r: LabResult, onHeat: (List<Double>, List<Double>) -> Unit, onOpenSymbol: (String) -> Unit) {
    val s = r.test.stats
    item("r-title") { SectionTitle("${r.symbol} · ${r.rule.title}") }
    item("r-stats") {
        Column(Modifier.padding(horizontal = ScreenGutter), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatStrip(
                listOf(
                    Stat("This rule", pc(s.totalPercent), color = if (s.totalPercent >= 0) QuoteUp else QuoteDown),
                    Stat("Just holding", pc(r.test.holdPercent), color = if (r.test.holdPercent >= 0) QuoteUp else QuoteDown),
                    Stat("Worst fall", "%.1f%%".format(Locale.US, s.drawdownPercent), caption = "holding %.0f%%".format(Locale.US, r.test.holdDrawdownPercent)),
                ),
            )
            NfCard {
                Text(
                    if (s.totalPercent > r.test.holdPercent) "It beat simply holding ${r.symbol}, after costs." else "Simply holding ${r.symbol} did better.",
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                )
                Curve(r.test.equity, r.test.bars.map { it.close / r.test.bars.first().close })
                Text("Green: the rule. Grey: holding. ${day(r.test.bars.first().openTimeMillis)} to ${day(r.test.bars.last().openTimeMillis)}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                KeyValue("A year", pc(s.cagrPercent))
                KeyValue("Trades", "${s.trades}" + (s.winPercent?.let { ", %.0f%% won".format(Locale.US, it) } ?: "") + if (r.test.trades.lastOrNull()?.open == true) ", one still open" else "")
                s.expectancyPercent?.let { KeyValue("Average closed trade", pc(it, 2)) }
                s.expectancyR?.let { KeyValue("Average trade against its stop", "%+.2fR".format(Locale.US, it)) }
                s.profitFactor?.let { KeyValue("Won for each ₹1 lost", "₹%.2f".format(Locale.US, it)) }
                s.sharpe?.let { KeyValue("Return for the bumps (Sharpe)", "%.2f".format(Locale.US, it)) }
                KeyValue("Time in the market", "%.0f%%".format(Locale.US, s.exposurePercent))
                KeyValue("Longest wait for a new high", "${s.longestDrawdownBars} sessions")
            }
        }
    }
    if (r.test.trades.isNotEmpty()) item("r-chart") {
        StudyChart(
            candles = r.test.bars, visibleBars = 120, instances = emptyList(), intraday = false, title = "${r.symbol} · buys and sells",
            events = remember(r.test) { r.test.trades.flatMap { t -> listOfNotNull(ChartEvent(t.entryMillis, true, "B"), if (t.open) null else ChartEvent(t.exitMillis, false, "S")) } },
            modifier = Modifier.padding(start = ScreenGutter, top = 10.dp),
        )
    }
    item("r-believe") { SectionTitle("Can you believe it?") }
    if (r.checking) item("r-checking") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter)) }
    r.walk?.let { w ->
        item("r-walk") {
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                Text("On prices it had not seen", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text("Settings chosen on one year, then traded on the next three months, ${if (w.windows.size == 1) "once" else "${w.windows.size} times over"}. This is the fairest number here.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                KeyValue("Made", pc(w.stats.totalPercent), valueColor = if (w.stats.totalPercent >= 0) QuoteUp else QuoteDown)
                KeyValue("Holding over the same time", pc(w.holdPercent))
                w.tested?.let { KeyValue("Sharpe, trained then unseen", "%.2f then %.2f".format(Locale.US, w.trained, it)) }
                Text(w.verdict, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                if (w.untrained > 0) Text("${w.untrained} more ${if (w.untrained == 1) "window" else "windows"} had no trained pick, as nothing completed a trade in training, and counted as out of the market.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
                Text(w.stability, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
    r.shuffled?.let { m ->
        item("r-shuffle") {
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                Text("The same trades, reshuffled and redrawn", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(m.verdict, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp))
                KeyValue("Usual worst fall", "%.0f%%".format(Locale.US, m.medianDrawdown))
                KeyValue("Bad luck (1 in 20)", "%.0f%%".format(Locale.US, m.worstDrawdown))
                KeyValue("Same trades, new order", "%.0f%%".format(Locale.US, m.badDrawdown))
                KeyValue("Trades drawn again at random", "%.0f%%".format(Locale.US, m.redrawnBadDrawdown))
                KeyValue("Chance of losing money", "%.0f%%".format(Locale.US, m.lossChancePercent))
                Text("End results of the random draws. Falls are measured at trade closes, so dips during a trade are not counted.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
                KeyValue("1 in 20 below", pc(m.lowReturn))
                KeyValue("Middle", pc(m.medianReturn))
                KeyValue("1 in 20 above", pc(m.highReturn))
            }
        }
    }
    r.heat?.let { heat -> item("r-heat") { HeatCard(heat, r.rule.watched!!, onHeat) } }
    if (r.markets.isNotEmpty()) item("r-markets") {
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
            Text("By what the Nifty was doing", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            r.marketNow?.let { Text("Now: ${it.label.lowercase()}", style = MaterialTheme.typography.labelSmall, color = Chalk500) }
            r.markets.forEach { m -> KeyValue(m.type.label, "${m.trades} trades, %.0f%% won, %s each".format(Locale.US, m.winPercent, pc(m.averagePercent)), valueColor = if (m.averagePercent >= 0) QuoteUp else QuoteDown) }
        }
    }
    if (r.test.trades.isNotEmpty()) {
        item("r-trades") { SectionTitle("Trades", count = r.test.trades.size) }
        item("r-export") {
            ExcelButton("${r.symbol} trades", "Trades") {
                listOf(listOf("In", "Price in", "Out", "Price out", "Sessions", "After costs %", "R", "Why it ended")) + r.test.trades.map { t ->
                    listOf(day(t.entryMillis), t.entry, if (t.open) "" else day(t.exitMillis), t.exit, t.bars, t.netPercent, t.r, t.reason)
                }
            }
        }
        items(r.test.trades.asReversed().take(100), key = { "t:${it.entryIndex}" }) { TradeRow(it) }
    }
    item("r-open") { TonalButton("Open ${r.symbol}", { onOpenSymbol(r.symbol) }, Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp)) }
}

@Composable
private fun TradeRow(t: BtTrade) = Row(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Text("${day(t.entryMillis)} → ${if (t.open) "still in" else day(t.exitMillis)}", style = MaterialTheme.typography.bodyMedium)
        Text("₹%,.2f → ₹%,.2f · %d sessions · %s".format(Locale.US, t.entry, t.exit, t.bars, t.reason) + (t.r?.let { " · %+.1fR".format(Locale.US, it) } ?: ""), style = MaterialTheme.typography.labelSmall, color = Chalk500)
    }
    Delta(t.netPercent)
}

@Composable
internal fun Curve(rule: List<Double>, hold: List<Double>) {
    val up = QuoteUp
    val grey = Chalk500
    val hair = Hairline
    val lo = minOf(rule.min(), hold.min())
    val span = (maxOf(rule.max(), hold.max()) - lo).takeIf { it > 0 } ?: 1.0
    Canvas(Modifier.fillMaxWidth().height(150.dp).padding(vertical = 8.dp)) {
        fun line(v: List<Double>, color: Color, width: Float) {
            val path = Path()
            v.forEachIndexed { i, y ->
                val at = Offset(i.toFloat() / (v.size - 1).coerceAtLeast(1) * size.width, (size.height * (1 - (y - lo) / span)).toFloat())
                if (i == 0) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y)
            }
            drawPath(path, color, style = Stroke(width))
        }
        val base = (size.height * (1 - (1.0 - lo) / span)).toFloat()
        drawLine(hair, Offset(0f, base), Offset(size.width, base))
        line(hold, grey, 2f)
        line(rule, up, 4f)
    }
}

@Composable
private fun HeatCard(h: Heatmap, chosen: Watched, onRun: (List<Double>, List<Double>) -> Unit) = NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
    val params = chosen.strategy.params
    Text("Nearby settings", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    Text(h.chosen(chosen.params[0], chosen.params[1]), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
    Text(h.verdict, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp))
    val best = h.cells.mapNotNull { it.score }.maxOrNull()?.coerceAtLeast(0.01) ?: 1.0
    val worst = -(h.cells.mapNotNull { it.score }.minOrNull()?.coerceAtMost(-0.01) ?: -1.0)
    Row(Modifier.fillMaxWidth()) {
        Text("", Modifier.width(40.dp))
        h.xs.forEach { Text(plain(it), style = MaterialTheme.typography.labelSmall, color = Chalk500, textAlign = TextAlign.Center, modifier = Modifier.weight(1f)) }
    }
    h.ys.forEach { y ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(plain(y), style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.width(40.dp))
            h.xs.forEach { x ->
                val cell = h.at(x, y)
                val score = cell?.score
                val flat = MaterialTheme.colorScheme.surfaceVariant
                val fill = when {
                    score == null -> flat
                    score >= 0 -> lerp(flat, QuoteUp, (score / best * 0.6).toFloat())
                    else -> lerp(flat, QuoteDown, (-score / worst * 0.6).toFloat())
                }
                Box(Modifier.weight(1f).padding(1.dp).height(30.dp).background(fill), contentAlignment = Alignment.Center) {
                    Text(score?.let { "%.1f".format(Locale.US, it) } ?: cell?.mark ?: "-", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    Text("Across: ${h.xName}. Down: ${h.yName}. Each number is return for the bumps (Sharpe); higher is better. ${HeatCell.MARKS}", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
    var across by remember(h) { mutableStateOf(h.xs.joinToString(", ", transform = ::plain)) }
    var down by remember(h) { mutableStateOf(h.ys.joinToString(", ", transform = ::plain)) }
    val xs = Heatmap.values(across, params[0])
    val ys = Heatmap.values(down, params[1])
    OutlinedTextField(across, { across = it }, label = { Text("${h.xName} values to try") }, isError = xs == null, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
    OutlinedTextField(down, { down = it }, label = { Text("${h.yName} values to try") }, isError = ys == null, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
    if (xs == null || ys == null) Text("Two to ${Heatmap.MAX_SIDE} numbers, as 5, 10, 20 or 5:20:5.", style = MaterialTheme.typography.labelSmall, color = QuoteDown)
    TonalButton("Test these values", { if (xs != null && ys != null) onRun(xs, ys) }, Modifier.fillMaxWidth().padding(top = 6.dp), enabled = xs != null && ys != null)
}

private fun LazyListScope.batchItems(b: BatchResult, sort: BatchSort, onSort: (BatchSort) -> Unit, onOpenSymbol: (String) -> Unit) {
    val batch = b.batch
    item("b-title") { SectionTitle("${b.label} · ${b.title}", count = batch.rows.size) }
    item("b-stats") {
        Column(Modifier.padding(horizontal = ScreenGutter)) {
            StatStrip(
                listOf(
                    Stat("Middle stock, per trade", batch.medianExpectancy?.let { pc(it, 2) } ?: "–"),
                    Stat("Made money", "${batch.profitable} of ${batch.scoredCount}", caption = batch.profitablePercent?.let { "%.0f%%".format(Locale.US, it) }),
                    Stat("Beat holding", "${batch.beatHolding} of ${batch.scoredCount}"),
                ),
            )
            TestAnswers.cutNote(batch)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 8.dp)) }
            Text(batch.verdict, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
            batch.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Chalk500) }
            batch.skipped.forEach { (why, who) -> Text("Skipped ${who.size}, $why: ${who.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = Chalk500) }
            if (b.leftOut > 0) Text("${b.leftOut} more were left out: one run takes ${BacktestRepository.MAX_SYMBOLS}.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            Text(
                "${TestAnswers.covered(batch)} After charges. A rule that works on only a few names was probably lucky there.",
                style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(vertical = 8.dp),
            )
        }
    }
    item("b-sort") { ChipStrip { BatchSort.entries.forEach { NfChip(it.label, it == sort, { onSort(it) }) } } }
    items(sort.sort(batch.rows), key = { "b:${it.symbol}" }) { row ->
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = { onOpenSymbol(row.symbol) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(row.symbol, style = NumStyle, fontWeight = FontWeight.Bold)
                    Text(
                        (row.stats.expectancyPercent?.let { "${pc(it, 2)} a trade" } ?: "no completed trade") +
                            " · %d %s · %s in all · holding %s · worst fall %.0f%%".format(
                                Locale.US, row.stats.trades, if (row.stats.trades == 1) "trade" else "trades",
                                pc(row.stats.totalPercent), pc(row.holdPercent), row.stats.drawdownPercent,
                            ) +
                            if (row.owns) " · in now" else "",
                        style = MaterialTheme.typography.labelSmall, color = Chalk500,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    val figure = sort.figure(row)
                    when {
                        figure == null -> Text("–", style = NumStyle)
                        sort == BatchSort.TRADES -> Text("%.0f".format(Locale.US, figure), style = NumStyle)
                        else -> Delta(figure, decimals = if (sort == BatchSort.EXPECTANCY) 2 else 1)
                    }
                    Text(sort.caption, style = MaterialTheme.typography.labelSmall, color = Chalk500)
                }
            }
        }
    }
}
