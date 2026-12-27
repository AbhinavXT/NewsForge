package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanInput
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.core.scan.ScanValue
import com.abhinavxt.newsforge.core.scan.ScanValues
import com.abhinavxt.newsforge.data.ColumnChoices
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfBottomSheet
import com.abhinavxt.newsforge.ui.components.PanelShape
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.scan.figure
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the strip shows until the reader chooses, and what choosing starts from. */
private val USUAL = listOf("mcap", "pe", "roe", "roce")

/** A rank or a middle among other stocks says nothing of one stock alone. */
private val choosable = ScanValues.all.filter { it.word !in ScanTable.NEEDS_ALL_SCANNED }

internal data class OwnFigure(val label: String, val value: String, val note: String? = null)

/** The Overview has the strip only for a reader who chose figures and a stock whose page is on the phone. */
internal fun onOverview(figures: List<String>?, research: ResearchRepository, symbol: String): Boolean =
    figures != null && research.hasPage(symbol)

/**
 * The figures [words] of one stock, from what the phone holds; nothing is asked of any server. A saved page of
 * any age is read, and the figure names its date. [bars] are the daily bars held, or none.
 */
internal suspend fun ownFigures(
    symbol: String,
    words: List<String>,
    bars: List<Candle>,
    facts: FactsRepository,
    research: ResearchRepository,
    events: PriceEvents?,
): List<OwnFigure> = withContext(Dispatchers.IO) {
    val columns = ScanTable.columns(words).filter { it.word !in ScanTable.NEEDS_ALL_SCANNED }
    val rules = listOf(ScanTable.rule(columns))
    val page = research.cachedFundamentals(symbol, Long.MAX_VALUE)
    val paged = bars.isEmpty() && page?.price != null
    val own = bars.ifEmpty { page?.price?.let { listOf(Candle(page.fetchedAtMillis, it, it, it, it, 0.0)) }.orEmpty() }
    val held = if (own.isEmpty()) emptyMap() else mapOf(symbol to own)
    val gaps = held.mapValues { (s, candles) -> EventGaps.of(s, candles, events?.let { it::between }) }
    val sources = facts.sources(rules, awaitFiles = false, heldOnly = true)
    val known = facts.of(rules, held, gaps, sources, pageMaxAge = Long.MAX_VALUE)
    val input = own.takeIf { it.isNotEmpty() }?.let { ScanInput(it, known[symbol].orEmpty(), gaps[symbol]?.known?.keys.orEmpty()) }
    val row = ScanTable.row(symbol, columns, input, page, paged, gaps[symbol]?.doubtful.orEmpty(), sources.closes.isNotEmpty())
    columns.zip(row.cells) { column, cell ->
        val priced = column.operand() is Formula.Operand.Of
        val value = cell.value
        when {
            cell.notForLender -> OwnFigure(name(column), ScanTable.NOT_FOR_LENDER)
            value == null -> OwnFigure(name(column), "not known", cell.why)
            else -> OwnFigure(
                name(column),
                column.unit.said(figure(column, value)),
                // A price figure has no period of its own, and the bars held may be old.
                listOfNotNull(
                    cell.period ?: if (!priced) null else if (paged) "company page of ${day(own.last())}" else "prices of ${day(own.last())}",
                    EventGaps.UNCHECKED.takeIf { row.bonusUnchecked && priced },
                ).joinToString(" · ").ifEmpty { null },
            )
        }
    }
}

private fun name(value: ScanValue) = ScanValues.name(value.operand())

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).withZone(MarketClock.ZONE)

private fun day(bar: Candle) = DAY.format(Instant.ofEpochMilli(bar.openTimeMillis))

/**
 * The figures at the top of a stock, one choice for all stocks. [usual] is what the Company tab shows without
 * a choice; null is the Overview, which shows nothing until there is one. See [onOverview].
 */
