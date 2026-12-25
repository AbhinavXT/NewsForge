package com.abhinavxt.newsforge.ui.options

import com.abhinavxt.newsforge.ui.components.UpdatedAgo
import com.abhinavxt.newsforge.ui.components.PullFill
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.quote.IvDay
import com.abhinavxt.newsforge.core.quote.IvHistory
import com.abhinavxt.newsforge.core.quote.LadderRow
import com.abhinavxt.newsforge.core.quote.OptionLadder
import com.abhinavxt.newsforge.core.quote.OptionPayoff
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.SymbolField
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.util.Locale

/**
 * An option chain, strike by strike, and an expiry payoff builder priced off it.
 *
 * Tap a strike to add a leg. The builder prices each leg at the strike's last trade, which
 * is what a market order would roughly pay; it is a picture of the position's shape at
 * expiry, not a fill.
 */
@Composable
fun OptionsScreen(
    state: OptionsUiState,
    onSetSymbol: (String) -> Unit,
    onSetExpiry: (String) -> Unit,
    onSetTab: (OptionsTab) -> Unit,
    onAddLeg: (LadderRow, Boolean, Boolean) -> Unit,
    onChangeLots: (Int, Int) -> Unit,
    onRemoveLeg: (Int) -> Unit,
    onClearLegs: () -> Unit,
    onPreset: (OptionPreset) -> Unit,
    onSetLot: (Int?) -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var picking by rememberSaveable { mutableStateOf<Double?>(null) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val ladder = state.ladder

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                ScreenHeader(
                    title = "${state.symbol} options",
                    subtitle = ladder?.let { l ->
                        buildString {
                            l.underlying?.let { append("Spot %,.2f".format(Locale.US, it)) }
                            if (l.expiry.isNotEmpty()) append(" · ${l.expiry}")
                        }
                    } ?: if (state.loading) "Loading the chain…" else null,
                    onBack = onBack,
                    actions = {
                        IconCircleButton(R.drawable.ic_search, "Another symbol", onClick = { typing = true })
                        IconCircleButton(R.drawable.ic_refresh, "Refresh", onClick = onRefresh)
                    },
                )
            }
        },
    ) { padding ->
        NfPullToRefresh(state.loading, onRefresh, Modifier.padding(padding)) {
            Column(Modifier.fillMaxSize()) {
                ChipStrip {
                    for (s in QUICK_SYMBOLS) NfChip(s, selected = state.symbol == s, onClick = { onSetSymbol(s) }, monospace = true)
                }
                if (ladder == null) {
                    PullFill {
                        if (!state.loading) {
                            EmptyState(
                                icon = R.drawable.ic_chart,
                                title = if (state.failed) "No chain for ${state.symbol}" else "Nothing yet",
                                body = "NSE lists options for the indices and F&O stocks only. The exchange may also be refusing requests just now.",
                                actionLabel = "Try again",
                                onAction = onRefresh,
                            )
                        }
                    }
                    return@Column
                }
                if (ladder.expiries.size > 1) {
                    ChipStrip {
                        for (e in ladder.expiries.take(8)) NfChip(e, selected = e == ladder.expiry, onClick = { onSetExpiry(e) })
                    }
                }
                UpdatedAgo(ladder.fetchedAtMillis)
                SegmentedControl(
                    options = OptionsTab.entries.map {
                        if (it == OptionsTab.BUILDER && state.legs.isNotEmpty()) "${it.label} · ${state.legs.size}" else it.label
                    },
                    selectedIndex = state.tab.ordinal,
                    onSelect = { onSetTab(OptionsTab.entries[it]) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp),
                )
                when (state.tab) {
                    OptionsTab.CHAIN -> ChainView(ladder, state.iv, onPick = { picking = it.strike })
                    OptionsTab.BUILDER -> BuilderView(state, onChangeLots, onRemoveLeg, onClearLegs, onPreset, onSetLot)
                }
            }
        }
    }

    picking?.let { strike ->
        val row = ladder?.rows?.firstOrNull { it.strike == strike }
        if (row == null) {
            picking = null
        } else {
            LegDialog(
                row = row,
                onPick = { call, buy ->
                    onAddLeg(row, call, buy)
                    picking = null
                },
                onDismiss = { picking = null },
            )
        }
    }
    if (typing) {
        SymbolDialog(
            onDone = {
                typing = false
                onSetSymbol(it)
            },
            onDismiss = { typing = false },
        )
    }
}

