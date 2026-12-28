package com.abhinavxt.newsforge.ui.paper

import com.abhinavxt.newsforge.ui.components.UndoHost
import com.abhinavxt.newsforge.ui.components.rememberUndo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.plan.Journal
import com.abhinavxt.newsforge.core.plan.JournalAnalytics
import com.abhinavxt.newsforge.core.plan.PaperAsk
import com.abhinavxt.newsforge.core.plan.PaperOrder
import com.abhinavxt.newsforge.core.plan.PaperOrders
import com.abhinavxt.newsforge.core.plan.PaperPrefill
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.TradeToTrade
import com.abhinavxt.newsforge.core.plan.PaperStats
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.SymbolField
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import com.abhinavxt.newsforge.ui.today.MistakeChips
import com.abhinavxt.newsforge.ui.today.journalReportItems
import com.abhinavxt.newsforge.core.plan.StrategyRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val WHEN = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH)
private fun at(ms: Long) = WHEN.format(Instant.ofEpochMilli(ms).atZone(ZoneId.of("Asia/Kolkata")))
private fun price(v: Double) = String.format(Locale.US, "₹%,.2f", v)

private enum class Shelf(val label: String) { MINE("Mine"), SCANS("Scans"), STRATEGIES("Strategies") }

/**
 * Paper trading: open a position at the live price with a stop and target, and let the
 * background watch close it when either trades. Forward-tests a scan or a hunch with no
 * money at risk, and keeps the score in rupees and in R.
 */
