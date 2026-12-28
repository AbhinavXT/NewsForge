package com.abhinavxt.newsforge.ui.scan

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.data.ColumnChoices
import com.abhinavxt.newsforge.ui.components.ExcelButton
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.flow.first

/** What the table keeps between redraws. */
@Stable
class TableUi(val across: ScrollState, val list: LazyListState, choosing: MutableState<Boolean>, why: MutableState<String?>) {
    /** The table drawn: a newer one waits while the reader is scrolling. Null until one is worked out. */
    var shown by mutableStateOf<HitTable?>(null)
    var choosing by choosing

    /** Why one cell has no figure. */
    var why by why

    /** Holds the place by position: the list would otherwise follow its first row to wherever that moved. */
    fun keepPlace() {
        val at = list.firstVisibleItemIndex
        val key = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }?.key
        if ((key as? String)?.startsWith(TableView.ROW) == true) list.requestScrollToItem(at, list.firstVisibleItemScrollOffset)
    }
}

@Composable
fun rememberTableUi(latest: HitTable?, state: ScansUiState, list: LazyListState): TableUi {
    val across = rememberScrollState()
    val choosing = rememberSaveable { mutableStateOf(false) }
    val why = rememberSaveable { mutableStateOf<String?>(null) }
    val key = TableKey.of(state.selected, state.list, state.namedId)
    val ui = remember(list) { TableUi(across, list, choosing, why).also { it.shown = latest?.takeIf { t -> t.key == key } } }
    LaunchedEffect(latest, key) {
        val next = latest?.takeIf { it.key == key }
        if (ui.shown?.key == next?.key) snapshotFlow { list.isScrollInProgress || across.isScrollInProgress }.first { !it }
        ui.keepPlace()
        ui.shown = next
    }
    return ui
}

/** The hits as a table, as rows of the page's own list so that hundreds scroll. */
fun LazyListScope.scanTableItems(
    ui: TableUi,
    choices: ColumnChoices.Choices,
    grouped: Boolean,
    state: ScansUiState,
    onGroup: (Boolean) -> Unit,
    onSort: (String?, Boolean) -> Unit,
    onOpenSymbol: (String) -> Unit,
) {
    // Checked here too: rows of another list or of conditions since changed go at once.
    val held = ui.shown?.takeIf { it.key == TableKey.of(state.selected, state.list, state.namedId) }
    val view = held?.view
    if (view == null) {
        item(key = "table-wait") { Line(held?.problem ?: "Reading the figures on the phone…") }
        return
    }

    item(key = "table-tools") {
        Column(Modifier.padding(horizontal = ScreenGutter)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { ui.choosing = true }) { Text("Columns") }
                NfChip("Group by industry", selected = grouped, onClick = { onGroup(!grouped) })
                if (choices.sort == ScanTable.BY_SYMBOL || view.columns.any { it.word == choices.sort }) {
                    TextButton(onClick = { onSort(null, false) }) { Text("Scan's order") }
                }
                val name = state.selected?.name.orEmpty()
                ExcelButton("scan-" + name.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-'), "Scan") {
                    view.sorted.export(name, System.currentTimeMillis(), state.results.sessionMillis, grouped = view.grouped)
                }
            }
            val older = view.withOlderPages
            val about = "Company figures for ${view.withFigures} of ${view.sorted.rows.size}: they come from pages you opened." +
                if (older > 0) " $older more have a page too old to use: open the stock." else ""
            Text(
                about + if (view.anyUnknown) " Press and hold a dash to see why." else "",
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                // Each row already says why a figure is not known, and a screen reader has no dash to hold.
                modifier = Modifier.padding(vertical = 4.dp).semantics { contentDescription = about },
            )
        }
    }
    stickyHeader(key = "table-head") {
        Heading(ui, view.columns, choices) { word ->
            // Names start from A, figures from the largest.
            onSort(word, if (choices.sort == word) !choices.ascending else word == ScanTable.BY_SYMBOL)
        }
    }
    items(view.items, key = { it.key }, contentType = { it is TableView.Item.Stock }) { item ->
        when (item) {
            is TableView.Item.Stock -> StockRow(ui, view.columns, item) { onOpenSymbol(item.symbol) }
            is TableView.Item.Industry -> Column(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter)) {
                Text(
                    item.label,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp, bottom = 2.dp).semantics { heading() },
                )
                Median(ui, item)
            }
        }
    }
    // Pushes the headings away once the table has scrolled by.
    stickyHeader(key = "table-end") { Spacer(Modifier.height(1.dp)) }
}

/** The stock's column and one figure's, wider with larger text. */
@Composable
private fun widths(): Pair<Dp, Dp> {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val screen = LocalConfiguration.current.screenWidthDp.dp
    return minOf(112.dp * scale, screen * 0.4f) to 92.dp * minOf(scale, 1.6f)
}

