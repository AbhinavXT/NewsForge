package com.abhinavxt.newsforge.ui.links

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.research.CloserMeasure
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.PeerMeasure
import com.abhinavxt.newsforge.core.research.PeerRow
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val MAX_PEERS = 3

data class PeerFiguresState(
    val loading: Boolean = true,
    val company: Fundamentals? = null,
    val ticked: List<String> = emptyList(),
    /** The peers asked about at the last tap of "Look closer". */
    val asked: List<String> = emptyList(),
    val pages: Map<String, Fundamentals> = emptyMap(),
    val failed: Set<String> = emptySet(),
    val reading: Set<String> = emptySet(),
)

/** A saved page answers for this company; a peer's page is read only when the reader asks. */
class PeerFiguresViewModel(
    private val repo: ResearchRepository,
    private val symbol: String,
    scope: CoroutineScope? = null,
) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val mutable = MutableStateFlow(PeerFiguresState())
    val state: StateFlow<PeerFiguresState> = mutable.asStateFlow()

    init { load() }

    fun load() {
        mutable.update { it.copy(loading = true) }
        scope.launch {
            val company = repo.fundamentals(symbol)
            mutable.update { it.copy(loading = false, company = company) }
        }
    }

    fun tick(peer: String) = mutable.update {
        when {
            peer in it.ticked -> it.copy(ticked = it.ticked - peer)
            it.ticked.size < MAX_PEERS -> it.copy(ticked = it.ticked + peer)
            else -> it
        }
    }

    fun lookCloser() {
        mutable.update { it.copy(asked = it.ticked) }
        read(mutable.value.ticked)
    }

    fun retry(peer: String) = read(listOf(peer))

    /** One after another: a failure is that company's alone. */
    private fun read(peers: List<String>) {
        val wanted = peers.filter { it !in mutable.value.pages && it !in mutable.value.reading }
        mutable.update { it.copy(reading = it.reading + wanted, failed = it.failed - wanted.toSet()) }
        scope.launch {
            for (peer in wanted) {
                val page = repo.fundamentals(peer)
                mutable.update {
                    val done = it.copy(reading = it.reading - peer)
                    if (page == null) done.copy(failed = done.failed + peer) else done.copy(pages = done.pages + (peer to page))
                }
            }
        }
    }

    companion object {
        fun factory(repo: ResearchRepository, symbol: String): ViewModelProvider.Factory =
            viewModelFactory { initializer { PeerFiguresViewModel(repo, symbol) } }
    }
}

private val READ_ON = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)

private fun readOn(millis: Long) = READ_ON.format(Instant.ofEpochMilli(millis).atZone(ZoneId.of("Asia/Kolkata")))

