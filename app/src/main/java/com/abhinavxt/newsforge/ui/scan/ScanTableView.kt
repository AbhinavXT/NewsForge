package com.abhinavxt.newsforge.ui.scan

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.core.scan.ScanUnit
import com.abhinavxt.newsforge.core.scan.ScanValue
import com.abhinavxt.newsforge.core.scan.ScanValues
import com.abhinavxt.newsforge.data.ColumnChoices
import com.abhinavxt.newsforge.ui.components.ExcelButton
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.flow.first
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/** What the table keeps between redraws. */
@Stable
class TableUi(val across: ScrollState, val list: LazyListState, group: MutableState<Boolean>) {
    /** The table drawn: a newer one waits while the reader is scrolling. Null until one is worked out. */
    var shown by mutableStateOf<HitTable?>(null)
    var grouped by group
    var choosing by mutableStateOf(false)

    /** Why one cell has no figure. */
    var why by mutableStateOf<String?>(null)

    /** Holds the place by position: the list would otherwise follow its first row to wherever that moved. */
    fun keepPlace() {
        val at = list.firstVisibleItemIndex
        val key = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }?.key
        if ((key as? String)?.startsWith(ROW) == true) list.requestScrollToItem(at, list.firstVisibleItemScrollOffset)
    }
}

private const val ROW = "row:"

@Composable
fun rememberTableUi(choices: ColumnChoices.Choices, latest: HitTable?, state: ScansUiState, list: LazyListState): TableUi {
    val across = rememberScrollState()
    val grouped = rememberSaveable { mutableStateOf(false) }
    val ui = remember(list) { TableUi(across, list, grouped).also { it.shown = latest?.takeIf { t -> t.ruleId == state.selectedId } } }
    LaunchedEffect(latest, state.selectedId) {
        val next = latest?.takeIf { it.ruleId == state.selectedId }
        if (ui.shown?.ruleId == next?.ruleId) snapshotFlow { list.isScrollInProgress || across.isScrollInProgress }.first { !it }
        ui.keepPlace()
        ui.shown = next
    }
    return ui
}

/** The hits as a table, as rows of the page's own list so that hundreds scroll. */
fun LazyListScope.scanTableItems(
    ui: TableUi,
    choices: ColumnChoices.Choices,
    state: ScansUiState,
    onSort: (String, Boolean) -> Unit,
    onOpenSymbol: (String) -> Unit,
) {
    val held = ui.shown
    val table = held?.table
    if (table == null) {
        item(key = "table-wait") { Line(held?.problem ?: "Reading the figures on the phone…") }
        return
    }
    val sorted = table.sorted(choices.sort, choices.ascending)
    val groups = if (ui.grouped) sorted.groups() else null
    val hits = state.selectedHits.associateBy { it.symbol }
    val results = state.results

    item(key = "table-tools") {
        Column(Modifier.padding(horizontal = ScreenGutter)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { ui.choosing = true }) { Text("Columns") }
                NfChip("Group by industry", selected = ui.grouped, onClick = { ui.grouped = !ui.grouped })
                val name = state.selected?.name.orEmpty()
                ExcelButton("scan-" + name.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-'), "Scan") {
                    val ordered = if (groups == null) sorted else sorted.copy(rows = groups.flatMap { it.rows })
                    ordered.export(name, System.currentTimeMillis(), results.sessionMillis, grouped = groups != null)
                }
            }
            val older = table.withOlderPages
            Text(
                "Company figures for ${table.withFigures} of ${table.rows.size}: they come from pages you opened." +
                    if (older > 0) " $older more have a page too old to use: open the stock." else "",
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
    }
    stickyHeader(key = "table-head") {
        Heading(ui, table.columns, choices) { word ->
            ui.keepPlace()
            // Names start from A, figures from the largest.
            onSort(word, if (choices.sort == word) !choices.ascending else word == ScanTable.BY_SYMBOL)
        }
    }
    fun LazyListScope.rows(rows: List<ScanTable.Row>) = items(rows, key = { ROW + it.symbol }) { row ->
        val hit = hits[row.symbol]
        StockRow(ui, table.columns, row, marks(row, hit, results), hit != null && row.symbol in state.followed) { onOpenSymbol(row.symbol) }
    }
    if (groups == null) {
        rows(sorted.rows)
    } else {
        for (group in groups) {
            val industry = group.industry ?: "Industry not known"
            item(key = "group:$industry") {
                val count = group.rows.size
                Column(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter)) {
                    Text(
                        "$industry · $count ${if (count == 1) "stock" else "stocks"}",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp).semantics { heading() },
                    )
                    Median(ui, table.columns, industry, group.medians)
                }
            }
            rows(group.rows)
        }
    }
    // Pushes the headings away once the table has scrolled by.
    stickyHeader(key = "table-end") { Spacer(Modifier.height(1.dp)) }
}

