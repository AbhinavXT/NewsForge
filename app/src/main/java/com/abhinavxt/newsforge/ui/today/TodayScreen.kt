package com.abhinavxt.newsforge.ui.today

import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.market.BuyerWarning
import com.abhinavxt.newsforge.core.market.GamePlanCard
import com.abhinavxt.newsforge.core.market.MoodLevel
import com.abhinavxt.newsforge.core.market.WarningLevel
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.util.Locale

/** Amber for caution: between the up and down colours, never confused with either. */
internal val Caution = Color(0xFFE0A030)

@Composable
fun TodayScreen(
    state: TodayUiState,
    onRefresh: () -> Unit,
    onOpenSymbol: (String) -> Unit,
    onOpenJournal: () -> Unit,
    onSetRisk: (Double) -> Unit,
    onSetMaxCapital: (Double) -> Unit,
    onSetLiveScanAlerts: (Boolean) -> Unit,
    onSetRangeBreakAlerts: (Boolean) -> Unit,
    onSetPreOpenAlert: (Boolean) -> Unit,
    onBack: () -> Unit,
    /** The desk's brief and signals, when TickerForge is connected. */
    extraItems: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var showAllGappers by rememberSaveable { mutableStateOf(false) }
    var leaderTab by rememberSaveable { mutableStateOf(true) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "Today",
                subtitle = if (state.refreshing) "Updating…" else "Mood, gaps and your game plan",
                onBack = onBack,
                actions = {
                    IconCircleButton(
                        icon = R.drawable.ic_refresh,
                        contentDescription = "Refresh",
                        onClick = onRefresh,
                        enabled = !state.refreshing,
                    )
                },
            )
        },
    ) { padding ->
        NfPullToRefresh(state.refreshing, onRefresh, Modifier.padding(padding)) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                item(key = "mood") { MoodCard(state) }
                extraItems()
                pulseItems(state)

                item(key = "journal") {
                    NfCard(
                        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
                        onClick = onOpenJournal,
                        contentPadding = PaddingValues(14.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Trade journal", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                val best = state.setupStats.firstOrNull()
                                Text(
                                    buildString {
                                        append("${state.openTrades} open")
                                        best?.let {
                                            append(" · ${it.setup}: ${it.trades} trades, ")
                                            append("%.0f%% wins, %+.2fR avg".format(Locale.US, it.winRate * 100, it.averageR))
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Chalk500,
                                )
                            }
                            Text("›", style = MaterialTheme.typography.titleLarge, color = Chalk500)
                        }
                    }
                }

                // Pre-open gappers.
                val gappers = state.gappers
                item(key = "gap-title") {
                    SectionTitle(
                        "Pre-open gaps",
                        count = gappers.size,
                        trailing = state.preOpen?.stampedAt?.let { { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500) } },
                    )
                }
                if (gappers.isEmpty()) {
                    item(key = "gap-empty") {
                        Note(
                            if (state.preOpen == null) {
                                "The pre-open auction runs 09:00–09:08. Its gaps show here from then."
                            } else {
                                "No F&O stock is gapping 2 % or more."
                            }
                        )
                    }
                } else {
                    item(key = "gap-strip") {
                        state.preOpen?.let { snap ->
                            StatStrip(
                                listOf(
                                    Stat("Gap up", gappers.count { it.row.gapPercent > 0 }.toString(), color = QuoteUp),
                                    Stat("Gap down", gappers.count { it.row.gapPercent < 0 }.toString(), color = QuoteDown),
                                    Stat("On news", gappers.count { it.headline != null }.toString()),
                                    Stat("Adv / dec", "${snap.advances} / ${snap.declines}"),
                                ),
                                Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
                            )
                        }
                    }
                    val shown = if (showAllGappers) gappers else gappers.take(8)
                    items(shown, key = { "gap-${it.row.symbol}" }) { gapper -> GapperRow(gapper) { onOpenSymbol(gapper.row.symbol) } }
                    if (gappers.size > 8) {
                        item(key = "gap-more") {
                            TextButton(
                                onClick = { showAllGappers = !showAllGappers },
                                modifier = Modifier.padding(horizontal = ScreenGutter),
                            ) { Text(if (showAllGappers) "Show fewer" else "Show all ${gappers.size}") }
                        }
                    }
                }

                // Your list, live.
                if (state.live.isNotEmpty()) {
                    item(key = "live-title") { SectionTitle("Your list now", count = state.live.size) }
                    item(key = "live-note") {
                        Note("Busiest first. VWAP side, volume against normal and the order book, from the exchange.")
                    }
                    items(state.live.take(15), key = { "live-${it.symbol}" }) { row -> LiveLine(row) { onOpenSymbol(row.symbol) } }
                }

                // Game plan.
                item(key = "plan-title") { SectionTitle("Game plan", count = state.plans.size) }
                if (state.plans.isEmpty()) {
                    item(key = "plan-empty") { Note("Follow a few stocks to get their levels and warnings here each morning.") }
                }
                items(state.plans, key = { "plan-${it.symbol}" }) { card -> PlanCard(card) { onOpenSymbol(card.symbol) } }

                // Leaders and laggards.
                state.movers?.takeIf { it.leaders.isNotEmpty() }?.let { movers ->
                    item(key = "lead-title") {
                        SectionTitle(
                            "Against ${movers.index}",
                            trailing = movers.indexChangePercent?.let { { Delta(it) } },
                        )
                    }
                    item(key = "lead-tabs") {
                        ChipStrip {
                            NfChip("Leaders", selected = leaderTab, onClick = { leaderTab = true }, accent = QuoteUp)
                            NfChip("Laggards", selected = !leaderTab, onClick = { leaderTab = false }, accent = QuoteDown)
                        }
                    }
                    val list = if (leaderTab) movers.leaders else movers.laggards
                    items(list, key = { "lead-${it.symbol}" }) { mover ->
                        SymbolLine(
                            symbol = mover.symbol,
                            middle = movers.relative(mover)?.let { "%+.1f pts".format(Locale.US, it) },
                            middleColor = if ((movers.relative(mover) ?: 0.0) >= 0) QuoteUp else QuoteDown,
                            change = mover.changePercent,
                            onClick = { onOpenSymbol(mover.symbol) },
                        )
                    }
                }

                // The exchange's lists, futures open interest and positioning.
                exchangeItems(state, onOpenSymbol)

                // Delivery.
                if (state.delivery.isNotEmpty()) {
                    item(key = "del-title") {
                        SectionTitle(
                            "Delivery, your list",
                            trailing = state.deliveryDate?.let { { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500) } },
                        )
                    }
                    item(key = "del-note") {
                        Note("Share of the last session's volume taken as delivery. High delivery on an up day is buying meant to be held.")
                    }
                    items(state.delivery.take(12), key = { "del-${it.symbol}" }) { row ->
                        SymbolLine(
                            symbol = row.symbol,
                            middle = "%.0f%% delivered".format(Locale.US, row.deliveryPercent),
                            middleColor = if (row.deliveryPercent >= 60 && (row.changePercent ?: 0.0) > 0) QuoteUp else Chalk500,
                            change = row.changePercent,
                            onClick = { onOpenSymbol(row.symbol) },
                        )
                    }
                }

                // Block deals.
                item(key = "block-title") { SectionTitle("Block deals today", count = state.blockDeals.size) }
                if (state.blockDeals.isEmpty()) {
                    item(key = "block-empty") { Note("None reported. The block windows are 08:45–09:00 and 14:05–14:20.") }
                }
                items(state.blockDeals.take(10)) { deal ->
                    SymbolLine(
                        symbol = deal.symbol,
                        middle = "₹%,.1f cr".format(Locale.US, deal.valueRupees / 1e7),
                        change = deal.changePercent,
                        onClick = { onOpenSymbol(deal.symbol) },
                    )
                }

                // Bulk and block deals from the daily files.
                dealItems(state, onOpenSymbol)

                // Settings.
                item(key = "set-title") { SectionTitle("Trading settings") }
                item(key = "settings") {
                    Column(Modifier.padding(horizontal = ScreenGutter)) {
                        SettingRow("Risk per trade", "₹%,.0f".format(Locale.US, state.settings.riskRupees)) { editing = "risk" }
                        SettingRow(
                            "Capital per trade",
                            if (state.settings.maxCapital > 0) "₹%,.0f".format(Locale.US, state.settings.maxCapital) else "No cap",
                        ) { editing = "capital" }
                        SwitchRow("Pre-open gap alert", state.settings.preOpenAlert, onSetPreOpenAlert)
                        SwitchRow("Opening-range breakouts", state.settings.rangeBreakAlerts, onSetRangeBreakAlerts)
                        SwitchRow("Live scan alerts", state.settings.liveScanAlerts, onSetLiveScanAlerts)
                        Note("Live alerts cover followed stocks while the market watch runs. Without the desk, range breaks use the exchange's price line and skip the volume check.")
                    }
                }
            }
        }
    }

    editing?.let { which ->
        AmountDialog(
            title = if (which == "risk") "Risk per trade" else "Capital per trade",
            hint = if (which == "risk") "What one losing trade may cost, ₹" else "0 for no cap, ₹",
            initial = if (which == "risk") state.settings.riskRupees else state.settings.maxCapital,
            onDismiss = { editing = null },
            onSave = { value ->
                if (which == "risk") onSetRisk(value) else onSetMaxCapital(value)
                editing = null
            },
        )
    }
}