@Composable
fun PaperScreen(app: AppContainer, onOpenSymbol: (String) -> Unit, onBack: () -> Unit, startSymbol: String? = null, startPlan: PaperPrefill? = null) {
    var shelf by rememberSaveable { mutableStateOf(Shelf.MINE) }
    val scans = shelf == Shelf.SCANS
    val mine = shelf == Shelf.MINE
    val repo = when (shelf) { Shelf.MINE -> app.paperRepository; Shelf.SCANS -> app.scanPaperRepository; Shelf.STRATEGIES -> app.strategyPaperRepository }
    val book by repo.book.collectAsStateWithLifecycle()
    val quotes by app.quoteRepository.quotes().collectAsStateWithLifecycle()
    val snapshots by app.marketDataRepository.snapshots().collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var adding by rememberSaveable { mutableStateOf(startSymbol != null) }
    var resetting by rememberSaveable { mutableStateOf(false) }
    // The planner's values fill the first dialog only; once it is shut they are spent.
    var planned by rememberSaveable { mutableStateOf(startPlan != null) }
    val (startCash, trades) = book
    val prices: Map<String, Double> = remember(quotes, snapshots) {
        quotes.mapNotNull { (k, v) -> v.ltp?.let { k to it } }.toMap() + snapshots.mapValues { it.value.ltp }
    }
    val stats = remember(book, prices) { PaperBook.stats(startCash, trades, prices) }
    var closing by rememberSaveable { mutableStateOf<Long?>(null) }
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    val openSymbols = remember(trades) { trades.filter { it.open }.map { it.symbol }.toSet() }
    LaunchedEffect(openSymbols) {
        while (openSymbols.isNotEmpty()) {
            for (s in openSymbols) runCatching { app.marketDataRepository.symbolQuote(s) }
            runCatching { app.quoteRepository.refreshLive(openSymbols) }
            runCatching { com.abhinavxt.newsforge.work.checkPaperTrades(app) }
            delay(60_000)
        }
    }
    // How the Nifty did while this book was running: the bar to beat for doing nothing.
    val since = trades.minOfOrNull { it.openedAtMillis }
    val nifty by produceState<Double?>(null, since) {
        val from = since?.let { Instant.ofEpochMilli(it).atZone(ZoneId.of("Asia/Kolkata")).toLocalDate() } ?: return@produceState
        val closes = app.marketExtrasRepository.dailyCloses(".NSEI") ?: return@produceState
        val start = closes.filterKeys { it < from }.maxByOrNull { it.key }?.value ?: return@produceState
        value = (closes.maxBy { it.key }.value / start - 1) * 100
    }
    val report = remember(trades) { JournalAnalytics.report(PaperBook.asJournal(trades)) }
    // The lessons are about a person's habits; the scans and strategies have none.
    val lessons = remember(trades, mine) { if (mine) PaperBook.lessons(trades) else emptyList() }
    val setups = remember(trades) { Journal.stats(PaperBook.asJournal(trades)) }
    val watched by app.strategyRepository.watched.collectAsStateWithLifecycle()
    val journal by app.tradingPreferences.journal.collectAsStateWithLifecycle()
    val records by produceState(emptyList<StrategyRecord>(), shelf, watched, trades, journal) {
        if (shelf != Shelf.STRATEGIES) return@produceState
        val symbols = app.holdingsRepository.symbols() + app.repository.watchlistSymbols().keys
        val series = app.candleRepository.dailySeries(symbols).first().values.map(app.strategyRepository::finished)
        value = withContext(Dispatchers.Default) { StrategyRecord.of(watched, series, trades, journal) }
    }
    val autoTrade = app.scanPreferences.settings.collectAsStateWithLifecycle().value.paperTrade

    val undo = rememberUndo()
    val delete = { t: PaperTrade ->
        // Held here: the shelf may have changed by the time Undo is tapped.
        val from = repo
        val index = trades.indexOf(t)
        from.delete(t.id)
        undo.offer(if (t.pending && t.open) "${t.symbol} order cancelled" else "${t.symbol} trade deleted") { from.putBack(t, index) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { UndoHost(undo) },
        topBar = {
            ScreenHeader(
                title = "Paper trading",
                subtitle = "Virtual ${PaperBook.compact(startCash)} · real charges and slippage",
                onBack = onBack,
                actions = { if (mine) IconCircleButton(R.drawable.ic_add, "New paper trade", onClick = { adding = true }) },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "books") {
                ChipStrip {
                    Shelf.entries.forEach { NfChip(it.label, selected = it == shelf, onClick = { shelf = it }) }
                }
            }
            if (scans) {
                item(key = "scan-note") {
                    Text(
                        if (autoTrade) "Every new bullish hit after the close buys ₹25,000 at the next open and exits on a stop trailing two average daily ranges behind."
                        else "Off. Turn on \"Paper trade every new bullish hit\" at the bottom of Scans to see what each scan earns after charges.",
                        style = MaterialTheme.typography.bodySmall, color = Chalk500,
                        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
                    )
                }
                if (setups.isNotEmpty()) {
                    item(key = "scan-table") {
                        Column {
                            SectionTitle("What each scan earned", count = setups.size)
                            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp)) {
                                setups.sortedByDescending { it.totalRupees }.forEach { s ->
                                    KeyValue(
                                        "${s.setup} (${s.trades})",
                                        String.format(Locale.US, "%s · %.0f%% wins", PaperBook.rupees(s.totalRupees), s.winRate * 100),
                                        valueColor = if (s.totalRupees >= 0) QuoteUp else QuoteDown,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (shelf == Shelf.STRATEGIES) {
                item(key = "strategy-note") {
                    Text(
                        "Follow a strategy in the Strategy tester. Each time it changes its mind after a close, it buys ₹25,000 of the stock or sells it at the next open.",
                        style = MaterialTheme.typography.bodySmall, color = Chalk500,
                        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
                    )
                }
                items(records, key = { "s:${it.title}" }) { StrategyRecordCard(it) }
            }
            item(key = "summary") { SummaryCard(stats, nifty) }
            if (lessons.isNotEmpty()) {
                item(key = "lessons") {
                    Column {
                        SectionTitle("What your trades say")
                        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp)) {
                            lessons.forEach { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp)) }
                        }
                    }
                }
            }
            val waiting = trades.filter { it.pending && it.open }.sortedByDescending { it.openedAtMillis }
            if (waiting.isNotEmpty()) item(key = "waiting-title") { SectionTitle("Waiting orders", count = waiting.size) }
            items(waiting, key = { "w${it.id}" }) { t ->
                TradeRow(t, prices[t.symbol], onOpen = { onOpenSymbol(t.symbol) }, onEdit = { editing = t.id }, onDelete = { delete(t) }, deleteLabel = "Cancel order")
            }
            val open = trades.filter { it.open && !it.pending }.sortedByDescending { it.openedAtMillis }
            item(key = "open-title") { SectionTitle("Open", count = open.size) }
            if (open.isEmpty()) {
                item(key = "open-empty") {
                    Text(
                        if (scans) "No open scan trades." else if (!mine) "No open strategy trades." else "No open paper trades. Tap + to open one at the live price, with a stop and a target.",
                        style = MaterialTheme.typography.bodySmall, color = Chalk500,
                        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
                    )
                }
            }
            items(open, key = { "o${it.id}" }) { t ->
                val last = prices[t.symbol]
                TradeRow(t, last, onOpen = { onOpenSymbol(t.symbol) }, onClose = last?.let { { closing = t.id } }, onEdit = { editing = t.id })
            }
            val closed = trades.filter { !it.open }.sortedByDescending { it.closedAtMillis }
            item(key = "closed-title") { SectionTitle("Closed", count = closed.size) }
            items(closed, key = { "c${it.id}" }) { t -> TradeRow(t, null, onOpen = { onOpenSymbol(t.symbol) }, onEdit = { editing = t.id }, onDelete = { delete(t) }) }
            if (report != null) journalReportItems(report, emptyList())
            item(key = "reset") {
                TextButton(onClick = { resetting = true }, modifier = Modifier.padding(horizontal = ScreenGutter)) { Text("Start the book again") }
            }
        }
    }

    trades.firstOrNull { it.id == closing && it.open }?.let { t ->
        // Null until the series is looked up, so a sale cannot slip through before it is.
        val inBe by produceState<Set<String>?>(null, t.symbol) { value = app.tradeToTrade(setOf(t.symbol)) }
        prices[t.symbol]?.let { last ->
            val why = inBe?.let { TradeToTrade.SAME_DAY.takeIf { _ -> TradeToTrade.locked(t, it, System.currentTimeMillis()) } }
            CloseDialog(t, last, why, ready = inBe != null && why == null, onDismiss = { closing = null }, onClose = { shares ->
                repo.close(t.id, shares, last, System.currentTimeMillis(), inBe.orEmpty())
                closing = null
            })
        }
    }
    trades.firstOrNull { it.id == editing }?.let { t ->
        EditDialog(t, prices[t.symbol], onDismiss = { editing = null }, onSave = { change ->
            repo.update(t.id) { PaperBook.stopMoved(it, change(it), quotes[t.symbol], System.currentTimeMillis()) }
            editing = null
        })
    }
    if (adding) {
        NewTradeDialog(
            app = app,
            cash = stats.cash,
            startSymbol = startSymbol,
            plan = startPlan.takeIf { planned },
            onDismiss = { adding = false; planned = false },
            onOpen = { trade ->
                app.paperRepository.open(trade)
                adding = false
                planned = false
                scope.launch { runCatching { app.marketDataRepository.symbolQuote(trade.symbol) } }
            },
        )
    }
    if (resetting) {
        var cashText by remember { mutableStateOf("1000000") }
        AlertDialog(
            onDismissRequest = { resetting = false },
            title = { Text("Start again") },
            text = {
                Column {
                    Text("Clears every paper trade and starts with this much cash.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(cashText, { cashText = it.filter(Char::isDigit) }, label = { Text("Starting cash, ₹") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            },
            confirmButton = {
                TextButton(onClick = { undo.dismiss(); repo.reset(cashText.toDoubleOrNull()?.takeIf { it > 0 } ?: PaperBook.DEFAULT_CASH); resetting = false }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { resetting = false }) { Text("Cancel") } },
        )
    }
}

/** The same strategy on past prices, on paper and with real money, so a test that flattered itself shows. */
@Composable
private fun StrategyRecordCard(r: StrategyRecord) = NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp)) {
    Text(r.title, style = MaterialTheme.typography.titleSmall)
    listOf("Past test" to r.backtest, "On paper" to r.paper, "Your own trades" to r.live).forEach { (label, record) ->
        KeyValue(
            label,
            record?.let { String.format(Locale.US, "%d trades · %.0f%% won · %+.2f%% each", it.trades, it.winPercent, it.averagePercent) } ?: "none yet",
            valueColor = if (record == null) Chalk500 else if (record.averagePercent >= 0) QuoteUp else QuoteDown,
        )
    }
    Text(r.verdict, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
    Text(
        "The test covers up to two years of the stocks you follow or hold, filled at the next open after a signal, after charges and slippage " +
            "(stricter than it used to be). Paper is after charges. Yours are journal trades logged under exactly this name, before charges.",
        style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun SummaryCard(s: PaperStats, nifty: Double?) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        StatStrip(
            listOf(
                Stat("Equity", PaperBook.compact(s.equity)),
                Stat("Return", String.format(Locale.US, "%+.2f%%", s.returnPercent), color = if (s.returnPercent >= 0) QuoteUp else QuoteDown,
                    caption = nifty?.let { String.format(Locale.US, "Nifty %+.2f%%", it) }),
                Stat("Cash", PaperBook.compact(s.cash)),
            ),
        )
        StatStrip(
            listOf(
                Stat("Open P&L", PaperBook.compact(s.unrealised), color = if (s.unrealised >= 0) QuoteUp else QuoteDown),
                Stat("Booked", PaperBook.compact(s.realised), color = if (s.realised >= 0) QuoteUp else QuoteDown),
                Stat("Charges", PaperBook.compact(s.charges)),
            ),
        )
        StatStrip(
            listOf(
                Stat("Win rate", s.winRate?.let { String.format(Locale.US, "%.0f%%", it * 100) } ?: "—", caption = "${s.closed} closed"),
                Stat("Avg R", s.averageR?.let { String.format(Locale.US, "%+.2f", it) } ?: "—"),
                Stat("Worst fall", String.format(Locale.US, "%.1f%%", s.maxDrawdown)),
            ),
        )
        if (s.curve.size >= 3) {
            val up = QuoteUp
            val down = QuoteDown
            Canvas(Modifier.fillMaxWidth().height(70.dp).padding(top = 8.dp)) {
                val lo = s.curve.min()
                val hi = s.curve.max().takeIf { it > lo } ?: (lo + 1)
                val path = Path()
                s.curve.forEachIndexed { i, v ->
                    val x = i / (s.curve.size - 1f) * size.width
                    val y = ((hi - v) / (hi - lo) * size.height).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, if (s.curve.last() >= s.startCash) up else down, style = Stroke(3f))
                val base = ((hi - s.startCash) / (hi - lo) * size.height).toFloat().coerceIn(0f, size.height)
                drawLine(androidx.compose.ui.graphics.Color.Gray.copy(alpha = 0.4f), Offset(0f, base), Offset(size.width, base), 1f)
            }
        }
    }
}

@Composable
private fun TradeRow(
    t: PaperTrade,
    last: Double?,
    onOpen: () -> Unit,
    onClose: (() -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    deleteLabel: String = "Delete",
) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${t.symbol} · ${if (t.long) "Long" else "Short"} ${t.quantity} shares", style = MaterialTheme.typography.titleSmall)
                Text(
                    (if (t.pending) t.limit?.let { "Limit ${price(it)}" } ?: "Market order" else "In ${price(t.entry)}") +
                        (t.stop?.let { " · stop ${price(it)}" } ?: "") + (t.trail?.let { " trailing ${price(it)}" } ?: "") +
                        (t.target?.let { " · target ${price(it)}" } ?: "") +
                        (if (t.intraday) " · intraday" else "") + (if (t.open && t.sellAfter != null) " · sells at the next open" else "") + (if (t.setup.isNotBlank()) " · ${t.setup}" else ""),
                    style = MaterialTheme.typography.labelSmall, color = Chalk500,
                )
                Text(
                    if (t.pending && t.open) "Placed ${at(t.openedAtMillis)}, waiting to fill" + if (t.limit == null) ". Cancelled if not filled in one session" else ""
                    else if (t.pending) "${t.exitReason} · placed ${at(t.openedAtMillis)}"
                    else if (t.open) "${PaperBook.rupees(t.cost)} invested · opened ${at(t.openedAtMillis)}"
                    else "${t.exitReason ?: "Closed"} at ${price(t.exit ?: 0.0)} · ${at(t.closedAtMillis ?: 0)} · charges ${PaperBook.rupees(t.charges)}",
                    style = MaterialTheme.typography.labelSmall, color = Chalk500,
                )
                val bestR = t.bestR
                val worstR = t.worstR
                if (!t.pending && bestR != null && worstR != null) {
                    Text(String.format(Locale.US, "Went as far as %+.1fR for you, %+.1fR against", bestR, worstR), style = MaterialTheme.typography.labelSmall, color = Chalk500)
                }
                if (t.mistakes.isNotEmpty()) Text(t.mistakes.joinToString(" · ") { it.label }, style = MaterialTheme.typography.labelSmall, color = QuoteDown)
                if (t.note.isNotBlank()) Text(t.note, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }
            val pnl = if (t.pending) null else if (t.open) last?.let { t.pnlAt(it) } else t.realised
            Column(horizontalAlignment = Alignment.End) {
                pnl?.let { Text(PaperBook.rupees(it), style = NumStyle, color = if (it >= 0) QuoteUp else QuoteDown) }
                (t.rMultiple ?: last?.takeIf { !t.pending }?.let(t::rAt))?.let { Text(String.format(Locale.US, "%+.1fR", it), style = NumStyle, color = Chalk500) }
                if (t.open && last != null) Text(price(last), style = NumStyle, color = Chalk500)
            }
        }
        Row {
            if (onClose != null) TextButton(onClick = onClose) { Text("Close") }
            if (onEdit != null) TextButton(onClick = onEdit) { Text(if (t.open) "Edit" else "Review") }
            if (onDelete != null) TextButton(onClick = onDelete) { Text(deleteLabel, color = Chalk500) }
        }
    }
}

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, whole: Boolean = false, help: String? = null) {
    // Under the field, where it wraps; a label that long would run over the field above.
    val below = if (!whole && PaperPrefill.unreadable(value)) PaperPrefill.UNREADABLE else help
    OutlinedTextField(
        value, { onChange(if (whole) it.filter(Char::isDigit) else it) }, label = { Text(label) }, singleLine = true, modifier = modifier,
        isError = !whole && PaperPrefill.unreadable(value), supportingText = below?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = if (whole) KeyboardType.Number else KeyboardType.Decimal),
    )
}