@Composable
private fun ChainView(ladder: OptionLadder, ivHistory: List<IvDay>, onPick: (LadderRow) -> Unit) {
    val rows = ladder.window(WINDOW)
    val maxOi = rows.maxOfOrNull { maxOf(it.call.oi, it.put.oi) }?.takeIf { it > 0 } ?: 1.0
    val spot = ladder.underlying
    val atm = ladder.atmStrike
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "stats") {
            val s = ladder.summary
            StatStrip(
                listOfNotNull(
                    s?.putCallRatio?.let { Stat("PCR", "%.2f".format(Locale.US, it), if (it > 1) "puts heavier" else "calls heavier") },
                    s?.maxPain?.let { Stat("Max pain", "%,.0f".format(Locale.US, it)) },
                    ladder.lotSize?.let { Stat("Lot", it.toString()) },
                ),
                Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp),
            )
        }
        ivHistory.lastOrNull()?.let { today ->
            item(key = "iv") {
                val rank = IvHistory.percentile(ivHistory)
                val past = ivHistory.size - 1
                Text(
                    "At-the-money IV %.1f%% on %s. ".format(Locale.US, today.iv, today.date) + when {
                        rank == null -> "Not enough history to call it cheap or dear yet: $past of ${IvHistory.MIN_DAYS} earlier days kept."
                        else -> "Higher than $rank% of the last $past days kept: options are " + (if (rank >= 70) "dear" else if (rank <= 30) "cheap" else "fairly usual") + " against their own past."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
                )
            }
        }
        item(key = "walls") {
            val s = ladder.summary ?: return@item
            Text(
                "Call walls " + s.callWalls.joinToString(" · ") { "%,.0f".format(Locale.US, it.strike) } +
                    "   Put walls " + s.putWalls.joinToString(" · ") { "%,.0f".format(Locale.US, it.strike) },
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
            )
        }
        item(key = "head") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                HeadCell("OI", 1.2f); HeadCell("Chg", 1f); HeadCell("CE", 1f)
                HeadCell("Strike", 1.1f); HeadCell("PE", 1f); HeadCell("Chg", 1f); HeadCell("OI", 1.2f)
            }
        }
        items(rows, key = { it.strike }) { row ->
            val callItm = spot != null && row.strike < spot
            val putItm = spot != null && row.strike > spot
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onPick(row) }
                    .background(if (row.strike == atm) Accent.copy(alpha = 0.10f) else Color.Transparent)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OiCell(row.call.oi, maxOi, QuoteDown, callItm, 1.2f, alignEnd = true)
                NumCell(compact(row.call.oiChange), 1f, signColor(row.call.oiChange), callItm)
                NumCell(row.call.lastPrice?.let { "%.1f".format(Locale.US, it) } ?: "–", 1f, null, callItm)
                Text(
                    "%,.0f".format(Locale.US, row.strike),
                    style = NumStyle,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1.1f),
                )
                NumCell(row.put.lastPrice?.let { "%.1f".format(Locale.US, it) } ?: "–", 1f, null, putItm)
                NumCell(compact(row.put.oiChange), 1f, signColor(row.put.oiChange), putItm)
                OiCell(row.put.oi, maxOi, QuoteUp, putItm, 1.2f, alignEnd = false)
            }
        }
        item(key = "hint") {
            Text(
                "Shaded cells are in the money. Bars are open interest: red calls are where writers cap the upside, green puts where they defend the downside. Tap a strike to add it to the payoff.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.HeadCell(text: String, weight: Float) {
    Text(
        text.uppercase(Locale.US),
        style = NumStyle.copy(fontSize = 10.sp),
        color = Chalk500,
        textAlign = TextAlign.Center,
        modifier = Modifier.weight(weight),
    )
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.NumCell(text: String, weight: Float, color: Color?, itm: Boolean) {
    Text(
        text,
        style = NumStyle.copy(fontSize = 12.sp),
        color = color ?: MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = Modifier
            .weight(weight)
            .background(if (itm) Hairline.copy(alpha = 0.5f) else Color.Transparent),
    )
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.OiCell(
    oi: Double,
    max: Double,
    color: Color,
    itm: Boolean,
    weight: Float,
    alignEnd: Boolean,
) {
    Box(
        Modifier
            .weight(weight)
            .height(20.dp)
            .background(if (itm) Hairline.copy(alpha = 0.5f) else Color.Transparent),
        contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth((oi / max).toFloat().coerceIn(0f, 1f))
                .background(color.copy(alpha = 0.28f)),
        )
        Text(
            compact(oi),
            style = NumStyle.copy(fontSize = 11.sp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun BuilderView(
    state: OptionsUiState,
    onChangeLots: (Int, Int) -> Unit,
    onRemoveLeg: (Int) -> Unit,
    onClearLegs: () -> Unit,
    onPreset: (OptionPreset) -> Unit,
    onSetLot: (Int?) -> Unit,
) {
    var editingLot by rememberSaveable { mutableStateOf(false) }
    val payoff = state.payoff
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "presets") {
            ChipStrip {
                for (p in OptionPreset.entries) NfChip(p.label, selected = false, onClick = { onPreset(p) })
            }
        }
        if (state.legs.isEmpty()) {
            item(key = "empty") {
                Text(
                    "No legs yet. Pick a ready-made position above, or tap strikes on the chain.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                    modifier = Modifier.padding(ScreenGutter),
                )
            }
            return@LazyColumn
        }
        item(key = "chart") {
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp), contentPadding = PaddingValues(12.dp)) {
                PayoffChart(state)
            }
        }
        if (payoff != null) {
            item(key = "summary") {
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                    KeyValue(
                        if (payoff.netDebit >= 0) "Net debit" else "Net credit",
                        rupees(kotlin.math.abs(payoff.netDebit)),
                    )
                    KeyValue("Max profit", payoff.maxProfit?.let(::rupees) ?: "Unlimited", valueColor = QuoteUp)
                    KeyValue("Max loss", payoff.maxLoss?.let { rupees(it) } ?: "Unlimited", valueColor = QuoteDown)
                    KeyValue(
                        "Breakeven",
                        payoff.breakevens.joinToString(" · ") { "%,.1f".format(Locale.US, it) }.ifEmpty { "None" },
                    )
                    payoff.atSpot?.let {
                        KeyValue("At spot on expiry", rupees(it), valueColor = if (it >= 0) QuoteUp else QuoteDown)
                    }
                    Row(Modifier.clickable { editingLot = true }) {
                        KeyValue("Lot size (tap to change)", state.lotSize.toString())
                    }
                }
            }
        }
        item(key = "legs-title") {
            SectionTitle("Legs", count = state.legs.size, trailing = { TextButton(onClick = onClearLegs) { Text("Clear") } })
        }
        itemsIndexed(state.legs, key = { i, leg -> "$i-${leg.call}-${leg.strike}-${leg.bought}" }) { index, leg ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        leg.label(),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (leg.bought) QuoteUp else QuoteDown,
                    )
                    Text("@ %.2f".format(Locale.US, leg.premium), style = NumStyle, color = Chalk500)
                }
                TextButton(onClick = { onChangeLots(index, if (leg.bought) -1 else 1) }) { Text("−") }
                TextButton(onClick = { onChangeLots(index, if (leg.bought) 1 else -1) }) { Text("+") }
                TextButton(onClick = { onRemoveLeg(index) }) { Text("Remove") }
            }
        }
        item(key = "note") {
            Text(
                "Expiry payoff only, priced at each strike's last trade, before brokerage and taxes. Before expiry the line is smoother: time value is still in it.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 10.dp),
            )
        }
    }
    if (editingLot) {
        NumberDialog(
            title = "Lot size",
            initial = state.lotSize.toString(),
            onDone = {
                onSetLot(it.toIntOrNull())
                editingLot = false
            },
            onDismiss = { editingLot = false },
        )
    }
}

