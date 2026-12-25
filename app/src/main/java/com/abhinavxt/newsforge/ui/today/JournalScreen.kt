package com.abhinavxt.newsforge.ui.today

import com.abhinavxt.newsforge.ui.components.UndoHost
import com.abhinavxt.newsforge.ui.components.rememberUndo
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.plan.JournalEntry
import com.abhinavxt.newsforge.core.plan.LossLimit
import com.abhinavxt.newsforge.core.plan.Mistake
import com.abhinavxt.newsforge.core.plan.PreTrade
import com.abhinavxt.newsforge.core.plan.SetupStats
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Trades logged from the planner, open and closed, and how each setup has paid.
 *
 * Open trades are marked to the latest quote when there is one, in R as well as rupees,
 * because R is what makes a ₹40 stock and a ₹4,000 one comparable.
 */
@Composable
fun JournalScreen(
    entries: List<JournalEntry>,
    stats: List<SetupStats>,
    quotes: Map<String, DeskPayload>,
    report: com.abhinavxt.newsforge.core.plan.JournalReport? = null,
    comparisons: List<com.abhinavxt.newsforge.core.plan.SetupComparison> = emptyList(),
    risk: com.abhinavxt.newsforge.core.plan.OpenRisk? = null,
    capital: Double = 0.0,
    onSetCapital: (Double) -> Unit = {},
    /** Closed losses that mean stop for the day; 0 for no limit. */
    dayLossLimit: Double = 0.0,
    onSetDayLossLimit: (Double) -> Unit = {},
    onClose: (Long, Double) -> Unit,
    onDelete: (Long) -> Unit,
    /** Puts a deleted trade back at its old place in [entries]. */
    onRestore: (JournalEntry, Int) -> Unit,
    onSetQuantity: (Long, Int) -> Unit = { _, _ -> },
    onSetMistakes: (Long, Set<Mistake>) -> Unit = { _, _ -> },
    /** Setup and stop, null for none; imported trades arrive with neither. */
    onSetPlan: (Long, String, Double?) -> Unit = { _, _, _ -> },
    onOpenSymbol: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var closing by rememberSaveable { mutableStateOf<Long?>(null) }
    var reviewing by rememberSaveable { mutableStateOf<Long?>(null) }
    var planning by rememberSaveable { mutableStateOf<Long?>(null) }
    var resizing by rememberSaveable { mutableStateOf<Long?>(null) }
    var settingLimit by rememberSaveable { mutableStateOf(false) }
    var settingCapital by rememberSaveable { mutableStateOf(false) }
    val open = entries.filter { it.open }.sortedByDescending { it.openedAtMillis }
    val closed = entries.filter { !it.open }.sortedByDescending { it.closedAtMillis ?: 0L }

    val undo = rememberUndo()
    val delete = { entry: JournalEntry ->
        val index = entries.indexOf(entry)
        onDelete(entry.id)
        undo.offer("${entry.symbol} trade deleted") { onRestore(entry, index) }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { UndoHost(undo) },
        topBar = {
            ScreenHeader(
                title = "Journal",
                subtitle = "${open.size} open · ${closed.size} closed",
                onBack = onBack,
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (risk != null) item(key = "open-risk") { OpenRiskCard(risk) { settingCapital = true } }
            item(key = "day-limit") { DayLimitCard(LossLimit.today(entries, System.currentTimeMillis()), dayLossLimit) { settingLimit = true } }
            if (report != null) journalReportItems(report, comparisons, PreTrade.cost(closed))
            item(key = "stats-title") { SectionTitle("By setup", count = stats.size) }
            if (stats.isEmpty()) {
                item(key = "stats-empty") {
                    Text(
                        "Log trades from a stock's planner, or log in to Zerodha and they arrive by themselves. Give each a stop, and after a few this says which setups pay you.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Chalk500,
                        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
                    )
                }
            }
            items(stats, key = { "stat-${it.setup}" }) { stat ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stat.setup, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "${stat.trades} trades · %.0f%% wins".format(Locale.US, stat.winRate * 100),
                            style = MaterialTheme.typography.labelSmall,
                            color = Chalk500,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            "%+.2fR".format(Locale.US, stat.averageR),
                            style = NumStyle,
                            color = if (stat.averageR >= 0) QuoteUp else QuoteDown,
                        )
                        Text("₹%,+.0f".format(Locale.US, stat.totalRupees), style = MaterialTheme.typography.labelSmall, color = Chalk500)
                    }
                }
            }

            item(key = "open-title") { SectionTitle("Open", count = open.size) }
            items(open, key = { "open-${it.id}" }) { entry ->
                val mark = quotes[entry.symbol]?.ltp
                TradeCard(entry, mark, onOpenSymbol) {
                    TextButton(onClick = { closing = entry.id }) { Text("Close") }
                    TextButton(onClick = { planning = entry.id }) { Text("Stop") }
                    TextButton(onClick = { resizing = entry.id }) { Text("Shares") }
                    TextButton(onClick = { delete(entry) }) { Text("Delete") }
                }
            }

            item(key = "closed-title") { SectionTitle("Closed", count = closed.size) }
            items(closed.take(100), key = { "closed-${it.id}" }) { entry ->
                TradeCard(entry, null, onOpenSymbol) {
                    TextButton(onClick = { reviewing = entry.id }) { Text("Review") }
                    TextButton(onClick = { planning = entry.id }) { Text("Stop") }
                    TextButton(onClick = { delete(entry) }) { Text("Delete") }
                }
            }
        }
    }

    if (settingLimit) {
        AmountDialog(
            title = "Loss limit for a day",
            hint = "Stop trading after losing this much, ₹; 0 for none",
            initial = dayLossLimit,
            onDismiss = { settingLimit = false },
            onSave = { onSetDayLossLimit(it); settingLimit = false },
        )
    }
    if (settingCapital) {
        AmountDialog(
            title = "Trading capital",
            hint = "All the money you trade with, ₹",
            initial = capital,
            onDismiss = { settingCapital = false },
            onSave = { onSetCapital(it); settingCapital = false },
        )
    }

    entries.firstOrNull { it.id == reviewing }?.let { entry ->
        AlertDialog(
            onDismissRequest = { reviewing = null },
            title = { Text("What did ${entry.symbol} teach you?") },
            text = { Column { MistakeChips(entry.mistakes) { onSetMistakes(entry.id, it) } } },
            confirmButton = { TextButton(onClick = { reviewing = null }) { Text("Done") } },
        )
    }

    entries.firstOrNull { it.id == planning }?.let { entry ->
        PlanDialog(entry, onDismiss = { planning = null }) { setup, stop -> onSetPlan(entry.id, setup, stop); planning = null }
    }

    resizing?.let { id ->
        val entry = entries.firstOrNull { it.id == id }
        AmountDialog(
            title = "${entry?.symbol.orEmpty()} shares",
            hint = "Number of shares",
            initial = entry?.quantity?.toDouble() ?: 0.0,
            onDismiss = { resizing = null },
            onSave = { shares ->
                if (shares >= 1) onSetQuantity(id, shares.toInt())
                resizing = null
            },
        )
    }

    closing?.let { id ->
        val entry = entries.firstOrNull { it.id == id }
        AmountDialog(
            title = "Close ${entry?.symbol.orEmpty()}",
            hint = "Exit price, ₹",
            initial = entry?.let { quotes[it.symbol]?.ltp } ?: 0.0,
            onDismiss = { closing = null },
            onSave = { price ->
                if (price > 0) onClose(id, price)
                closing = null
            },
        )
    }
}