@Composable
internal fun OwnFigures(symbol: String, usual: List<Stat>? = null, modifier: Modifier = Modifier) {
    val app = (LocalContext.current.applicationContext as NewsForgeApp).container
    val chosen = app.columnChoices.choices.collectAsState().value.figures
    val changes by remember(app) { app.factsRepository.changes }.collectAsState(0)
    var picking by rememberSaveable { mutableStateOf(false) }
    // Read in composition, a look for one file: an item that grows afterwards would be left above the list's first line.
    if (usual == null && !remember(symbol, chosen, changes) { onOverview(chosen, app.researchRepository, symbol) }) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Eyebrow("Figures", Modifier.weight(1f).semantics { heading() })
            TextButton({ picking = true }, Modifier.semantics { contentDescription = "Choose figures" }) { Text("✎ Choose") }
        }
        if (chosen == null) {
            StatStrip(usual.orEmpty())
        } else {
            val figures by produceState(emptyList<OwnFigure>(), symbol, chosen, changes) {
                try {
                    app.candleRepository.dailySeries(listOf(symbol)).collect { bars ->
                        value = ownFigures(symbol, chosen, bars[symbol].orEmpty(), app.factsRepository, app.researchRepository, app.priceEventRepository.held())
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    value = chosen.mapNotNull(ScanValues::of).map { OwnFigure(name(it), "not known", "could not be worked out") }
                }
            }
            Grid(figures)
        }
    }
    if (picking) FigureSheet(app.columnChoices, chosen) { picking = false }
}

@Composable
private fun Grid(figures: List<OwnFigure>) {
    val perRow = if (LocalDensity.current.fontScale > 1.3f) 1 else 2
    figures.chunked(perRow).forEach { row ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { figure ->
                Column(
                    Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                        .clip(PanelShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, Hairline, PanelShape)
                        .semantics(mergeDescendants = true) {}
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(figure.label, style = MaterialTheme.typography.labelMedium, color = Chalk500)
                    Text(figure.value, style = NumStyle.copy(fontSize = MaterialTheme.typography.titleMedium.fontSize), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    figure.note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500) }
                }
            }
            if (row.size < perRow) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun FigureSheet(store: ColumnChoices, figures: List<String>?, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    val chosen = figures ?: USUAL
    val full = chosen.size >= ColumnChoices.MAX
    val found = ScanValues.search(query).map { it.value }.distinct().filter { it in choosable }
    fun set(words: List<String>?) {
        failed = !store.setFigures(words)
    }
    fun move(at: Int, by: Int) = set(chosen.toMutableList().apply { add(at + by, removeAt(at)) })
    NfBottomSheet(onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter)) {
            item {
                Text("Figures", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(
                    "The same for every stock. ${chosen.size} of ${ColumnChoices.MAX} chosen." +
                        (if (full) " Remove one to add another." else "") + " Removing all brings back the usual four.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (full) MaterialTheme.colorScheme.primary else Chalk500,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                if (failed) Text("Could not be saved.", color = MaterialTheme.colorScheme.error)
                if (figures != null) TextButton({ set(null) }) { Text("Back to the usual four") }
            }
            items(chosen.size, key = { "chosen:${chosen[it]}" }) { at ->
                val name = ScanValues.of(chosen[at])?.let(::name) ?: chosen[at]
                Column(Modifier.fillMaxWidth()) {
                    Text("${at + 1}. $name", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        @Composable
                        fun act(label: String, said: String, enabled: Boolean, run: () -> Unit) =
                            TextButton(run, enabled = enabled, modifier = Modifier.semantics { contentDescription = said }) { Text(label) }
                        act("▲ Earlier", "Move $name earlier", at > 0) { move(at, -1) }
                        act("▼ Later", "Move $name later", at < chosen.lastIndex) { move(at, 1) }
                        act("Remove", "Remove $name", true) { set(chosen - chosen[at]) }
                    }
                }
            }
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp), label = { Text("Search values") }, singleLine = true)
            }
            fun values(list: List<ScanValue>) = items(list, key = { it.word }) { value ->
                val on = value.word in chosen
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(on, enabled = on || !full, role = Role.Checkbox) { set(if (it) chosen + value.word else chosen - value.word) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(on, onCheckedChange = null, enabled = on || !full)
                    Text(value.label, style = MaterialTheme.typography.bodyMedium, color = if (on || !full) MaterialTheme.colorScheme.onSurface else Chalk500, modifier = Modifier.padding(start = 8.dp))
                }
            }
            if (query.isBlank()) {
                for ((group, list) in found.groupBy { it.group }) {
                    item(key = "group:${group.name}") {
                        Text(group.title, style = MaterialTheme.typography.labelLarge, color = Chalk500, modifier = Modifier.padding(top = 10.dp).semantics { heading() })
                    }
                    values(list)
                }
            } else {
                values(found)
                if (found.isEmpty()) item { Text("No value matches.", color = Chalk500) }
            }
        }
    }
}
