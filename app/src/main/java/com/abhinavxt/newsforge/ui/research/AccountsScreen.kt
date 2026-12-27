package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.AccountKind
import com.abhinavxt.newsforge.core.research.AccountTable
import com.abhinavxt.newsforge.core.research.SavedAccounts
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.ExcelButton
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val READ_ON = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)

/** Every quarter and year the company's saved Screener.in page holds. Asks the network nothing. */
@Composable
fun AccountsScreen(research: ResearchRepository, symbol: String, onBack: () -> Unit, onCompany: () -> Unit) {
    val loaded by produceState<Result<SavedAccounts?>?>(null, symbol) {
        value = Result.success(withContext(Dispatchers.IO) { research.savedAccounts(symbol) })
    }
    var picked by rememberSaveable { mutableStateOf(AccountKind.QUARTERS) }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "All accounts", subtitle = symbol, onBack = onBack) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            val page = loaded?.getOrNull()
            val table = page?.tables?.firstOrNull { it.kind == picked } ?: page?.tables?.firstOrNull()
            if (page == null || table == null) {
                val why = when {
                    loaded == null -> "Reading the saved page…"
                    page == null -> "The page for $symbol is not saved on this phone. The Company tab reads it."
                    else -> "The page has no accounts tables."
                }
                Text(why, style = MaterialTheme.typography.bodyMedium, color = Chalk500, modifier = Modifier.padding(ScreenGutter))
                if (loaded != null && page == null) {
                    TextButton(onCompany, Modifier.padding(horizontal = ScreenGutter).heightIn(min = 48.dp)) { Text("Go to the Company tab") }
                }
                return@Column
            }
            ChipStrip {
                page.tables.forEach {
                    val selected = it === table
                    NfChip(it.label, selected, { picked = it.kind }, Modifier.minimumInteractiveComponentSize().semantics { this.selected = selected })
                }
            }
            // A table switched to starts at its newest column.
            key(table.kind) { Figures(symbol, table, page.readAtMillis) }
        }
    }
}

@Composable
private fun Figures(symbol: String, table: AccountTable, readAtMillis: Long) {
    val units = if (table.kind == AccountKind.RATIOS) "Days and per cent" else "Rs crore"
    val about = "$units, ${table.basis ?: "consolidated or standalone not stated"}, page read on " +
        READ_ON.format(Instant.ofEpochMilli(readAtMillis).atZone(MarketClock.ZONE))
    val scale = LocalDensity.current.fontScale
    val stacked = scale > 1.3f
    val sideways = rememberScrollState()
    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "about") {
            Column(Modifier.padding(horizontal = ScreenGutter)) {
                Text(table.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text("$about. From Screener.in.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
                ExcelButton("$symbol-${table.kind.section}", table.label) { table.sheet("$symbol ${table.label}. $about") }
            }
        }
        stickyHeader(key = "periods") {
            // Each row says its own periods, so the headings are not a stop of their own.
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).clearAndSetSemantics {}) {
                Line(null, table.periods.map { it.label to it.note }, stacked, scale, sideways)
                HorizontalDivider()
            }
        }
        items(table.rows) { row ->
            val spoken = row.label + ". " + table.periods.indices.joinToString("; ") { "${table.periods[it].full}: ${row.cells[it] ?: "not known"}" }
            Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken }) {
                Line(row.label, row.cells.map { (it ?: "—") to null }, stacked, scale, sideways)
                HorizontalDivider()
            }
        }
    }
}

/** The label, which stays put, and one cell a period, which scroll together with every other line. */
@Composable
private fun Line(label: String?, cells: List<Pair<String, String?>>, stacked: Boolean, scale: Float, sideways: ScrollState) {
    val name: @Composable (Modifier) -> Unit = { Text(label.orEmpty(), style = MaterialTheme.typography.bodyMedium, modifier = it) }
    val figures: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier.horizontalScroll(sideways)) {
            cells.forEach { (text, note) ->
                Column(Modifier.width(88.dp * scale.coerceAtLeast(1f)).padding(start = 8.dp), horizontalAlignment = Alignment.End) {
                    Text(text, style = NumStyle, maxLines = 1)
                    note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500, textAlign = TextAlign.End) }
                }
            }
        }
    }
    val padding = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp)
    if (stacked) {
        Column(padding) {
            if (label != null) name(Modifier)
            figures(Modifier)
        }
    } else {
        Row(padding, verticalAlignment = Alignment.CenterVertically) {
            name(Modifier.width(128.dp))
            figures(Modifier.weight(1f))
        }
    }
}