/** One line: [first] stays, the rest scrolls with every other line. Each child is silent; the line is read as one. */
@Composable
private fun Columns(ui: TableUi, modifier: Modifier = Modifier, first: @Composable () -> Unit, cells: @Composable (Dp) -> Unit) {
    val (stock, figure) = widths()
    Row(modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        // A drag over the name scrolls too; left alone it would end as a tap and open the stock.
        Box(Modifier.width(stock).scrollable(ui.across, Orientation.Horizontal, reverseDirection = true).padding(end = 6.dp)) { first() }
        // No stretch at the ends: it would pull one line out of step with the rest.
        CompositionLocalProvider(LocalOverscrollFactory provides null) {
            Row(Modifier.weight(1f).horizontalScroll(ui.across), verticalAlignment = Alignment.CenterVertically) { cells(figure) }
        }
    }
}

@Composable
private fun Heading(ui: TableUi, columns: List<TableView.Column>, choices: ColumnChoices.Choices, onSort: (String) -> Unit) {
    @Composable
    fun head(word: String, title: String, modifier: Modifier, align: TextAlign) {
        val sorted = choices.sort == word
        val said = title + if (!sorted) "" else if (choices.ascending) ", sorted, smallest first" else ", sorted, largest first"
        Box(
            modifier.heightIn(min = 48.dp)
                .clickable(onClickLabel = "Sort") { onSort(word) }
                .semantics(mergeDescendants = true) { heading(); contentDescription = said },
            contentAlignment = if (align == TextAlign.End) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Text(
                (if (!sorted) "" else if (choices.ascending) "▲ " else "▼ ") + title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (sorted) FontWeight.Bold else FontWeight.Normal,
                textAlign = align,
                modifier = Modifier.padding(horizontal = 4.dp).clearAndSetSemantics { },
            )
        }
    }
    Column(Modifier.background(MaterialTheme.colorScheme.background).padding(horizontal = ScreenGutter)) {
        Columns(ui, first = { head(ScanTable.BY_SYMBOL, "Stock", Modifier.fillMaxWidth(), TextAlign.Start) }) { width ->
            for (column in columns) head(column.word, column.title, Modifier.width(width), TextAlign.End)
        }
        HorizontalDivider()
    }
}

@Composable
private fun StockRow(ui: TableUi, columns: List<TableView.Column>, row: TableView.Item.Stock, onOpen: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = "Open", onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = row.said }
            .padding(horizontal = ScreenGutter),
    ) {
        Columns(
            ui,
            first = {
                Text(
                    // The star marks a followed stock for those who cannot tell the colour.
                    if (row.followed) "★ ${row.symbol}" else row.symbol,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (row.followed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.clearAndSetSemantics { },
                )
            },
        ) { width ->
            row.cells.forEachIndexed { i, cell ->
                Column(
                    Modifier.width(width).heightIn(min = 48.dp)
                        // Silent, and ahead of the press so that TalkBack keeps one stop a row: the row's words hold the reason.
                        .clearAndSetSemantics { }
                        // A tap opens the stock as anywhere on the row; a dash held says why.
                        .then(
                            cell.why?.let { why -> Modifier.combinedClickable(onClick = onOpen, onLongClick = { ui.why = "${row.symbol}, ${columns[i].name}: $why." }) }
                                ?: Modifier,
                        )
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        cell.text,
                        style = NumStyle,
                        textAlign = TextAlign.End,
                        color = when (cell.tone) {
                            TableView.Tone.UNKNOWN -> Chalk500
                            TableView.Tone.PLAIN -> MaterialTheme.colorScheme.onSurface
                            TableView.Tone.UP -> QuoteUp
                            TableView.Tone.DOWN -> QuoteDown
                        },
                    )
                    cell.period?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500, textAlign = TextAlign.End) }
                }
            }
        }
        row.marks?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 4.dp).clearAndSetSemantics { }) }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
    }
}

@Composable
private fun Median(ui: TableUi, group: TableView.Item.Industry) {
    Columns(
        ui, Modifier.semantics(mergeDescendants = true) { contentDescription = group.said },
        first = { Text("Median", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.clearAndSetSemantics { }) },
    ) { width ->
        for (median in group.medians) {
            Text(
                median,
                style = NumStyle,
                color = Chalk500,
                textAlign = TextAlign.End,
                modifier = Modifier.width(width).padding(horizontal = 4.dp).clearAndSetSemantics { },
            )
        }
    }
}

@Composable
private fun Line(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp))
}

/** The column picker and the reason behind a dash. */
@Composable
fun TableDialogs(ui: TableUi, choices: ColumnChoices.Choices, onSetColumns: (List<String>) -> Unit) {
    if (ui.choosing) ColumnSheet(choices.columns, onSetColumns) { ui.choosing = false }
    ui.why?.let {
        AlertDialog(onDismissRequest = { ui.why = null }, text = { Text(it) }, confirmButton = { TextButton(onClick = { ui.why = null }) { Text("OK") } })
    }
}