@Composable
private fun CloseDialog(t: PaperTrade, last: Double, why: String?, ready: Boolean, onDismiss: () -> Unit, onClose: (Int) -> Unit) {
    var shares by rememberSaveable(t.id) { mutableStateOf("${t.quantity}") }
    val n = shares.toIntOrNull()?.takeIf { it in 1..t.quantity }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Close ${t.symbol}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NumberField(shares, { shares = it }, "Shares, of ${t.quantity}", whole = true)
                ChipStrip {
                    NfChip("All", selected = n == t.quantity, onClick = { shares = "${t.quantity}" })
                    if (t.quantity > 1) NfChip("Half", selected = n == t.quantity / 2, onClick = { shares = "${t.quantity / 2}" })
                }
                Text("Fills at the market: ${price(PaperBook.slipped(last, buying = !t.long))} after slippage.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                why?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = n != null && ready, onClick = { n?.let(onClose) }) { Text("Close trade") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun EditDialog(t: PaperTrade, last: Double?, onDismiss: () -> Unit, onSave: ((PaperTrade) -> PaperTrade) -> Unit) {
    fun text(v: Double?) = v?.let { String.format(Locale.US, "%.2f", it) }.orEmpty()
    var stop by rememberSaveable(t.id) { mutableStateOf(text(t.stop)) }
    var target by rememberSaveable(t.id) { mutableStateOf(text(t.target)) }
    var trail by rememberSaveable(t.id) { mutableStateOf(text(t.trail)) }
    var note by rememberSaveable(t.id) { mutableStateOf(t.note) }
    var mistakes by remember(t.id) { mutableStateOf(t.mistakes) }
    val from = if (t.pending) t.entry else last ?: t.entry
    val st = PaperPrefill.figure(stop)
    val tg = PaperPrefill.figure(target)
    val unreadable = listOf(stop, target, trail).any(PaperPrefill::unreadable)
    // On the wrong side of the price either would close the trade the moment it was saved.
    val valid = !t.open || (
        !unreadable &&
            (st == null || if (t.long) st < from else st > from) && (tg == null || if (t.long) tg > from else tg < from)
        )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (t.open) "Edit ${t.symbol}" else "What did ${t.symbol} teach you?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (t.open) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        NumberField(stop, { stop = it }, "Stop", Modifier.weight(1f))
                        NumberField(target, { target = it }, "Target", Modifier.weight(1f))
                    }
                    NumberField(trail, { trail = it }, "Trail the stop by, ₹ (optional)")
                    if (!t.pending) TextButton(onClick = { stop = text(t.entry) }) { Text("Stop to entry price") }
                    if (!valid && !unreadable) Text("The stop and target have to sit either side of ${price(from)}.", style = MaterialTheme.typography.labelSmall, color = QuoteDown)
                }
                OutlinedTextField(note, { note = it.take(280) }, label = { Text("Note") }, maxLines = 4)
                if (!t.open) MistakeChips(mistakes) { mistakes = it }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                val trailBy = PaperPrefill.figure(trail)
                onSave { now ->
                    if (!now.open) now.copy(note = note.trim(), mistakes = mistakes)
                    // Risk is what the first stop allowed; one added late is the first there is.
                    else now.copy(stop = st, target = tg, trail = trailBy, note = note.trim(), firstStop = if (now.pending) st else now.firstStop ?: st)
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NewTradeDialog(
    app: AppContainer, cash: Double, startSymbol: String?, plan: PaperPrefill?, onDismiss: () -> Unit, onOpen: (PaperTrade) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var symbol by rememberSaveable { mutableStateOf(startSymbol.orEmpty()) }
    var long by rememberSaveable { mutableStateOf(plan?.long ?: true) }
    var limitOrder by rememberSaveable { mutableStateOf(false) }
    // Market or Limit picked by hand: a price arriving later leaves it be.
    var tapped by rememberSaveable { mutableStateOf(false) }
    var intraday by rememberSaveable { mutableStateOf(plan?.intraday ?: false) }
    // The live price, with the symbol it belongs to: a price must never open another stock.
    var quoted by rememberSaveable { mutableStateOf("") }
    var ltp by rememberSaveable { mutableStateOf<Double?>(null) }
    var limit by rememberSaveable { mutableStateOf("") }
    var stop by rememberSaveable { mutableStateOf(plan?.let { PaperPrefill.field(it.stop) }.orEmpty()) }
    var target by rememberSaveable { mutableStateOf(plan?.target?.let(PaperPrefill::field).orEmpty()) }
    var trail by rememberSaveable { mutableStateOf("") }
    var qty by rememberSaveable { mutableStateOf(plan?.quantity?.toString().orEmpty()) }
    var setup by rememberSaveable { mutableStateOf(plan?.setup?.take(40).orEmpty()) }
    // False once another stock is looked up: the plan's numbers are not for it.
    var fromPlan by rememberSaveable { mutableStateOf(plan != null) }
    var status by remember { mutableStateOf<String?>(null) }
    val risk = app.tradingPreferences.current()
    fun setLevels(price: Double) {
        stop = String.format(Locale.US, "%.2f", if (long) price * 0.97 else price * 1.03)
        target = String.format(Locale.US, "%.2f", if (long) price * 1.06 else price * 0.94)
    }
    // The levels belong to a side: a long's target would close a short at once.
    fun setSide(isLong: Boolean) {
        if (long == isLong) return
        long = isLong
        // Shares cannot be sold short overnight in the cash market.
        if (!isLong) intraday = true
        val price = ltp
        if (price != null) {
            setLevels(price)
        } else {
            stop = ""
            target = ""
        }
    }
    fun fetch() {
        val s = symbol.trim().uppercase()
        if (s.isEmpty()) return
        status = "Getting $s's price…"
        scope.launch {
            val snap = runCatching { app.marketDataRepository.symbolQuote(s) }.getOrNull()
            val now = snap?.ltp ?: app.quoteRepository.quotes().value[s]?.ltp
            if (s != symbol.trim().uppercase()) return@launch
            if (now == null) {
                status = "No live price for $s. Check the symbol."
            } else {
                val planned = plan?.takeIf { fromPlan && it.symbol == s }
                if (planned == null) {
                    if (fromPlan) {
                        fromPlan = false
                        qty = ""
                        setup = ""
                        if (!tapped) limitOrder = false
                    }
                    if (quoted != s || (stop.isBlank() && target.isBlank())) setLevels(now)
                    limit = String.format(Locale.US, "%.2f", now)
                } else if (quoted != s) {
                    // The first price decides how the plan's entry is asked for; later ones leave it be.
                    val (asLimit, at) = planned.onFirstPrice(now, tapped, limitOrder, limit)
                    limitOrder = asLimit
                    limit = at
                }
                quoted = s
                ltp = now
                status = null
            }
        }
    }
    LaunchedEffect(Unit) { if (symbol.isNotBlank() && ltp == null) fetch() }
    val live = MarketClock.phase(System.currentTimeMillis()) == MarketPhase.OPEN
    val price = ltp?.takeIf { quoted == symbol.trim().uppercase() }
    val e = if (limitOrder) PaperPrefill.figure(limit)?.takeIf { price != null } else price?.let { PaperOrders.entry(it, long, null) }
    val st = PaperPrefill.figure(stop)
    val tg = PaperPrefill.figure(target)
    val suggested = e?.let { PaperBook.sizeFor(it, st, PaperOrders.riskRupees(risk.riskRupees), cash) }
    val q = if (qty.isBlank()) suggested ?: 0 else qty.toIntOrNull() ?: 0
    // By symbol, so an answer for another one is never used. The price's quote also says the series.
    val series by produceState<Pair<String, Boolean>?>(null, quoted, ltp, status) { value = quoted to (quoted in app.tradeToTrade(setOf(quoted))) }
    val inBe = series?.takeIf { it.first == quoted }?.second
    fun order(now: Long): PaperOrder? = if (price == null || e == null) null else PaperOrders.place(
        PaperAsk(
            symbol = quoted, long = long, price = price, quantity = if (qty.isBlank()) null else qty.toIntOrNull() ?: 0,
            stop = st, target = tg, limit = e.takeIf { limitOrder }, trail = PaperPrefill.figure(trail), intraday = intraday, setup = setup.trim(),
            tradeToTrade = inBe == true,
        ),
        cash, PaperOrders.riskRupees(risk.riskRupees), live, now,
    )
    // A field that cannot be read is not the same as one left blank.
    val valid = inBe != null && order(0) is PaperOrder.Ok && listOf(stop, target, trail).none(PaperPrefill::unreadable)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New paper trade") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SymbolField(symbol, { symbol = it }, "Stock", Modifier.weight(1f), onPick = { symbol = it; fetch() })
                    TextButton(onClick = ::fetch) { Text("Price") }
                }
                price?.let { Text("Last ${price(it)}", style = NumStyle) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    NfChip("Long", selected = long, onClick = { setSide(true) }, accent = QuoteUp)
                    NfChip("Short", selected = !long, onClick = { setSide(false) }, accent = QuoteDown)
                    NfChip("Intraday", selected = intraday, onClick = { if (long) intraday = !intraday })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    NfChip("Market", selected = !limitOrder, onClick = { limitOrder = false; tapped = true })
                    NfChip("Limit", selected = limitOrder, onClick = { limitOrder = true; tapped = true })
                }
                if (limitOrder) NumberField(limit, { limit = it }, if (long) "Buy at or below" else "Sell at or above")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField(stop, { stop = it }, "Stop", Modifier.weight(1f))
                    NumberField(target, { target = it }, "Target", Modifier.weight(1f))
                }
                NumberField(trail, { trail = it }, "Trail, ₹", help = "Optional: how far the stop follows the price.")
                NumberField(qty, { qty = it }, "Shares", whole = true, help = suggested?.let { "Blank: $it" })
                OutlinedTextField(setup, { setup = it.take(40) }, label = { Text("Setup (optional)") }, singleLine = true)
                if (e != null && q > 0) {
                    Text(
                        "Uses ${PaperBook.rupees(q * e)} of ${PaperBook.rupees(cash)} cash" + st?.let { " · risks ${PaperBook.rupees(kotlin.math.abs(e - it) * q)}" }.orEmpty(),
                        style = MaterialTheme.typography.labelSmall, color = if (q * e > cash) QuoteDown else Chalk500,
                    )
                }
                val atOnce = price?.let { last -> e?.takeIf { limitOrder }?.let { PaperPrefill.atOnce(long, it, last, live) } }
                Text(
                    atOnce?.let { it + if (intraday) " Squares off at 3:20 pm." else "" } ?: (when {
                        limitOrder -> "Waits until the price trades through your limit, not just touches it."
                        live -> "Fills now, with 0.05% slippage."
                        else -> "The market is shut, so this fills at the next open."
                    } + if (intraday) " Squares off at 3:20 pm." else ""),
                    style = MaterialTheme.typography.labelSmall, color = Chalk500,
                )
                // Why the rules refuse it, so the button is not dead without a reason.
                (order(0) as? PaperOrder.Bad)?.let {
                    Text(it.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                status?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Accent) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { (order(System.currentTimeMillis()) as? PaperOrder.Ok)?.let { onOpen(it.trade) } },
            ) { Text(if (limitOrder || !live) "Place order" else "Open") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
