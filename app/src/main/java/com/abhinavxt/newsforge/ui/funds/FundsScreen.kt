package com.abhinavxt.newsforge.ui.funds

import com.abhinavxt.newsforge.core.funds.FundFacts
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.funds.EtfQuote
import com.abhinavxt.newsforge.core.funds.FundMatch
import com.abhinavxt.newsforge.core.funds.FundRecord
import com.abhinavxt.newsforge.data.MarketExtrasRepository
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

enum class FundsTab(val label: String) { FUNDS("Mutual funds"), ETFS("ETFs") }

enum class EtfSort(val label: String) { PREMIUM("Premium"), DISCOUNT("Discount"), TRADED("Most traded"), MOVE("Today") }

data class FundsUiState(
    val tab: FundsTab = FundsTab.FUNDS,
    val query: String = "",
    val searching: Boolean = false,
    val matches: List<FundMatch> = emptyList(),
    val selected: FundRecord? = null,
    val loadingFund: Boolean = false,
    /** What [selected] holds; null while it is being read, or when no page was found. */
    val facts: FundFacts? = null,
    val loadingFacts: Boolean = false,
    val etfs: List<EtfQuote> = emptyList(),
    val navDate: String? = null,
    val loadingEtfs: Boolean = false,
    val etfFilter: String = "",
    val etfSort: EtfSort = EtfSort.PREMIUM,
    val error: String? = null,
) {
    val shownEtfs: List<EtfQuote>
        get() {
            val q = etfFilter.trim().lowercase(Locale.US)
            val list = etfs.filter { q.isEmpty() || it.symbol.lowercase(Locale.US).contains(q) || it.underlying.lowercase(Locale.US).contains(q) }
            // A premium on an ETF that barely trades is a stale price, not a mispricing.
            val liquid = { e: EtfQuote -> (e.tradedValue ?: 0.0) >= LIQUID_RUPEES }
            return when (etfSort) {
                EtfSort.PREMIUM -> list.filter(liquid).sortedByDescending { it.premiumPercent ?: Double.NEGATIVE_INFINITY }
                EtfSort.DISCOUNT -> list.filter(liquid).sortedBy { it.premiumPercent ?: Double.POSITIVE_INFINITY }
                EtfSort.TRADED -> list.sortedByDescending { it.tradedValue ?: 0.0 }
                EtfSort.MOVE -> list.filter(liquid).sortedByDescending { it.changePercent ?: Double.NEGATIVE_INFINITY }
            }
        }

    companion object {
        const val LIQUID_RUPEES = 1e7
    }
}

class FundsViewModel(private val extras: MarketExtrasRepository) : ViewModel() {

    private val state = MutableStateFlow(FundsUiState())
    val uiState: StateFlow<FundsUiState> = state.asStateFlow()
    private var searchJob: Job? = null

    fun setTab(tab: FundsTab) {
        state.update { it.copy(tab = tab) }
        if (tab == FundsTab.ETFS && state.value.etfs.isEmpty()) loadEtfs(false)
    }

    fun setQuery(query: String) {
        state.update { it.copy(query = query, error = null) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(350)
            if (query.trim().length < 2) {
                state.update { it.copy(matches = emptyList(), searching = false) }
                return@launch
            }
            state.update { it.copy(searching = true) }
            val found = guard { extras.searchFunds(query) }
            state.update {
                it.copy(searching = false, matches = found.orEmpty().take(40), error = if (found == null) "mfapi.in did not answer." else null)
            }
        }
    }

    fun open(code: Int) {
        viewModelScope.launch {
            state.update { it.copy(loadingFund = true, error = null) }
            val record = guard { extras.fund(code) }
            state.update { it.copy(loadingFund = false, selected = record ?: it.selected, facts = null, loadingFacts = record != null, error = if (record == null) "Could not load that fund." else null) }
            if (record == null) return@launch
            val facts = guard { extras.fundFacts(record) }
            // The reader may have opened another fund meanwhile.
            state.update { if (it.selected?.code == record.code) it.copy(facts = facts, loadingFacts = false) else it }
        }
    }

