package com.abhinavxt.newsforge.ui.research

import com.abhinavxt.newsforge.core.research.ResearchNotes
import com.abhinavxt.newsforge.NewsForgeApp
import androidx.compose.ui.platform.LocalContext
import com.abhinavxt.newsforge.ui.components.AlertHealthLine
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import com.abhinavxt.newsforge.ui.components.UndoHost
import com.abhinavxt.newsforge.ui.components.rememberUndo
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.desk.Notables
import com.abhinavxt.newsforge.core.research.ReadBudget
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.quote.SnapshotFreshness
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.research.BuyStrength
import com.abhinavxt.newsforge.core.research.BuyStrengthScorer
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.research.HoldingView
import com.abhinavxt.newsforge.core.research.Holdings
import com.abhinavxt.newsforge.core.research.Horizon
import com.abhinavxt.newsforge.core.research.PortfolioHealth
import com.abhinavxt.newsforge.core.research.PriceView
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.data.AlertPreferences
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.HoldingsRepository
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.StrengthRepository
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScoreBar
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.SymbolField
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale

data class HoldingsUiState(
    val horizon: Horizon = Horizon.SWING,
    val running: Boolean = false,
    val views: List<HoldingView> = emptyList(),
    val health: PortfolioHealth? = null,
    val alerts: Boolean = true,
)

/**
 * Your holdings, each with today's buy strength: typed in here, plus whatever the broker account's
 * position snapshot says you hold. The weakest come first, since they are the ones to act on.
 */
class HoldingsViewModel(
    private val holdings: HoldingsRepository,
    private val research: ResearchRepository,
    private val market: MarketDataRepository,
    private val candles: CandleRepository,
    private val quotes: QuoteRepository,
    private val news: NewsRepository,
    private val strengths: StrengthRepository,
    private val alertPrefs: AlertPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val state = MutableStateFlow(HoldingsUiState(alerts = alertPrefs.strengthAlerts))
    val uiState: StateFlow<HoldingsUiState> = state.asStateFlow()
    private var job: Job? = null
    private val watching = MutableStateFlow(0)

    private var refreshedAt = 0L

    /** The slow reading runs only while a Portfolio screen is up; coming back to old scores starts over. */
    fun shown() {
        if (watching.value == 0 && refreshedAt > 0 && SnapshotFreshness.listOutOfDate(refreshedAt, clock())) refresh()
        watching.update { it + 1 }
    }

    fun hidden() = watching.update { it - 1 }

    init {
        viewModelScope.launch { holdings.holdings.collect { refresh() } }
    }

    fun setHorizon(h: Horizon) {
        if (h == state.value.horizon) return
        state.update { it.copy(horizon = h) }
        refresh()
    }

    fun setAlerts(on: Boolean) {
        alertPrefs.strengthAlerts = on
        state.update { it.copy(alerts = on) }
    }

    fun save(h: Holding) = holdings.upsert(h)

    /** Returns what was typed in for [symbol], or null when there was nothing to remove. */
    fun remove(symbol: String): Holding? =
        holdings.holdings.value.firstOrNull { it.symbol.equals(symbol, ignoreCase = true) }?.also { holdings.remove(symbol) }

    fun refresh() {
        job?.cancel()
        refreshedAt = clock()
        job = viewModelScope.launch {
            val typed = holdings.holdings.value
            val desk = guard { news.watchlistView().first() }?.desk.orEmpty()
                .filterValues { it == WatchTier.HOLDING || it == WatchTier.LEVERAGED }.keys
            val all = typed + desk.filter { d -> typed.none { it.symbol == d } }.map { Holding(it) }
            if (all.isEmpty()) {
                state.update { it.copy(running = false, views = emptyList(), health = null) }
                return@launch
            }
            state.update { it.copy(running = true) }
            val horizon = state.value.horizon
            val gate = Semaphore(PARALLEL)
            val open = MarketClock.phase(clock()) == MarketPhase.OPEN
            val started = clock()
            val views = coroutineScope {
                all.map { h -> async { gate.withPermit { view(h, h.symbol in desk, horizon, open, started) } } }.awaitAll()
            }.toMutableList()
            show(views)
            record(views, horizon)
            // Then what the quick scores lacked, one stock at a time: NSE refuses bursts.
            val budget = ReadBudget(Notables.HOLDING_READS)
            watching.map { it > 0 }.distinctUntilChanged().collectLatest { shown ->
                if (!shown) return@collectLatest
                guard { strengths.warm() }
                for (i in views.indices) {
                    val v = views[i]
                    val read = budget.open && v.strength?.complete != true && strengths.readDue(v.symbol)
                    if (read && budget.used > 0) delay(READ_GAP_MS)
                    views[i] = view(all[i], v.fromDesk, horizon, open, started, quick = false, read = read)
                    if (read) budget.spent(answered = strengths.hasInsiders(v.symbol))
                    show(views)
                }
                record(views, horizon)
            }
        }
    }

    private fun show(views: List<HoldingView>) {
        val sorted = views.sortedWith(compareBy<HoldingView>({ it.strength == null }, { it.strength?.score ?: 0 }))
        state.update { it.copy(running = false, views = sorted, health = Holdings.health(sorted)) }
    }

    private suspend fun record(views: List<HoldingView>, horizon: Horizon) {
        if (horizon != Horizon.SWING) return
        guard { strengths.record(views.mapNotNull { v -> v.strength?.let { it to v.last } }) }
    }

    /**
     * @param quick the first scoring, which asks only for a live quote.
     * @param read also fetch what the phone does not hold, as the stock's own page does.
     */
    private suspend fun view(
        h: Holding, fromDesk: Boolean, horizon: Horizon, open: Boolean, started: Long,
        quick: Boolean = true, read: Boolean = false,
    ): HoldingView {
        val symbol = h.symbol
        val bars = guard { candles.dailyBars(symbol) }.orEmpty()
        val held = quotes.quotes().value[symbol]
        // A kept quote gone stale is asked for again; were it to fail, the polled quote stands in.
        val kept = market.snapshots().value[symbol]
        // One read for this refresh stays good while the slow reading goes on.
        val snapshot = kept?.takeIf { it.fetchedAtMillis >= started || SnapshotFreshness.usable(it.fetchedAtMillis, clock()) }
            ?: if (read && !market.hasNoQuote(symbol) || quick && (kept != null || open || held == null)) guard { market.symbolQuote(symbol) } else null
        val (quote, technicals, hits) = PriceView.of(symbol, bars, snapshot, held, snapshot?.let { guard { candles.averageDailyVolume(symbol) } }, clock())
        val fundamentals = if (read) guard { research.fundamentals(symbol) } else research.cachedFundamentals(symbol)
        val deep = read && !strengths.hasInsiders(symbol)
        val strength: BuyStrength? = guard { strengths.inputs(symbol, bars, technicals, snapshot, quote, fundamentals, hits, deep) }
            ?.let { BuyStrengthScorer.score(it, horizon) }
        if (read) strengths.markRead(symbol)
        return HoldingView(h, snapshot?.ltp ?: quote?.ltp ?: technicals?.last, quote?.changePercent, strength, fromDesk)
    }

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val PARALLEL = 3
        private const val READ_GAP_MS = 1_000L

        fun factory(
            holdings: HoldingsRepository,
            research: ResearchRepository,
            market: MarketDataRepository,
            candles: CandleRepository,
            quotes: QuoteRepository,
            news: NewsRepository,
            strengths: StrengthRepository,
            alertPrefs: AlertPreferences,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { HoldingsViewModel(holdings, research, market, candles, quotes, news, strengths, alertPrefs) }
        }
    }
}

