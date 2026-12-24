package com.abhinavxt.newsforge.ui.paper

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperStats
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val WHEN = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH)
private fun at(ms: Long) = WHEN.format(Instant.ofEpochMilli(ms).atZone(ZoneId.of("Asia/Kolkata")))
private fun price(v: Double) = String.format(Locale.US, "₹%,.2f", v)

/**
 * Paper trading: open a position at the live price with a stop and target, and let the
 * background watch close it when either trades. Forward-tests a scan or a hunch with no
 * money at risk, and keeps the score in rupees and in R.
 */
@Composable
fun PaperScreen(app: AppContainer, onOpenSymbol: (String) -> Unit, onBack: () -> Unit, startSymbol: String? = null) {
    val book by app.paperRepository.book.collectAsStateWithLifecycle()
    val quotes by app.quoteRepository.quotes().collectAsStateWithLifecycle()
    val snapshots by app.marketDataRepository.snapshots().collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var adding by rememberSaveable { mutableStateOf(startSymbol != null) }
    var resetting by rememberSaveable { mutableStateOf(false) }
    val (startCash, trades) = book
    val prices: Map<String, Double> = remember(quotes, snapshots) {
        quotes.mapNotNull { (k, v) -> v.ltp?.let { k to it } }.toMap() + snapshots.mapValues { it.value.ltp }
    }
    val stats = remember(book, prices) { PaperBook.stats(startCash, trades, prices) }
    LaunchedEffect(trades.filter { it.open }.map { it.symbol }.toSet()) {
        for (s in trades.filter { it.open }.map { it.symbol }.distinct()) runCatching { app.marketDataRepository.symbolQuote(s) }
        runCatching { com.abhinavxt.newsforge.work.checkPaperTrades(app) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "Paper trading",
                subtitle = "Virtual ${PaperBook.compact(startCash)} · auto stops and targets",
                onBack = onBack,
                actions = { IconCircleButton(R.drawable.ic_add, "New paper trade", onClick = { adding = true }) },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "summary") { SummaryCard(stats) }
            val open = trades.filter { it.open }.sortedByDescending { it.openedAtMillis }
            item(key = "open-title") { SectionTitle("Open", count = open.size) }
            if (open.isEmpty()) {
                item(key = "open-empty") {
                    Text(
                        "No open paper trades. Tap + to open one at the live price, with a stop and a target.",
                        style = MaterialTheme.typography.bodySmall, color = Chalk500,
                        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
                    )
                }
            }
            items(open, key = { "o${it.id}" }) { t ->
                val last = prices[t.symbol]
                TradeRow(t, last, onOpen = { onOpenSymbol(t.symbol) }, onClose = last?.let { p -> { app.paperRepository.close(t.id, p, System.currentTimeMillis()) } })
            }
            val closed = trades.filter { !it.open }.sortedByDescending { it.closedAtMillis }
            item(key = "closed-title") { SectionTitle("Closed", count = closed.size) }
            items(closed, key = { "c${it.id}" }) { t -> TradeRow(t, null, onOpen = { onOpenSymbol(t.symbol) }, onClose = null, onDelete = { app.paperRepository.delete(t.id) }) }
            item(key = "reset") {
                TextButton(onClick = { resetting = true }, modifier = Modifier.padding(horizontal = ScreenGutter)) { Text("Start the book again") }
            }
        }
    }

    if (adding) {
        NewTradeDialog(
            app = app,
            cash = stats.cash,
            startSymbol = startSymbol,
            onDismiss = { adding = false },
            onOpen = { trade ->
                app.paperRepository.open(trade)
                adding = false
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
                TextButton(onClick = { app.paperRepository.reset(cashText.toDoubleOrNull()?.takeIf { it > 0 } ?: PaperBook.DEFAULT_CASH); resetting = false }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { resetting = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SummaryCard(s: PaperStats) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        StatStrip(
            listOf(
                Stat("Equity", PaperBook.compact(s.equity)),
                Stat("Return", String.format(Locale.US, "%+.2f%%", s.returnPercent), color = if (s.returnPercent >= 0) QuoteUp else QuoteDown),
                Stat("Cash", PaperBook.compact(s.cash)),
            ),
        )
        StatStrip(
            listOf(
                Stat("Open P&L", PaperBook.compact(s.unrealised), color = if (s.unrealised >= 0) QuoteUp else QuoteDown),
                Stat("Booked", PaperBook.compact(s.realised), color = if (s.realised >= 0) QuoteUp else QuoteDown),
                Stat("Win rate", s.winRate?.let { String.format(Locale.US, "%.0f%%", it * 100) } ?: "—", caption = "${s.closed} closed"),
                Stat("Avg R", s.averageR?.let { String.format(Locale.US, "%+.2f", it) } ?: "—", caption = String.format(Locale.US, "DD %.1f%%", s.maxDrawdown)),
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
private fun TradeRow(t: PaperTrade, last: Double?, onOpen: () -> Unit, onClose: (() -> Unit)?, onDelete: (() -> Unit)? = null) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${t.symbol} · ${if (t.long) "Long" else "Short"} ${t.quantity}", style = MaterialTheme.typography.titleSmall)
                Text(
                    "In ${price(t.entry)}" + (t.stop?.let { " · stop ${price(it)}" } ?: "") + (t.target?.let { " · target ${price(it)}" } ?: "") +
                        (if (t.setup.isNotBlank()) " · ${t.setup}" else ""),
                    style = MaterialTheme.typography.labelSmall, color = Chalk500,
                )
                Text(
                    if (t.open) "Opened ${at(t.openedAtMillis)}" else "${t.exitReason ?: "Closed"} at ${price(t.exit ?: 0.0)} · ${at(t.closedAtMillis ?: 0)}",
                    style = MaterialTheme.typography.labelSmall, color = Chalk500,
                )
            }
            val pnl = if (t.open) last?.let { t.pnlAt(it) } else t.realised
            Column(horizontalAlignment = Alignment.End) {
                pnl?.let { Text(PaperBook.rupees(it), style = NumStyle, color = if (it >= 0) QuoteUp else QuoteDown) }
                t.rMultiple?.let { Text(String.format(Locale.US, "%+.1fR", it), style = NumStyle, color = Chalk500) }
                if (t.open && last != null) Text(price(last), style = NumStyle, color = Chalk500)
                if (onClose != null) TextButton(onClick = onClose) { Text("Close") }
                if (onDelete != null) TextButton(onClick = onDelete) { Text("Delete", color = Chalk500) }
            }
        }
    }
}

@Composable
private fun NewTradeDialog(app: AppContainer, cash: Double, startSymbol: String?, onDismiss: () -> Unit, onOpen: (PaperTrade) -> Unit) {
    val scope = rememberCoroutineScope()
    var symbol by rememberSaveable { mutableStateOf(startSymbol.orEmpty()) }
    var long by rememberSaveable { mutableStateOf(true) }
    var entry by rememberSaveable { mutableStateOf("") }
    var stop by rememberSaveable { mutableStateOf("") }
    var target by rememberSaveable { mutableStateOf("") }
    var qty by rememberSaveable { mutableStateOf("") }
    var setup by rememberSaveable { mutableStateOf("") }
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
        val price = entry.toDoubleOrNull()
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
            val ltp = snap?.ltp ?: app.quoteRepository.quotes().value[s]?.ltp
            if (ltp == null) {
                status = "No live price for $s. Check the symbol."
            } else {
                entry = String.format(Locale.US, "%.2f", ltp)
                if (stop.isBlank() && target.isBlank()) setLevels(ltp)
                status = null
            }
        }
    }
    LaunchedEffect(Unit) { if (symbol.isNotBlank()) fetch() }
    val e = entry.toDoubleOrNull()
    val st = stop.toDoubleOrNull()
    val tg = target.toDoubleOrNull()
    val suggested = e?.let { PaperBook.sizeFor(it, st, riskRupees(risk), cash) }
    val q = qty.toIntOrNull() ?: suggested ?: 0
    val valid = symbol.isNotBlank() && e != null && e > 0 && q > 0 && q * e <= cash &&
        (if (st == null) stop.isBlank() else if (long) st < e else st > e) &&
        (if (tg == null) target.isBlank() else if (long) tg > e else tg < e)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New paper trade") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(symbol, { symbol = it.uppercase().trim() }, label = { Text("Symbol") }, singleLine = true, modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
                    TextButton(onClick = ::fetch) { Text("Price") }
                }
                ChipStrip {
                    NfChip("Long", selected = long, onClick = { setSide(true) }, accent = QuoteUp)
                    NfChip("Short", selected = !long, onClick = { setSide(false) }, accent = QuoteDown)
                }
                OutlinedTextField(entry, { entry = it }, label = { Text("Entry (live price)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(stop, { stop = it }, label = { Text("Stop") }, singleLine = true, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    OutlinedTextField(target, { target = it }, label = { Text("Target") }, singleLine = true, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
                OutlinedTextField(qty, { qty = it.filter(Char::isDigit) }, label = { Text("Quantity" + (suggested?.let { " (risk-sized: $it)" } ?: "")) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(setup, { setup = it.take(40) }, label = { Text("Setup (optional)") }, singleLine = true)
                if (e != null && q > 0) {
                    Text(
                        "Uses ${PaperBook.rupees(q * e)} of ${PaperBook.rupees(cash)} cash" + (st?.let { " · risks ${PaperBook.rupees(kotlin.math.abs(e - it) * q)}" } ?: ""),
                        style = MaterialTheme.typography.labelSmall, color = Chalk500,
                    )
                }
                status?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Accent) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    onOpen(
                        PaperTrade(
                            id = System.currentTimeMillis(), symbol = symbol.trim().uppercase(), long = long, quantity = q, entry = e!!,
                            stop = st, target = tg, openedAtMillis = System.currentTimeMillis(), setup = setup.trim(),
                        ),
                    )
                },
            ) { Text("Open") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun riskRupees(s: com.abhinavxt.newsforge.data.TradingSettings): Double = s.riskRupees.takeIf { it > 0 } ?: 5000.0