    fun close() = state.update { it.copy(selected = null) }

    fun setEtfFilter(text: String) = state.update { it.copy(etfFilter = text) }

    fun setEtfSort(sort: EtfSort) = state.update { it.copy(etfSort = sort) }

    fun loadEtfs(force: Boolean = true) {
        viewModelScope.launch {
            state.update { it.copy(loadingEtfs = true) }
            val result = guard { extras.etfs(force) }
            state.update {
                it.copy(
                    loadingEtfs = false,
                    etfs = result?.first ?: it.etfs,
                    navDate = result?.second ?: it.navDate,
                    error = if (result == null) "NSE did not answer." else null,
                )
            }
        }
    }

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        fun factory(extras: MarketExtrasRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { FundsViewModel(extras) } }
    }
}

/** Mutual fund NAVs and returns from AMFI's data, and ETFs against their NAV. */
@Composable
fun FundsScreen(
    state: FundsUiState,
    onSetTab: (FundsTab) -> Unit,
    onQuery: (String) -> Unit,
    onOpenFund: (Int) -> Unit,
    onCloseFund: () -> Unit,
    onEtfFilter: (String) -> Unit,
    onEtfSort: (EtfSort) -> Unit,
    onRefreshEtfs: () -> Unit,
    onOpenSymbol: (String) -> Unit,
    /** Opens a company by the name a fund gives it; false when it is not on the NSE. */
    onOpenCompany: suspend (String) -> Boolean,
    /** Names of the funds kept in Inside your funds. */
    kept: Set<String>,
    onKeep: (FundFacts) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Back closes an open fund first, as the header's arrow does, before leaving the screen.
    androidx.activity.compose.BackHandler(enabled = state.selected != null, onBack = onCloseFund)
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                ScreenHeader(
                    title = state.selected?.let { "Fund" } ?: "Funds & ETFs",
                    subtitle = when {
                        state.selected != null -> state.selected.house
                        state.tab == FundsTab.ETFS -> state.navDate?.let { "Premium is against the NAV of $it" } ?: "Listed ETFs"
                        else -> "NAVs and returns from AMFI, via mfapi.in"
                    },
                    onBack = if (state.selected != null) onCloseFund else onBack,
                )
                if (state.searching || state.loadingFund || state.loadingEtfs) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            state.selected?.let {
                FundDetail(it, state.facts, state.loadingFacts, state.facts?.name in kept, onKeep, onOpenCompany)
                return@Column
            }
            SegmentedControl(
                options = FundsTab.entries.map { it.label },
                selectedIndex = state.tab.ordinal,
                onSelect = { onSetTab(FundsTab.entries[it]) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp),
            )
            state.error?.let {
                Text(it, color = QuoteDown, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = ScreenGutter))
            }
            when (state.tab) {
                FundsTab.FUNDS -> FundSearch(state, onQuery, onOpenFund)
                FundsTab.ETFS -> EtfList(state, onEtfFilter, onEtfSort, onRefreshEtfs, onOpenSymbol)
            }
        }
    }
}

@Composable
private fun FundSearch(state: FundsUiState, onQuery: (String) -> Unit, onOpenFund: (Int) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "q") {
            OutlinedTextField(
                value = state.query,
                onValueChange = onQuery,
                singleLine = true,
                label = { Text("Fund name, e.g. parag parikh flexi") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
            )
        }
        if (state.matches.isEmpty() && state.query.length >= 2 && !state.searching) {
            item(key = "none") {
                Text("No scheme matches.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(ScreenGutter))
            }
        }
        items(state.matches, key = { it.code }) { m ->
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = { onOpenFund(m.code) }) {
                Text(m.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Eyebrow(listOfNotNull(if (m.direct) "Direct" else "Regular", if (m.growth) "Growth" else "IDCW", "#${m.code}").joinToString(" · "))
            }
        }
    }
}