@Composable
internal fun TradeCard(
    entry: JournalEntry,
    mark: Double?,
    onOpenSymbol: (String) -> Unit,
    actions: @Composable () -> Unit,
) {
    NfCard(
        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
        onClick = { onOpenSymbol(entry.symbol) },
        contentPadding = PaddingValues(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "${entry.symbol} · ${if (entry.long) "Long" else "Short"} ${entry.quantity} shares",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Eyebrow("${entry.setup.ifBlank { "Untagged" }} · ${DATE.format(Instant.ofEpochMilli(entry.openedAtMillis))}")
            }
            val r = entry.rMultiple ?: mark?.let { m ->
                val risk = kotlin.math.abs(entry.entry - entry.stop)
                if (risk > 0) entry.pointsAt(m) / risk else null
            }
            r?.let {
                Text(
                    "%+.2fR".format(Locale.US, it) + if (entry.open) " now" else "",
                    style = NumStyle,
                    color = if (it >= 0) QuoteUp else QuoteDown,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }
        Text(
            buildString {
                append("Entry %,.2f · ".format(Locale.US, entry.entry) + if (entry.hasStop) "stop %,.2f".format(Locale.US, entry.stop) else "no stop set")
                entry.exit?.let { append(" · exit %,.2f".format(Locale.US, it)) }
                entry.profitRupees?.let { append(" · ₹%,+.0f".format(Locale.US, it)) }
                entry.charges?.let { append((if (entry.open) " · charges ₹%,.2f" else " after ₹%,.2f charges").format(Locale.US, it)) }
            },
            style = NumStyle,
            color = Chalk500,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (entry.mistakes.isNotEmpty()) Text(entry.mistakes.joinToString(" · ") { it.label }, style = MaterialTheme.typography.labelSmall, color = QuoteDown)
        if (entry.open) {
            Text(
                "₹%,.0f invested · ".format(Locale.US, entry.entry * entry.quantity) + (mark?.let { "now %,.2f".format(Locale.US, it) } ?: "no live price yet"),
                style = NumStyle, color = Chalk500, modifier = Modifier.padding(top = 4.dp),
            )
            mark?.let {
                val profit = entry.pointsAt(it) * entry.quantity
                Text(
                    "${if (profit >= 0) "Up" else "Down"} ₹%,.0f (%+.2f%%)".format(Locale.US, kotlin.math.abs(profit), entry.pointsAt(it) / entry.entry * 100),
                    style = NumStyle, fontWeight = FontWeight.Bold, color = if (profit >= 0) QuoteUp else QuoteDown,
                )
            }
        }
        Row { actions() }
    }
}

private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.US).withZone(ZoneId.of("Asia/Kolkata"))

/** What every open trade loses together if all the stops hit. */
@Composable
private fun DayLimitCard(today: Double, limit: Double, onSet: () -> Unit) {
    val over = limit > 0 && today <= -limit
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = onSet, rail = if (over) QuoteDown else null) {
        Eyebrow("Loss limit for a day")
        Text(
            when {
                limit <= 0 -> "Not set. Tap to choose the loss that ends your day."
                over -> "Stop for today: you are down ₹%,.0f, past your ₹%,.0f limit.".format(Locale.US, -today, limit)
                else -> "₹%,.0f. Closed trades today: %s₹%,.0f.".format(Locale.US, limit, if (today < 0) "−" else "", kotlin.math.abs(today))
            },
            style = MaterialTheme.typography.bodyMedium, color = if (over) QuoteDown else MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun OpenRiskCard(risk: com.abhinavxt.newsforge.core.plan.OpenRisk, onSetCapital: () -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp), onClick = onSetCapital, rail = if (risk.warnings.isEmpty()) null else Caution) {
        Eyebrow("If every stop hits")
        Text(
            "−₹%,.0f".format(Locale.US, risk.total) + (risk.capitalPercent?.let { " · %.1f%% of your capital".format(Locale.US, it) } ?: ""),
            style = NumStyle, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp),
        )
        if (risk.sectors.isNotEmpty()) {
            Text(risk.sectors.take(4).joinToString(" · ") { (name, rupees) -> "$name ₹%,.0f".format(Locale.US, rupees) }, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
        }
        risk.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Caution, modifier = Modifier.padding(top = 6.dp)) }
        Text(
            (if (risk.capitalPercent == null) "Tap to set your trading capital and see this as a share of it. " else "") + "A gap past a stop costs more than this.",
            style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** The two things Zerodha cannot know about a trade: why it was taken, and where it is wrong. */
@Composable
private fun PlanDialog(entry: JournalEntry, onDismiss: () -> Unit, onSave: (String, Double?) -> Unit) {
    var setup by rememberSaveable(entry.id) { mutableStateOf(entry.setup) }
    var stop by rememberSaveable(entry.id) { mutableStateOf(if (entry.hasStop) "%.2f".format(Locale.US, entry.stop) else "") }
    val level = stop.toDoubleOrNull()?.takeIf { it > 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${entry.symbol}: setup and stop") },
        text = {
            Column {
                OutlinedTextField(setup, { setup = it }, label = { Text("Setup") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(stop, { stop = it }, label = { Text("Stop you had in mind, ₹") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                Text("With a stop, this trade counts in the by-setup table and gets a result in R.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onSave(setup.trim(), level) }, enabled = stop.isBlank() || level != null) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