/** What the card of [row] would say beside its price. */
private fun marks(row: ScanTable.Row, hit: ScanHit?, results: ScanResults): String? {
    val session = results.sessionMillis
    val other = hit?.takeIf { !row.priceFromPage && session != null }?.let { ScanResults.date(it.barMillis).takeIf { own -> own != ScanResults.date(session!!) } }
    return listOfNotNull(
        other?.let { "Prices of $it" },
        "Price from the company page".takeIf { row.priceFromPage },
        EventGaps.UNCHECKED.replaceFirstChar(Char::uppercase).takeIf { row.bonusUnchecked || hit?.bonusUnchecked == true },
    ).joinToString(" · ").ifEmpty { null }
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
        Row(Modifier.weight(1f).horizontalScroll(ui.across), verticalAlignment = Alignment.CenterVertically) { cells(figure) }
    }
}

@Composable
private fun Heading(ui: TableUi, columns: List<ScanValue>, choices: ColumnChoices.Choices, onSort: (String) -> Unit) {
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
            for (value in columns) head(value.word, title(value), Modifier.width(width), TextAlign.End)
        }
        HorizontalDivider()
    }
}

@Composable
private fun StockRow(ui: TableUi, columns: List<ScanValue>, row: ScanTable.Row, marks: String?, followed: Boolean, onOpen: () -> Unit) {
    val said = buildString {
        append(row.symbol)
        columns.forEachIndexed { i, value ->
            val cell = row.cells[i]
            append(". ${ScanValues.name(value.operand())} ")
            val number = cell.value
            if (number == null) append("not known, ${reason(cell)}") else append(value.unit.said(figure(value, number)))
            cell.period?.let { append(", $it") }
        }
        marks?.let { append(". $it") }
    }
    Column(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = "Open", onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = said }
            .padding(horizontal = ScreenGutter),
    ) {
        Columns(
            ui,
            first = {
                Text(
                    row.symbol,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (followed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.clearAndSetSemantics { },
                )
            },
        ) { width ->
            columns.forEachIndexed { i, value ->
                val cell = row.cells[i]
                val number = cell.value
                Column(
                    Modifier.width(width).heightIn(min = 48.dp)
                        // Silent, and ahead of the tap so that TalkBack keeps one stop a row: the row's words hold the reason.
                        .clearAndSetSemantics { }
                        // A dash says why on a tap; a figure leaves the tap to the row.
                        .then(if (number != null) Modifier else Modifier.clickable { ui.why = "${row.symbol}, ${ScanValues.name(value.operand())}: ${reason(cell)}." })
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        number?.let { figure(value, it) } ?: "–",
                        style = NumStyle,
                        textAlign = TextAlign.End,
                        color = when {
                            number == null -> Chalk500
                            value.word != "change" || number == 0.0 -> MaterialTheme.colorScheme.onSurface
                            number > 0 -> QuoteUp
                            else -> QuoteDown
                        },
                    )
                    cell.period?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500, textAlign = TextAlign.End) }
                }
            }
        }
        marks?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 4.dp).clearAndSetSemantics { }) }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
    }
}

@Composable
private fun Median(ui: TableUi, columns: List<ScanValue>, industry: String, medians: List<Double?>) {
    val said = "Median of $industry" + columns.indices.joinToString("") { i ->
        ". ${ScanValues.name(columns[i].operand())} " + (medians[i]?.let { columns[i].unit.said(figure(columns[i], it)) } ?: "not shown, fewer than ${ScanTable.MEDIAN_FROM} known")
    }
    Columns(
        ui, Modifier.semantics(mergeDescendants = true) { contentDescription = said },
        first = { Text("Median", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.clearAndSetSemantics { }) },
    ) { width ->
        columns.forEachIndexed { i, value ->
            Text(
                medians[i]?.let { figure(value, it) } ?: "–",
                style = NumStyle,
                color = Chalk500,
                textAlign = TextAlign.End,
                modifier = Modifier.width(width).padding(horizontal = 4.dp).clearAndSetSemantics { },
            )
        }
    }
}

private fun title(value: ScanValue): String = ScanValues.name(value.operand()) + if (value.unit.suffix.isEmpty()) "" else " (${value.unit.suffix})"

private fun reason(cell: ScanTable.Cell): String = if (cell.notForLender) ScanTable.NOT_FOR_LENDER else cell.why ?: "not known"

/** The unit is in the heading. Whole numbers and crores lose the decimals. */
internal fun figure(value: ScanValue, number: Double): String {
    val whole = value.unit == ScanUnit.CRORE && abs(number) >= 100 || value.unit == ScanUnit.DAYS && number == floor(number) ||
        abs(number) >= 1000 && number == floor(number)
    val sign = if (value.word == "change" && number > 0) "+" else ""
    return sign + String.format(Locale.US, if (whole) "%,.0f" else "%,.2f", number)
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