@Composable
private fun FundDetail(f: FundRecord, facts: FundFacts?, loading: Boolean, kept: Boolean, onKeep: (FundFacts) -> Unit, onOpenCompany: suspend (String) -> Boolean) {
    var all by rememberSaveable(f.code) { mutableStateOf(false) }
    var missing by rememberSaveable(f.code) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "name") {
            Column(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                Text(f.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Eyebrow(f.category)
            }
        }
        item(key = "nav") {
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                KeyValue("NAV", "₹%,.4f".format(Locale.US, f.nav))
                KeyValue("As of", f.navDate.toString())
                f.maxDrawdownPercent?.let { KeyValue("Worst fall from a high", "%.1f%%".format(Locale.US, it), valueColor = QuoteDown) }
            }
        }
        if (f.history.size > 2) {
            item(key = "chart") {
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), contentPadding = PaddingValues(12.dp)) {
                    Eyebrow("NAV, ${f.history.first().first.year}–${f.history.last().first.year}")
                    NavChart(f.history.map { it.second })
                }
            }
        }
        when {
            facts != null -> {
                item(key = "hold-title") { SectionTitle("What it holds", count = facts.holdings.size) }
                item(key = "mix") {
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                        facts.asOf?.let { Text("On $it. Funds publish this once a month.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(bottom = 4.dp)) }
                        facts.byKind().forEach { (kind, percent) -> Share(kind, percent) }
                        KeyValue("In its ten biggest", "%.0f%%".format(Locale.US, facts.holdings.take(10).sumOf { it.percent }))
                    }
                }
                item(key = "holdings") {
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                        (if (all) facts.holdings else facts.holdings.take(10)).forEach { h ->
                            val share = h.kind == FundFacts.SHARES
                            Row(
                                Modifier.fillMaxWidth().then(if (share) Modifier.clickable { scope.launch { missing = if (onOpenCompany(h.name)) null else "${h.name} is not on the NSE list." } } else Modifier).padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(h.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(if (share) h.sector ?: h.kind else h.kind, style = MaterialTheme.typography.labelSmall, color = Chalk500)
                                }
                                Text("%.2f%%".format(Locale.US, h.percent), style = NumStyle)
                            }
                        }
                        missing?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = QuoteDown) }
                        if (facts.holdings.size > 10) TextButton(onClick = { all = !all }) { Text(if (all) "Show the ten biggest" else "Show all ${facts.holdings.size}") }
                        TextButton(onClick = { onKeep(facts) }, enabled = !kept && facts.shares.isNotEmpty()) { Text(if (kept) "Added to Inside your funds" else "I own this: add to Inside your funds") }
                    }
                }
                if (facts.shares.isNotEmpty()) {
                    item(key = "sector-title") { SectionTitle("Sectors") }
                    item(key = "sectors") { NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) { facts.bySector().take(10).forEach { (sector, percent) -> Share(sector, percent) } } }
                }
                item(key = "about-title") { SectionTitle("Costs and people") }
                item(key = "about") {
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                        facts.yearlyCost?.let { KeyValue(if (facts.code == f.code) "Yearly cost" else "Yearly cost, direct plan", "%.2f%%".format(Locale.US, it)) }
                        facts.sizeCrore?.let { KeyValue("Fund size", "₹%,.0f cr".format(Locale.US, it)) }
                        facts.turnover?.let { KeyValue("Holdings replaced in a year", "%.0f%%".format(Locale.US, it)) }
                        facts.benchmark?.let { Text("Measured against: $it", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp)) }
                        if (facts.managers.isNotEmpty()) Text("Run by: ${facts.managers.joinToString()}", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
                        facts.exitLoad?.let { Text("Exit fee: $it", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp)) }
                    }
                }
            }
            loading -> item(key = "facts-loading") { Text("Reading what it holds…", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(ScreenGutter)) }
            else -> item(key = "facts-none") { Text("No page with this fund's holdings was found. You can add its portfolio file under Tools, Inside your funds.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(ScreenGutter)) }
        }
        item(key = "ret-title") { SectionTitle("Returns", count = f.returns.size) }
        item(key = "returns") {
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                for (r in f.returns) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(r.label + if (r.annualised) " a year" else "", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Delta(r.percent)
                    }
                }
            }
        }
        item(key = "note") {
            Text(
                "Past returns, after the fund's expenses, before tax and exit loads. Holdings and costs are from the fund's page on groww.in.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp),
            )
        }
    }
}