/** The "Figures" part of the peers screen: one block a measure, so nothing needs a wide table. */
internal fun LazyListScope.peerFigures(symbol: String, state: PeerFiguresState, model: PeerFiguresViewModel, onOpenSymbol: (String) -> Unit) {
    val company = state.company
    if (company == null) {
        if (state.loading) {
            item(key = "figures-loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp)) }
        } else {
            item(key = "figures-none") {
                Note("Peer figures are not known: Screener.in gave no page for $symbol, and none is saved.")
                TextButton(onClick = model::load, Modifier.padding(horizontal = ScreenGutter)) { Text("Try again") }
            }
        }
        return
    }
    val table = company.peers
    if (table == null || table.peers.isEmpty()) {
        item(key = "figures-none") { Note("Peer figures are not known: the page for $symbol, read ${readOn(company.fetchedAtMillis)}, has no peer table.") }
        return
    }
    val measures = PeerMeasure.entries.filter { it != PeerMeasure.ROCE || !company.isLender }
    item(key = "figures-top") {
        val own = table.company
        val pe = own?.cells?.get(PeerMeasure.PE)
        val median = table.median[PeerMeasure.PE]
        Column(Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp).semantics(mergeDescendants = true) {}) {
            if (median != null) {
                Text(
                    "P/E ${PeerMeasure.PE.text(pe)} against a median of ${PeerMeasure.PE.text(median)}" + (table.medianOf?.let { " for $it companies" } ?: ""),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            Text(
                "Peers, grouping" + (table.group?.let { " (\"$it\")" } ?: "") + " and median are Screener.in's. Page read ${readOn(company.fetchedAtMillis)}. " +
                    "Profit and sales are each company's latest results. Highest first." +
                    if (company.isLender) " ROCE, margin and debt are not shown for a lender." else "",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
    measures.forEach { measure ->
        item(key = "measure-${measure.name}") {
            Block(measure.title) {
                table.company?.let { Figure("${it.name} (this company)", measure.text(it.cells[measure]), bold = true) }
                Figure("Median" + (table.medianOf?.let { " of $it companies" } ?: ""), measure.text(table.median[measure]), bold = true)
                table.peers.sortedByDescending { measure.number(it.cells[measure]) ?: -Double.MAX_VALUE }.forEach { peer ->
                    Figure(peer.label(), measure.text(peer.cells[measure]), onOpen = peer.symbol?.let { s -> { onOpenSymbol(s) } })
                }
            }
        }
    }
    item(key = "closer-pick") {
        Block("Look closer at up to $MAX_PEERS") {
            Text(
                "Reads the ticked companies' own pages for growth, margin, debt and return on equity." +
                    // Said as well as greyed, so the dead boxes are not told by colour alone.
                    if (state.ticked.size == MAX_PEERS) " $MAX_PEERS are ticked, the most: untick one to choose another." else "",
                style = MaterialTheme.typography.bodySmall,
            )
            table.peers.forEach { peer ->
                val s = peer.symbol
                if (s != null) {
                    val on = s in state.ticked
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(on, enabled = on || state.ticked.size < MAX_PEERS, role = Role.Checkbox) { model.tick(s) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(on, onCheckedChange = null, enabled = on || state.ticked.size < MAX_PEERS)
                        Text(peer.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 10.dp))
                    }
                }
            }
            Button(onClick = model::lookCloser, enabled = state.ticked.isNotEmpty() && state.reading.isEmpty()) {
                Text(if (state.ticked.isEmpty()) "Tick a company first" else "Look closer at ${state.ticked.size}")
            }
        }
    }
    if (state.asked.isEmpty()) return
    val names = table.peers.associate { it.symbol to it.name }
    val read = state.asked.mapNotNull { s -> state.pages[s]?.let { (names[s] ?: s) to it } }
    if (state.reading.isNotEmpty()) {
        item(key = "closer-reading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp)) }
    }
    state.asked.filter { it in state.failed }.forEach { s ->
        item(key = "closer-failed-$s") {
            Note("Could not read ${names[s] ?: s}.")
            TextButton(onClick = { model.retry(s) }, Modifier.padding(horizontal = ScreenGutter)) { Text("Try ${names[s] ?: s} again") }
        }
    }
    if (read.isEmpty()) return
    val all = listOf("${table.company?.name ?: symbol} (this company)" to company) + read
    CloserMeasure.entries.filter { !it.hiddenForLender || !company.isLender }.forEach { measure ->
        item(key = "closer-${measure.name}") {
            Block(measure.title) { all.forEach { (name, f) -> Figure(name, measure.text(f)) } }
        }
    }
    item(key = "closer-dates") {
        Note("Growth is worked out from the yearly accounts, so it can differ from the growth figures on a company's page. Screener.in pages read: " + all.joinToString("; ") { (name, f) -> "${name.removeSuffix(" (this company)")} ${readOn(f.fetchedAtMillis)}" } + ".")
    }
}

private fun PeerRow.label() = if (symbol == null) "$name (on BSE only)" else name

@Composable
private fun Block(title: String, content: @Composable () -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 4.dp).semantics { heading() })
        content()
    }
}

/** A name and its figure on one line, the figure moving below when the two do not fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Figure(name: String, value: String, bold: Boolean = false, onOpen: (() -> Unit)? = null) {
    val row = if (onOpen != null) {
        Modifier.heightIn(min = 48.dp).clickable(onClickLabel = "open the stock", role = Role.Button, onClick = onOpen)
    } else {
        Modifier.semantics(mergeDescendants = true) {}
    }
    FlowRow(
        row.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            if (onOpen != null) "$name ›" else name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (bold) FontWeight.Bold else null,
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = if (bold) FontWeight.Bold else null)
    }
}
