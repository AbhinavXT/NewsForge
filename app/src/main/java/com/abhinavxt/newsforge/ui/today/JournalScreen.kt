package com.abhinavxt.newsforge.ui.today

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
import com.abhinavxt.newsforge.core.plan.Mistake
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
    onClose: (Long, Double) -> Unit,
    onDelete: (Long) -> Unit,
    onSetQuantity: (Long, Int) -> Unit = { _, _ -> },
    onSetMistakes: (Long, Set<Mistake>) -> Unit = { _, _ -> },
    onOpenSymbol: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var closing by rememberSaveable { mutableStateOf<Long?>(null) }
    var reviewing by rememberSaveable { mutableStateOf<Long?>(null) }
    var resizing by rememberSaveable { mutableStateOf<Long?>(null) }
    val open = entries.filter { it.open }.sortedByDescending { it.openedAtMillis }
    val closed = entries.filter { !it.open }.sortedByDescending { it.closedAtMillis ?: 0L }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "Journal",
                subtitle = "${open.size} open · ${closed.size} closed",
                onBack = onBack,
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (report != null) journalReportItems(report, comparisons)
            item(key = "stats-title") { SectionTitle("By setup", count = stats.size) }
            if (stats.isEmpty()) {
                item(key = "stats-empty") {
                    Text(
                        "Log trades from a stock's planner and close them here. After a few, this says which setups pay you.",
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
                    TextButton(onClick = { resizing = entry.id }) { Text("Shares") }
                    TextButton(onClick = { onDelete(entry.id) }) { Text("Delete") }
                }
            }

            item(key = "closed-title") { SectionTitle("Closed", count = closed.size) }
            items(closed.take(100), key = { "closed-${it.id}" }) { entry ->
                TradeCard(entry, null, onOpenSymbol) {
                    TextButton(onClick = { reviewing = entry.id }) { Text("Review") }
                    TextButton(onClick = { onDelete(entry.id) }) { Text("Delete") }
                }
            }
        }
    }

    entries.firstOrNull { it.id == reviewing }?.let { entry ->
        AlertDialog(
            onDismissRequest = { reviewing = null },
            title = { Text("What did ${entry.symbol} teach you?") },
            text = { Column { MistakeChips(entry.mistakes) { onSetMistakes(entry.id, it) } } },
            confirmButton = { TextButton(onClick = { reviewing = null }) { Text("Done") } },
        )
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
private fun TradeCard(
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
                append("Entry %,.2f · stop %,.2f".format(Locale.US, entry.entry, entry.stop))
                entry.exit?.let { append(" · exit %,.2f".format(Locale.US, it)) }
                entry.profitRupees?.let { append(" · ₹%,+.0f".format(Locale.US, it)) }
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