@Composable
fun HoldingsScreen(
    state: HoldingsUiState,
    vm: HoldingsViewModel,
    onOpenSymbol: (String) -> Unit,
    /** Null on the Portfolio tab, where this is the root. */
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    links: (@Composable RowScope.() -> Unit)? = null,
) {
    var editing by remember { mutableStateOf<Holding?>(null) }
    var removing by remember { mutableStateOf<Holding?>(null) }
    var keepFailed by remember { mutableStateOf(false) }
    val app = (LocalContext.current.applicationContext as NewsForgeApp).container
    val notes = app.researchNoteRepository
    val undo = rememberUndo()
    LifecycleStartEffect(vm) {
        vm.shown()
        onStopOrDispose { vm.hidden() }
    }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { UndoHost(undo) },
        topBar = {
            ScreenHeader(
                title = if (onBack == null) "Portfolio" else "Holdings",
                subtitle = "${state.views.size} position${if (state.views.size == 1) "" else "s"} · buy strength for each",
                onBack = onBack,
                actions = {
                    IconCircleButton(R.drawable.ic_refresh, "Score again", vm::refresh)
                    IconCircleButton(R.drawable.ic_add, "Add a holding", { editing = Holding("") })
                },
            )
        },
    ) { padding ->
        NfPullToRefresh(state.running, vm::refresh, Modifier.padding(padding)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                links?.let { item("links") { ChipStrip(content = it) } }
                item("horizon") {
                    SegmentedControl(
                        options = Horizon.entries.map { it.label },
                        selectedIndex = state.horizon.ordinal,
                        onSelect = { vm.setHorizon(Horizon.entries[it]) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp),
                    )
                }
                if (state.views.isEmpty() && !state.running) {
                    item("empty") {
                        EmptyState(
                            icon = R.drawable.ic_bookmark,
                            title = "No holdings yet",
                            body = "Add what you hold (quantity and average price are optional) to see each one's buy strength, " +
                                "the weakest first, and get a note after the close when one changes band.",
                            actionLabel = "Add a holding",
                            onAction = { editing = Holding("") },
                        )
                    }
                }
                state.health?.let { h -> item("health") { HealthStrip(h) } }
                item("alerts") {
                    AlertHealthLine()
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Band-change alerts", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "After the close, when a holding or followed stock moves up or down a band, and which pillar moved it.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Chalk500,
                            )
                        }
                        Switch(checked = state.alerts, onCheckedChange = vm::setAlerts)
                    }
                }
                val weak = state.health?.weakest.orEmpty()
                if (weak.isNotEmpty()) {
                    item("weak-title") { SectionTitle("Needs a look", count = weak.size, accent = QuoteDown) }
                    items(weak, key = { "w-" + it.symbol }) { v -> HoldingRow(v, onOpenSymbol) { editing = v.holding } }
                }
                val rest = state.views.filter { it !in weak }
                if (rest.isNotEmpty()) {
                    item("all-title") { SectionTitle(if (weak.isEmpty()) "All holdings" else "The rest", count = rest.size) }
                    items(rest, key = { "h-" + it.symbol }) { v -> HoldingRow(v, onOpenSymbol) { editing = v.holding } }
                }
            }
        }
    }
    editing?.let { picked ->
        // The row may still show the reason as it was before the note was edited.
        val h = remember(picked) { app.holdingsRepository.holdings.value.firstOrNull { it.symbol == picked.symbol } ?: picked }
        HoldingDialog(
            initial = h,
            onDismiss = { editing = null },
            // A pending Undo would overwrite what was just typed.
            onSave = { undo.dismiss(); vm.save(it); editing = null },
            onRemove = if (h.symbol.isNotEmpty()) ({
                // A written reason is not deleted without asking.
                if (h.reasonText != null) removing = h
                else vm.remove(h.symbol)?.let { removed -> undo.offer("${removed.symbol} holding removed") { vm.save(removed) } }
                keepFailed = false
                editing = null
            }) else null,
        )
    }
    removing?.let { h ->
        fun done(message: String) {
            undo.offer(message, stays = true) { vm.save(h) }
            removing = null
        }
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Keep your reason as a note?") },
            text = {
                Text(
                    if (keepFailed) "Could not save the note, so ${h.symbol} has not been removed."
                    else "You wrote about ${h.symbol}. It can stay under My notes after the holding is removed.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (notes.keepAndRemove(h.symbol)) done("${h.symbol} holding removed, note kept") else keepFailed = true
                }) { Text("Keep note") }
            },
            dismissButton = {
                Column {
                    TextButton(onClick = { vm.remove(h.symbol); done("${h.symbol} holding and reason removed") }) { Text("Delete it too", color = QuoteDown) }
                    TextButton(onClick = { removing = null }) { Text("Cancel") }
                }
            },
        )
    }
}