@Composable
private fun MoodCard(state: TodayUiState) {
    val mood = state.mood
    val color = when (mood?.level) {
        MoodLevel.FAVOURABLE -> QuoteUp
        MoodLevel.AVOID_LONGS -> QuoteDown
        MoodLevel.MIXED -> Caution
        null -> Chalk500
    }
    NfCard(
        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp),
        contentPadding = PaddingValues(16.dp),
        rail = color,
    ) {
        Eyebrow("Market mood")
        Text(
            mood?.level?.label ?: "Waiting for data",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            mood?.level?.advice ?: "Needs one quote fetch and NSE's VIX and FII figures.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
        for ((reason, point) in mood?.reasons.orEmpty()) {
            Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        point > 0 -> "▲"
                        point < 0 -> "▼"
                        else -> "•"
                    },
                    color = when {
                        point > 0 -> QuoteUp
                        point < 0 -> QuoteDown
                        else -> Chalk500
                    },
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text(reason, style = MaterialTheme.typography.bodySmall)
            }
        }
        state.cue?.let { cue ->
            val parts = listOfNotNull(
                cue.giftNifty?.let { g ->
                    "Gift Nifty %,.0f".format(Locale.US, g) +
                        (cue.giftNiftyChangePercent?.let { " (%+.2f%%)".format(Locale.US, it) }.orEmpty())
                },
                cue.usdInr?.let { "USD/INR %.2f".format(Locale.US, it) },
            )
            if (parts.isNotEmpty()) {
                Text(
                    parts.joinToString(" · ") + (cue.stampedAt?.let { " · $it" }.orEmpty()),
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        val dii = state.flows.firstOrNull { it.category.contains("DII", ignoreCase = true) }
        dii?.let {
            Text(
                "DII net ₹%,.0f cr (%s)".format(Locale.US, it.netCrore, it.date),
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun GapperRow(gapper: Gapper, onClick: () -> Unit) {
    val row = gapper.row
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ScreenGutter, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                row.symbol + if (gapper.followed) " ★" else "",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            row.buySellRatio?.let { ratio ->
                Text(
                    "B/S %.1f".format(Locale.US, ratio),
                    style = NumStyle,
                    color = if (ratio >= 1) QuoteUp else QuoteDown,
                    modifier = Modifier.padding(end = 10.dp),
                )
            }
            Text("%,.2f".format(Locale.US, row.price), style = NumStyle, modifier = Modifier.padding(end = 10.dp))
            Delta(row.gapPercent)
        }
        Text(
            gapper.headline ?: "No story since the close — gaps without news fade more often.",
            style = MaterialTheme.typography.bodySmall,
            color = if (gapper.headline != null) MaterialTheme.colorScheme.onSurface else Chalk500,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PlanCard(card: GamePlanCard, onClick: () -> Unit) {
    NfCard(
        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
        onClick = onClick,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(card.symbol, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            card.gapPercent?.let {
                Text("Gap ", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                Delta(it)
            }
        }
        if (card.warnings.isNotEmpty()) {
            WarningPills(card.warnings, Modifier.padding(top = 6.dp))
        }
        card.latestHeadline?.let {
            Text(
                "${card.newsSinceClose} since close · $it",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        val levels = buildList {
            card.previousHigh?.let { add("PDH" to it) }
            card.previousLow?.let { add("PDL" to it) }
            card.previousClose?.let { add("PDC" to it) }
            card.pivots?.let {
                add("P" to it.pivot)
                add("CPR low" to it.cpr.first)
                add("CPR high" to it.cpr.second)
                add("R1" to it.r1)
                add("S1" to it.s1)
            }
        }
        if (levels.isNotEmpty()) {
            FlowRow(
                Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for ((label, value) in levels) {
                    Row {
                        Text("$label ", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                        Text("%,.2f".format(Locale.US, value), style = NumStyle)
                    }
                }
            }
        }
        val extras = buildList {
            card.block?.let { (bottom, top) ->
                add("${if (card.blockBullish == true) "Demand" else "Supply"} zone %,.2f–%,.2f".format(Locale.US, bottom, top))
            }
            card.deliveryPercent?.let { add("%.0f%% delivered".format(Locale.US, it)) }
        }
        if (extras.isNotEmpty()) {
            Text(
                extras.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** The warnings a buyer should see before clicking buy, as coloured pills. */
@Composable
fun WarningPills(warnings: List<BuyerWarning>, modifier: Modifier = Modifier) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (warning in warnings) {
            Pill(
                text = warning.label,
                color = if (warning.level == WarningLevel.DANGER) QuoteDown else Caution,
                dot = true,
            )
        }
    }
}

@Composable
private fun SymbolLine(
    symbol: String,
    middle: String?,
    change: Double?,
    onClick: () -> Unit,
    middleColor: Color = Chalk500,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ScreenGutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        middle?.let { Text(it, style = NumStyle, color = middleColor, modifier = Modifier.padding(end = 10.dp)) }
        change?.let { Delta(it) }
    }
}

@Composable
private fun LiveLine(row: LiveRow, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ScreenGutter, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(row.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(
                listOfNotNull(
                    row.aboveVwap?.let { if (it) "▲ above VWAP" else "▼ below VWAP" },
                    row.relativeVolume?.let { "%.1f× vol".format(Locale.US, it) },
                    row.buyShare?.let { "book %d%% buy".format(Locale.US, (it * 100).toInt()) },
                    row.deliveryToday?.let { "%.0f%% deliv.".format(Locale.US, it) },
                ).joinToString(" · ").ifEmpty { "Index quote only" },
                style = MaterialTheme.typography.labelSmall,
                color = when (row.aboveVwap) {
                    true -> QuoteUp
                    false -> QuoteDown
                    null -> Chalk500
                },
            )
        }
        Text("%,.2f".format(Locale.US, row.last), style = NumStyle, modifier = Modifier.padding(end = 10.dp))
        row.changePercent?.let { Delta(it) }
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = Chalk500,
        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
    )
}

@Composable
private fun SettingRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = NumStyle, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
internal fun AmountDialog(
    title: String,
    hint: String,
    initial: Double,
    onDismiss: () -> Unit,
    onSave: (Double) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(if (initial > 0) (if (initial % 1.0 == 0.0) "%.0f" else "%.2f").format(Locale.US, initial) else "") }
    val value = text.trim().replace(",", "").ifEmpty { "0" }.toDoubleOrNull()?.takeIf { it >= 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                label = { Text(hint) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { value?.let(onSave) }, enabled = value != null) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