/** A named part of the fund, with a bar as long as its share. */
@Composable
private fun Share(name: String, percent: Double) = Column(Modifier.padding(vertical = 3.dp)) {
    KeyValue(name, "%.1f%%".format(Locale.US, percent))
    LinearProgressIndicator({ (percent / 100).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(4.dp), drawStopIndicator = {})
}

@Composable
private fun NavChart(values: List<Double>) {
    // Thinned: a decade of daily NAVs is more points than the screen has pixels.
    val step = maxOf(1, values.size / 300)
    val shown = values.filterIndexed { i, _ -> i % step == 0 || i == values.lastIndex }
    val min = shown.min()
    val max = shown.max()
    val range = (max - min).takeIf { it > 0 } ?: 1.0
    val colour = if (shown.last() >= shown.first()) QuoteUp else QuoteDown
    Canvas(Modifier.fillMaxWidth().height(150.dp).padding(top = 8.dp)) {
        val dx = size.width / (shown.size - 1)
        val path = Path().apply {
            shown.forEachIndexed { i, v ->
                val y = ((max - v) / range * size.height).toFloat()
                if (i == 0) moveTo(0f, y) else lineTo(i * dx, y)
            }
        }
        drawPath(path, colour, style = Stroke(width = 2.5f))
        drawLine(colour.copy(alpha = 0.2f), Offset(0f, size.height), Offset(size.width, size.height))
    }
}

@Composable
private fun EtfList(
    state: FundsUiState,
    onFilter: (String) -> Unit,
    onSort: (EtfSort) -> Unit,
    onRefresh: () -> Unit,
    onOpenSymbol: (String) -> Unit,
) {
    val rows = state.shownEtfs
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "filter") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = ScreenGutter)) {
                OutlinedTextField(
                    value = state.etfFilter,
                    onValueChange = onFilter,
                    singleLine = true,
                    label = { Text("Filter: gold, nifty, bank…") },
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRefresh) { Text("Refresh") }
            }
        }
        item(key = "sort") {
            ChipStrip {
                for (s in EtfSort.entries) NfChip(s.label, selected = state.etfSort == s, onClick = { onSort(s) })
            }
        }
        item(key = "note") {
            Text(
                "Premium compares today's price with the last published NAV. Above 1% you are paying more than the holdings are worth; a discount is the reverse. Lists other than Most traded leave out ETFs trading under ₹1 Cr a day.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
            )
        }
        items(rows, key = { it.symbol }) { e ->
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = { onOpenSymbol(e.symbol) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(e.underlying, style = MaterialTheme.typography.labelSmall, color = Chalk500, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("₹%,.2f".format(Locale.US, e.price), style = NumStyle)
                        e.changePercent?.let { Delta(it) }
                    }
                }
                Row(Modifier.padding(top = 4.dp)) {
                    Text(
                        e.nav?.let { "NAV %,.2f".format(Locale.US, it) } ?: "No NAV",
                        style = NumStyle,
                        color = Chalk500,
                        modifier = Modifier.weight(1f),
                    )
                    e.premiumPercent?.let {
                        Text(
                            (if (it >= 0) "premium " else "discount ") + "%.2f%%".format(Locale.US, kotlin.math.abs(it)),
                            style = NumStyle,
                            color = when {
                                it >= 1 -> QuoteDown
                                it <= -1 -> QuoteUp
                                else -> Chalk500
                            },
                        )
                    }
                }
            }
        }
    }
}