@Composable
private fun HealthStrip(h: PortfolioHealth) {
    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        StatStrip(
            listOf(
                Stat("Value", h.value?.let { rupees(it) } ?: "—", caption = h.dayPnl?.let { "today " + signedRupees(it) }),
                Stat(
                    "P&L", h.pnl?.let { signedRupees(it) } ?: "—",
                    caption = h.pnlPercent?.let { "%+.1f%%".format(Locale.US, it) },
                    color = h.pnl?.let { if (it >= 0) QuoteUp else QuoteDown },
                ),
                Stat(
                    "Strength", h.strength?.toString() ?: "—",
                    caption = h.strength?.let { BuyStrengthScorer.verdict(it).label },
                    color = h.strength?.let { verdictColor(BuyStrengthScorer.verdict(it)) },
                ),
            ),
        )
        if (h.verdicts.isNotEmpty()) {
            Text(
                listOf(Verdict.STRONG, Verdict.FAVOURABLE, Verdict.NEUTRAL, Verdict.WEAK, Verdict.AVOID)
                    .mapNotNull { v -> h.verdicts[v]?.let { "$it ${v.label.lowercase(Locale.US)}" } }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 6.dp, start = 2.dp),
            )
        }
    }
}

@Composable
private fun HoldingRow(v: HoldingView, onOpen: (String) -> Unit, onEdit: () -> Unit) {
    val s = v.strength
    val judged = s != null && s.verdict != Verdict.UNKNOWN
    val color = if (judged) verdictColor(s!!.verdict) else Chalk500
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpen(v.symbol) }, rail = color) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(v.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (v.fromDesk) Eyebrow("position")
                }
                val qty = v.holding.quantity
                val avg = v.holding.averagePrice
                Text(
                    buildString {
                        if (qty != null) append("%s × ".format(Locale.US, trim(qty)))
                        if (avg != null) append("₹%,.2f → ".format(Locale.US, avg))
                        append(v.last?.let { "₹%,.2f".format(Locale.US, it) } ?: "no price")
                        v.changePercent?.let { append("  %+.2f%%".format(Locale.US, it)) }
                    },
                    style = NumStyle,
                    color = Chalk500,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(if (judged) "${s!!.score}" else "—", style = NumStyle, fontWeight = FontWeight.Bold, color = color)
                Text(s?.verdict?.label ?: "Not scored", style = MaterialTheme.typography.labelSmall, color = color)
            }
        }
        if (judged) ScoreBar(s!!.score / 100f, color, Modifier.fillMaxWidth().padding(vertical = 8.dp))
        v.pnl?.let { pnl ->
            Text(
                "P&L ${signedRupees(pnl)}" + (v.pnlPercent?.let { " (%+.1f%%)".format(Locale.US, it) } ?: ""),
                style = NumStyle,
                color = if (pnl >= 0) QuoteUp else QuoteDown,
            )
        }
        if (s != null && !s.complete) {
            Text("Partial score: not all of its data has been read", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
        s?.redFlags?.firstOrNull()?.let { f ->
            Text("⚑ ${f.label}: ${f.detail}", style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 4.dp))
        }
        s?.reasonsAgainst?.firstOrNull()?.let { f ->
            Text("Against: ${f.note}", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 2.dp))
        }
        s?.reasonsFor?.firstOrNull()?.let { f ->
            Text("For: ${f.note}", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 2.dp))
        }
        v.holding.reasonText?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
        Text(
            if (v.holding.reasonText == null) "Edit, or say why you own it" else "Edit",
            style = MaterialTheme.typography.labelMedium,
            color = Accent,
            modifier = Modifier.padding(top = 6.dp).clickable(onClick = onEdit),
        )
    }
}