@Composable
private fun PayoffChart(state: OptionsUiState) {
    val spot = state.ladder?.underlying
    val strikes = state.legs.map { it.strike }
    val centre = spot ?: strikes.average()
    val spread = maxOf(
        (strikes.maxOrNull() ?: centre) - (strikes.minOrNull() ?: centre),
        centre * 0.03,
    )
    val from = (minOf(strikes.minOrNull() ?: centre, centre) - spread * 0.8).coerceAtLeast(0.0)
    val to = maxOf(strikes.maxOrNull() ?: centre, centre) + spread * 0.8
    val points = OptionPayoff.curve(state.legs, state.lotSize, from, to)
    if (points.size < 2) return
    val minY = minOf(0.0, points.minOf { it.profit })
    val maxY = maxOf(0.0, points.maxOf { it.profit })
    val range = (maxY - minY).takeIf { it > 0 } ?: 1.0
    val up = QuoteUp
    val down = QuoteDown
    val axis = Chalk500
    val accent = Accent
    Column {
        Canvas(Modifier.fillMaxWidth().height(200.dp)) {
            fun x(p: Double) = ((p - from) / (to - from) * size.width).toFloat()
            fun y(v: Double) = ((maxY - v) / range * size.height).toFloat()
            val zero = y(0.0)
            // Profit above the line in green, loss below in red, by clipping one path twice.
            val path = Path().apply {
                moveTo(x(points.first().price), zero)
                for (p in points) lineTo(x(p.price), y(p.profit))
                lineTo(x(points.last().price), zero)
                close()
            }
            drawContext.canvas.save()
            drawContext.canvas.clipRect(0f, 0f, size.width, zero)
            drawPath(path, up.copy(alpha = 0.22f))
            drawContext.canvas.restore()
            drawContext.canvas.save()
            drawContext.canvas.clipRect(0f, zero, size.width, size.height)
            drawPath(path, down.copy(alpha = 0.22f))
            drawContext.canvas.restore()
            val line = Path().apply {
                points.forEachIndexed { i, p -> if (i == 0) moveTo(x(p.price), y(p.profit)) else lineTo(x(p.price), y(p.profit)) }
            }
            drawLine(axis, Offset(0f, zero), Offset(size.width, zero), strokeWidth = 1f)
            drawPath(line, accent, style = Stroke(width = 2.5f))
            spot?.let {
                drawLine(
                    axis,
                    Offset(x(it), 0f),
                    Offset(x(it), size.height),
                    strokeWidth = 1.5f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("%,.0f".format(Locale.US, from), style = NumStyle.copy(fontSize = 10.sp), color = Chalk500)
            spot?.let { Text("spot %,.0f".format(Locale.US, it), style = NumStyle.copy(fontSize = 10.sp), color = Chalk500) }
            Text("%,.0f".format(Locale.US, to), style = NumStyle.copy(fontSize = 10.sp), color = Chalk500)
        }
    }
}

@Composable
private fun LegDialog(row: LadderRow, onPick: (Boolean, Boolean) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("%,.0f strike".format(Locale.US, row.strike)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LegChoice("Call", row.call.lastPrice, row.call.iv, onBuy = { onPick(true, true) }, onSell = { onPick(true, false) })
                LegChoice("Put", row.put.lastPrice, row.put.iv, onBuy = { onPick(false, true) }, onSell = { onPick(false, false) })
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LegChoice(label: String, price: Double?, iv: Double?, onBuy: () -> Unit, onSell: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text(
                (price?.let { "%.2f".format(Locale.US, it) } ?: "no trade") + (iv?.let { " · IV %.1f".format(Locale.US, it) } ?: ""),
                style = NumStyle,
                color = Chalk500,
            )
        }
        if (price != null) {
            TonalButton("Buy", onBuy, contentColor = QuoteUp)
            Box(Modifier.width(6.dp))
            TonalButton("Sell", onSell, contentColor = QuoteDown)
        }
    }
}

@Composable
private fun SymbolDialog(onDone: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Option chain for") },
        text = {
            SymbolField(text, { text = it }, "Company, ticker or index", extra = QUICK_SYMBOLS, onDone = { onDone(text.trim()) }, onPick = onDone)
        },
        confirmButton = { TextButton(onClick = { onDone(text.trim()) }) { Text("Open") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NumberDialog(title: String, initial: String, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter(Char::isDigit) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = { TextButton(onClick = { onDone(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun signColor(v: Double): Color? = when {
    v > 0 -> QuoteUp
    v < 0 -> QuoteDown
    else -> null
}

/** 1.2L, 34.5K: OI in a cell four characters wide. */
internal fun compact(v: Double): String {
    val a = kotlin.math.abs(v)
    val sign = if (v < 0) "-" else ""
    return sign + when {
        a >= 1e7 -> "%.1fCr".format(Locale.US, a / 1e7)
        a >= 1e5 -> "%.1fL".format(Locale.US, a / 1e5)
        a >= 1e3 -> "%.1fK".format(Locale.US, a / 1e3)
        else -> "%.0f".format(Locale.US, a)
    }
}

private fun rupees(v: Double): String = (if (v < 0) "−₹" else "₹") + "%,.0f".format(Locale.US, kotlin.math.abs(v))

private const val WINDOW = 15
private val QUICK_SYMBOLS = listOf("NIFTY", "BANKNIFTY", "FINNIFTY", "MIDCPNIFTY")