@Composable
private fun HoldingDialog(initial: Holding, onDismiss: () -> Unit, onSave: (Holding) -> Unit, onRemove: (() -> Unit)?) {
    var symbol by remember { mutableStateOf(initial.symbol) }
    var qty by remember { mutableStateOf(initial.quantity?.let(::trim).orEmpty()) }
    var avg by remember { mutableStateOf(initial.averagePrice?.let(::trim).orEmpty()) }
    var thesis by remember { mutableStateOf(initial.thesis) }
    var exitIf by remember { mutableStateOf(initial.exitIf) }
    val valid = symbol.trim().isNotEmpty() && symbol.trim().all { it.isLetterOrDigit() || it == '&' || it == '-' }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.symbol.isEmpty()) "Add a holding" else "Edit ${initial.symbol}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SymbolField(symbol, { symbol = it }, "Company or ticker", enabled = initial.symbol.isEmpty())
                OutlinedTextField(
                    value = qty,
                    onValueChange = { qty = it.filter { c -> c.isDigit() || c == '.' } },
                    label = { Text("Quantity (optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                OutlinedTextField(
                    value = avg,
                    onValueChange = { avg = it.filter { c -> c.isDigit() || c == '.' } },
                    label = { Text("Average price, ₹ (optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                OutlinedTextField(thesis, { thesis = if (it.length <= ResearchNotes.MAX_TEXT || it.length < thesis.length) it else thesis }, label = { Text("Why you own it (optional)") }, maxLines = 4)
                OutlinedTextField(exitIf, { exitIf = if (it.length <= ResearchNotes.MAX_TEXT || it.length < exitIf.length) it else exitIf }, label = { Text("What would make you sell (optional)") }, maxLines = 4)
                Text("Shown back to you when results, big news or a score change arrives.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { onSave(Holding(symbol.trim(), qty.toDoubleOrNull(), avg.toDoubleOrNull(), thesis.trim(), exitIf.trim())) }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (onRemove != null) TextButton(onClick = onRemove) { Text("Remove", color = QuoteDown) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

private fun trim(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else "%.2f".format(Locale.US, v)

private fun rupees(v: Double): String = when {
    kotlin.math.abs(v) >= 1e7 -> "₹%.2f Cr".format(Locale.US, v / 1e7)
    kotlin.math.abs(v) >= 1e5 -> "₹%.2f L".format(Locale.US, v / 1e5)
    else -> "₹%,.0f".format(Locale.US, v)
}

private fun signedRupees(v: Double): String = (if (v >= 0) "+" else "−") + rupees(kotlin.math.abs(v))
