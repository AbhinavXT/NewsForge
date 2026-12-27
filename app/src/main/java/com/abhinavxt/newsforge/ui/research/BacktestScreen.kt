package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.research.BacktestConfig
import com.abhinavxt.newsforge.core.research.BacktestReport
import com.abhinavxt.newsforge.core.research.BuyStrengthScorer
import com.abhinavxt.newsforge.core.research.ExitReason
import com.abhinavxt.newsforge.core.research.GroupStats
import com.abhinavxt.newsforge.core.research.Horizon
import com.abhinavxt.newsforge.core.research.IcStats
import com.abhinavxt.newsforge.core.research.PortfolioStats
import com.abhinavxt.newsforge.core.research.StrengthBacktest
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.data.BacktestRepository
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.StrengthTuning
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.PrimaryButton
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

data class BacktestUiState(
    val universe: ScanUniverse = ScanUniverse.NIFTY_50,
    val horizon: Horizon = Horizon.SWING,
    val holdSessions: Int = 10,
    val topN: Int = 5,
    val costBps: Double = 20.0,
    val entryScore: Int = 66,
    val running: Boolean = false,
    val phase: BacktestRepository.Phase? = null,
    val done: Int = 0,
    val total: Int = 0,
    val report: BacktestReport? = null,
    val reportUniverse: ScanUniverse? = null,
    val error: String? = null,
    val tuning: StrengthTuning = StrengthTuning(),
) {
    val progressText: String
        get() = when (phase) {
            BacktestRepository.Phase.MEMBERS -> "Reading the index's members…"
            BacktestRepository.Phase.BARS -> "Two years of prices: $done of $total stocks"
            BacktestRepository.Phase.SCORING -> "Replaying every session: $done of $total stocks"
            null -> ""
        }
}

class BacktestViewModel(private val backtests: BacktestRepository) : ViewModel() {
    private val state = MutableStateFlow(BacktestUiState(tuning = backtests.tuning.value))
    val uiState: StateFlow<BacktestUiState> = state.asStateFlow()
    private var job: Job? = null

    init {
        viewModelScope.launch { backtests.tuning.collect { t -> state.update { it.copy(tuning = t) } } }
    }

    fun setUniverse(u: ScanUniverse) = state.update { it.copy(universe = u) }
    fun setHorizon(h: Horizon) = state.update { it.copy(horizon = h) }
    fun setHold(n: Int) = state.update { it.copy(holdSessions = n) }
    fun setTopN(n: Int) = state.update { it.copy(topN = n) }
    fun setCost(bps: Double) = state.update { it.copy(costBps = bps) }
    fun setEntry(score: Int) = state.update { it.copy(entryScore = score) }

    fun run() {
        job?.cancel()
        val s = state.value
        val config = BacktestConfig(
            horizon = s.horizon,
            holdSessions = s.holdSessions,
            topN = s.topN,
            costBps = s.costBps,
            entryScore = s.entryScore,
            maxHoldSessions = max(20, s.holdSessions * 2),
            weights = s.tuning.applied.takeIf { it.isNotEmpty() },
        )
        state.update { it.copy(running = true, error = null, phase = null, done = 0, total = 0) }
        job = viewModelScope.launch {
            try {
                val report = backtests.run(s.universe, config) { phase, done, total ->
                    state.update { it.copy(phase = phase, done = done, total = total) }
                }
                state.update { it.copy(running = false, report = report, reportUniverse = s.universe, phase = null) }
            } catch (e: CancellationException) {
                state.update { it.copy(running = false, phase = null) }
                throw e
            } catch (e: Exception) {
                state.update { it.copy(running = false, phase = null, error = e.message ?: "The backtest could not run.") }
            }
        }
    }

    fun cancel() {
        job?.cancel()
        state.update { it.copy(running = false, phase = null) }
    }

    fun applyTuned() {
        state.value.report?.tuned?.let { backtests.apply(it.weights) }
    }

    fun resetWeights() = backtests.resetWeights()

    companion object {
        fun factory(backtests: BacktestRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { BacktestViewModel(backtests) }
        }
    }
}

/**
 * The buy-strength score replayed over two years of a universe's prices: whether high
 * scores went on to beat low ones, which pillars and rules carried it, what a portfolio
 * and a rules-based trader would have made after costs, and pillar weights that would
 * have done better on days they never saw.
 */
@Composable
fun BacktestScreen(
    state: BacktestUiState,
    vm: BacktestViewModel,
    onOpenSymbol: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "Backtest",
                subtitle = state.report?.let { r -> "${r.symbols} stocks · ${r.observations} scores · ${r.firstDay ?: ""} to ${r.lastDay ?: ""}" }
                    ?: "The buy-strength score, replayed on two years of prices",
                onBack = onBack,
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
            settingsItems(state, vm)
            state.error?.let { e -> item("error") { Text(e, color = QuoteDown, modifier = Modifier.padding(ScreenGutter)) } }
            if (state.report == null && !state.running) {
                item("about") {
                    Text(
                        "Every stock is scored on every past session from what was known at that close: its bars " +
                            "(trend, momentum, order blocks, volume, scans) and that day's market and sector. News, open interest, " +
                            "delivery, filings and fundamentals cannot be replayed, so they count as missing, as they do live when absent. " +
                            "The first run reads two years of prices per stock from NSE and takes a few minutes; later runs are quick.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Chalk500,
                        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp),
                    )
                }
            }
            state.report?.let { r -> reportItems(r, state, vm, onOpenSymbol) }
        }
    }
}

private fun LazyListScope.settingsItems(state: BacktestUiState, vm: BacktestViewModel) {
    item("universe") {
        ChipStrip {
            ScanUniverse.QUICK.forEach { u -> NfChip(u.label, selected = u == state.universe, onClick = { vm.setUniverse(u) }) }
        }
    }
    item("horizon") {
        SegmentedControl(
            options = Horizon.entries.map { it.label },
            selectedIndex = state.horizon.ordinal,
            onSelect = { vm.setHorizon(Horizon.entries[it]) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
        )
    }
    item("knobs") {
        Column {
            ChipStrip {
                Eyebrow("Hold")
                listOf(5, 10, 20).forEach { n -> NfChip("$n days", selected = state.holdSessions == n, onClick = { vm.setHold(n) }) }
            }
            ChipStrip {
                Eyebrow("Top")
                listOf(3, 5, 10).forEach { n -> NfChip("$n", selected = state.topN == n, onClick = { vm.setTopN(n) }) }
                Eyebrow("Cost")
                listOf(10.0, 20.0, 40.0).forEach { c -> NfChip("${c.toInt()} bp", selected = state.costBps == c, onClick = { vm.setCost(c) }) }
            }
            ChipStrip {
                Eyebrow("Trade above")
                listOf(58, 66, 70, 75).forEach { n -> NfChip("$n", selected = state.entryScore == n, onClick = { vm.setEntry(n) }) }
            }
        }
    }
    item("run") {
        Column(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
            if (state.running) {
                LinearProgressIndicator(
                    progress = { if (state.total > 0) state.done.toFloat() / state.total else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(state.progressText, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.weight(1f))
                    TonalButton("Stop", onClick = vm::cancel)
                }
            } else {
                PrimaryButton(
                    if (state.report == null) "Run the backtest" else "Run again",
                    onClick = vm::run,
                    icon = R.drawable.ic_play,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (state.tuning.applied.isNotEmpty()) {
                Text(
                    "Scoring with your tuned weights. The backtest uses them too.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Accent,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

private fun LazyListScope.reportItems(r: BacktestReport, state: BacktestUiState, vm: BacktestViewModel, onOpenSymbol: (String) -> Unit) {
    val h = r.mainHorizon
    val sessions = StrengthBacktest.HORIZONS[h]
    item("summary") {
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp), rail = summaryColor(r)) {
            Eyebrow("What it found")
            Text(r.summary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
            Text(
                "Replayed: " + r.pillarsReplayed.joinToString { it.label } +
                    ". %.0f%% of the weighted evidence on average; the rest can only be read live.".format(Locale.US, r.coverage * 100),
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    // ---- Portfolio
    item("pf-title") { SectionTitle("Top ${r.config.topN} portfolio, re-picked every ${r.config.holdSessions} sessions") }
    item("pf-strip") {
        StatStrip(
            listOf(
                pfStat("Top ${r.config.topN}", r.portfolio),
                pfStat("Whole list", r.benchmark),
                pfStat("Bottom ${r.config.topN}", r.weakest),
            ),
            Modifier.padding(horizontal = ScreenGutter),
        )
    }
    if (r.equity.size > 2) item("pf-chart") { EquityCard(r) }
    r.portfolio?.let { p ->
        item("pf-detail") {
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                KeyValue("CAGR", pct(p.cagr), valueColor = signColor(p.cagr))
                KeyValue("Max drawdown", pct(p.maxDrawdown), valueColor = QuoteDown)
                KeyValue("Sharpe", p.sharpe?.let { "%.2f".format(Locale.US, it) } ?: "—")
                KeyValue("Volatility", p.volatility?.let { "%.1f%%".format(Locale.US, it) } ?: "—")
                KeyValue("Picks that ended up", p.pickHitRate?.let { "%.0f%% of %d".format(Locale.US, it * 100, p.picks) } ?: "—")
                KeyValue("Invested", "%.0f%% of days, %.1f names".format(Locale.US, p.exposure * 100, p.averageHoldings))
                KeyValue("Turnover", "%.0f%% a rebalance".format(Locale.US, p.turnover * 100))
                r.benchmark?.let { b -> KeyValue("Whole list CAGR · drawdown", "${pct(b.cagr)} · ${pct(b.maxDrawdown)}") }
                Text(
                    "Positions are bought at the close the score is read and held to the next pick, at ${r.config.costBps.toInt()} bp a side. " +
                        "The whole list is every stock scored, equal weight, without costs.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }

    // ---- Bands
    item("bands-title") { SectionTitle("By band") }
    item("bands") {
        NfCard(Modifier.padding(horizontal = ScreenGutter)) {
            GroupHeader()
            (r.bands + r.all).forEach { GroupRow(it, it === r.all, bandColor(it.label)) }
            Text(
                "Average return, share that rose, and in brackets the return against that day's whole list.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }

    // ---- Quintiles
    item("q-title") { SectionTitle("Each day's names in fifths by score · $sessions sessions") }
    item("q") {
        NfCard(Modifier.padding(horizontal = ScreenGutter)) {
            val values = r.quintiles.map { it.excess[h] }
            val scale = values.filterNotNull().maxOfOrNull { abs(it) }?.takeIf { it > 0 } ?: 1.0
            r.quintiles.forEach { q -> SignedBar(q.label, q.excess[h], scale, "%+.2f pts".format(Locale.US, q.excess[h] ?: 0.0), "n ${q.count}") }
            Text(
                "Against the day's average. A working score climbs from the lowest fifth to the highest.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }

    // ---- IC
    item("ic-title") { SectionTitle("Rank correlation with what came next") }
    item("ic") {
        NfCard(Modifier.padding(horizontal = ScreenGutter)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Eyebrow("Horizon", Modifier.weight(1f))
                Eyebrow("IC", Modifier.width(64.dp))
                Eyebrow("t", Modifier.width(48.dp))
                Eyebrow("Days +", Modifier.width(56.dp))
            }
            r.ic.forEach { IcRow("${it.horizon} sessions", it) }
            Text(
                "IC is the day-by-day rank correlation between score and later return: 0 is no skill, 0.05 is useful, 0.1 is rare. " +
                    "|t| above 2 is unlikely to be luck; it counts only non-overlapping days.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
    if (r.pillarIc.isNotEmpty()) {
        item("pic-title") { SectionTitle("Which pillars carried it · $sessions sessions") }
        item("pic") {
            NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                val scale = r.pillarIc.maxOf { abs(it.mean) }.takeIf { it > 0 } ?: 1.0
                r.pillarIc.forEach { p -> SignedBar(p.label, p.mean, scale, "%+.3f".format(Locale.US, p.mean), "t %.1f".format(Locale.US, p.tStat)) }
            }
        }
    }

    // ---- Rules
    if (r.rules.isNotEmpty()) {
        item("rules-title") { SectionTitle("Rules: when clearly for vs clearly against") }
        item("rules") {
            NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                val shown = (r.rules.take(5) + r.rules.takeLast(5)).distinct()
                shown.forEach { rule ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(rule.label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "for %s (n %d) · against %s (n %d)".format(Locale.US, pts(rule.forExcess), rule.forCount, pts(rule.againstExcess), rule.againstCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = Chalk500,
                            )
                        }
                        Text(pts(rule.spread), style = NumStyle, fontWeight = FontWeight.Bold, color = signColor(rule.spread))
                    }
                }
                Text(
                    "Spread: how much better stocks did over $sessions sessions when the rule was clearly for them than when it was clearly against. " +
                        "A negative spread is a rule that worked backwards here.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }

    // ---- Calibration
    if (r.calibration.isNotEmpty()) {
        item("cal-title") { SectionTitle("What each score went on to do · $sessions sessions") }
        item("cal") {
            NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                    Eyebrow("Score", Modifier.weight(1f))
                    Eyebrow("Avg", Modifier.width(64.dp))
                    Eyebrow("Rose", Modifier.width(52.dp))
                    Eyebrow("vs list", Modifier.width(64.dp))
                }
                r.calibration.filter { it.count >= 20 }.forEach { b ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${b.from}–${b.to}", style = NumStyle, modifier = Modifier.weight(1f), color = verdictColor(BuyStrengthScorer.verdict(b.from)))
                        Text(pct(b.mean), style = NumStyle, modifier = Modifier.width(64.dp), color = signColor(b.mean))
                        Text(b.hitRate?.let { "%.0f%%".format(Locale.US, it * 100) } ?: "—", style = NumStyle, modifier = Modifier.width(52.dp))
                        Text(pts(b.excess), style = NumStyle, modifier = Modifier.width(64.dp), color = signColor(b.excess))
                    }
                }
                Text(
                    "Kept after a run with enough cases: a stock's ${r.config.horizon.label} score quotes the row it falls in, if that row has ${StrengthTuning.MIN_BUCKET} cases or more.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }

    // ---- Trades
    val t = r.tradeStats
    item("tr-title") { SectionTitle("Trading the signal: buy at ${r.config.entryScore}+, sell under ${r.config.exitScore}") }
    item("tr-strip") {
        StatStrip(
            listOf(
                Stat("Trades", "${t.trades}", caption = t.averageSessions?.let { "%.1f days held".format(Locale.US, it) }),
                Stat("Won", t.winRate?.let { "%.0f%%".format(Locale.US, it * 100) } ?: "—", caption = "avg ${pct(t.averageWin)} / ${pct(t.averageLoss)}"),
                Stat(
                    "Per trade", pct(t.expectancy), color = signColor(t.expectancy),
                    caption = t.profitFactor?.let { "profit factor %.2f".format(Locale.US, it) },
                ),
            ),
            Modifier.padding(horizontal = ScreenGutter),
        )
    }
    if (r.trades.isNotEmpty()) {
        item("tr-exits") {
            val exits = r.trades.groupingBy { it.reason }.eachCount()
            Text(
                "Exits: " + ExitReason.entries.mapNotNull { e -> exits[e]?.let { "${e.label.lowercase(Locale.US)} $it" } }.joinToString(" · ") +
                    ". Stop ${r.config.stopAtr} ATR under the entry; at most ${r.config.maxHoldSessions} sessions; costs both sides.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp),
            )
        }
        item("tr-list") {
            NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                Eyebrow("Latest trades")
                r.trades.takeLast(12).reversed().forEach { tr ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr.symbol,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Accent,
                            modifier = Modifier.weight(1f).padding(vertical = 2.dp).clickableNoRipple { onOpenSymbol(tr.symbol) },
                        )
                        Text("${day(r, tr.entryDay)} · ${tr.sessions}d · ${tr.reason.label}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                        Text(pct(tr.returnPercent), style = NumStyle, color = signColor(tr.returnPercent), modifier = Modifier.width(68.dp).padding(start = 8.dp))
                    }
                }
            }
        }
    }

    // ---- Stability
    if (r.halves.isNotEmpty()) {
        item("halves-title") { SectionTitle("Did it hold up?") }
        item("halves") {
            NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                r.halves.forEach { hs ->
                    KeyValue(
                        "${hs.label} · ${hs.days} days",
                        "IC ${hs.ic?.let { "%+.3f".format(Locale.US, it) } ?: "—"} · top−bottom ${pts(hs.spread)}",
                        valueColor = signColor(hs.ic),
                    )
                }
            }
        }
    }
    if (r.symbolFits.size >= 4) {
        item("fit-title") { SectionTitle("Where it read best and worst") }
        item("fit") {
            NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                val best = r.symbolFits.take(4)
                val worst = r.symbolFits.takeLast(4).reversed().filter { it !in best }
                (best + worst).forEach { f ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            f.symbol,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Accent,
                            modifier = Modifier.weight(1f).clickableNoRipple { onOpenSymbol(f.symbol) },
                        )
                        Text("ρ %+.2f".format(Locale.US, f.correlation), style = NumStyle, color = signColor(f.correlation))
                        Text(
                            "high scores ${pts(f.highExcess)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Chalk500,
                            modifier = Modifier.width(120.dp).padding(start = 8.dp),
                        )
                    }
                }
                Text(
                    "ρ: how well one stock's own scores ranked its own later returns, over time.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }

    // ---- Tuning
    r.tuned?.let { tuned ->
        item("tune-title") { SectionTitle("Tuned weights") }
        item("tune") {
            NfCard(Modifier.padding(horizontal = ScreenGutter), rail = if (tuned.improves) QuoteUp else null) {
                Text(
                    "Learned on the first %d days, tested on the last %d it never saw."
                        .format(Locale.US, tuned.trainDays, tuned.testDays),
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                )
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
                    Eyebrow("Pillar", Modifier.weight(1f))
                    Eyebrow("Shipped", Modifier.width(64.dp))
                    Eyebrow("Tuned", Modifier.width(64.dp))
                }
                r.pillarsReplayed.forEach { p ->
                    val now = tuned.weights[p] ?: p.weight
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(p.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text("%.0f".format(Locale.US, BuyStrengthScorer.weightOf(p, r.config.weights)), style = NumStyle, modifier = Modifier.width(64.dp))
                        Text(
                            "%.1f".format(Locale.US, now),
                            style = NumStyle,
                            fontWeight = FontWeight.Bold,
                            color = when {
                                now > p.weight + 0.5 -> QuoteUp
                                now < p.weight - 0.5 -> QuoteDown
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.width(64.dp),
                        )
                    }
                }
                KeyValue("Test-days IC, current", tuned.outOfSampleIcShipped?.let { "%+.4f".format(Locale.US, it) } ?: "—")
                KeyValue("Test-days IC, tuned", tuned.outOfSampleIcTuned?.let { "%+.4f".format(Locale.US, it) } ?: "—", valueColor = if (tuned.improves) QuoteUp else Chalk500)
                Text(
                    if (tuned.improves) {
                        "The tuned weights ranked better on days they were not fitted to. Applying them changes the live score everywhere; you can undo it."
                    } else {
                        "The tuned weights did not beat the current ones on the test days, so there is nothing worth applying: the difference is noise."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (tuned.improves && state.tuning.applied != tuned.weights) {
                        PrimaryButton("Apply tuned weights", onClick = vm::applyTuned, modifier = Modifier.weight(1f))
                    }
                    if (state.tuning.applied.isNotEmpty()) {
                        TonalButton("Back to shipped", onClick = vm::resetWeights, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
    item("caveat") {
        Text(
            "A backtest is a record, not a promise. Prices are the exchange's daily closes; dividends are not added; the universe is " +
                "today's members, which flatters it a little (yesterday's failures have left the index). Scores in the past can only use " +
                "what the past knew, so the live score, with news, positions and filings, is a fuller reading than this one.",
            style = MaterialTheme.typography.labelSmall,
            color = Chalk500,
            modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 16.dp),
        )
    }
}

// ---- Pieces ---------------------------------------------------------------------------

private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)

@Composable
private fun pfStat(label: String, p: PortfolioStats?): Stat =
    Stat(label, pct(p?.totalReturn), caption = p?.cagr?.let { "CAGR " + pct(it) }, color = signColor(p?.totalReturn))

@Composable
private fun EquityCard(r: BacktestReport) {
    val up = QuoteUp
    val down = QuoteDown
    val grey = Chalk500
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
        val points = r.equity
        val lo = points.minOf { minOf(it.strategy, it.benchmark, it.weakest) }
        val hi = points.maxOf { maxOf(it.strategy, it.benchmark, it.weakest) }
        val span = (hi - lo).takeIf { it > 0 } ?: 1.0
        val hair = Hairline
        Canvas(Modifier.fillMaxWidth().height(160.dp)) {
            val w = size.width
            val hgt = size.height
            fun x(i: Int) = i.toFloat() / (points.size - 1) * w
            fun y(v: Double) = (hgt - ((v - lo) / span * hgt)).toFloat()
            val base = y(1.0)
            drawLine(hair, Offset(0f, base), Offset(w, base), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            fun line(value: (Int) -> Double, color: Color, width: Float) {
                val path = Path()
                points.indices.forEach { i -> if (i == 0) path.moveTo(x(i), y(value(i))) else path.lineTo(x(i), y(value(i))) }
                drawPath(path, color, style = Stroke(width = width))
            }
            line({ points[it].weakest }, down.copy(alpha = 0.7f), 2f)
            line({ points[it].benchmark }, grey, 2f)
            line({ points[it].strategy }, up, 4f)
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Legend(up, "Top ${r.config.topN}")
            Legend(grey, "Whole list")
            Legend(down, "Bottom ${r.config.topN}")
            Box(Modifier.weight(1f))
            Text("${day(r, points.first().day)} → ${day(r, points.last().day)}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(width = 10.dp, height = 3.dp).background(color))
        Text(label, style = MaterialTheme.typography.labelSmall, color = Chalk500)
    }
}

@Composable
private fun SignedBar(label: String, value: Double?, scale: Double, valueText: String, caption: String) {
    val v = value ?: 0.0
    val color = if (v >= 0) QuoteUp else QuoteDown
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(104.dp))
        Row(Modifier.weight(1f).height(10.dp)) {
            // Left half for negatives, right half for positives, meeting at zero.
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
                if (v < 0) Box(Modifier.fillMaxWidth((abs(v) / scale).toFloat().coerceIn(0.02f, 1f)).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(color))
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Hairline))
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                if (v > 0) Box(Modifier.fillMaxWidth((abs(v) / scale).toFloat().coerceIn(0.02f, 1f)).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(color))
            }
        }
        Column(Modifier.width(76.dp), horizontalAlignment = Alignment.End) {
            Text(valueText, style = NumStyle, color = if (value == null) Chalk500 else color)
            Text(caption, style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
    }
}

@Composable
private fun GroupHeader() {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Eyebrow("Band", Modifier.weight(1f))
        listOf(5, 10, 20).forEach { Eyebrow("$it days", Modifier.width(76.dp)) }
    }
}

@Composable
private fun GroupRow(g: GroupStats, total: Boolean, color: Color) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.weight(1f)) {
            Text(
                g.label,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (total) FontWeight.Bold else FontWeight.SemiBold,
                color = if (total) MaterialTheme.colorScheme.onSurface else color,
            )
            Text("n ${g.count}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
        listOf(5, 10, 20).forEach { hz ->
            val i = StrengthBacktest.HORIZONS.indexOf(hz)
            Column(Modifier.width(76.dp)) {
                Text(pct(g.mean[i]), style = NumStyle, fontWeight = FontWeight.Bold, color = signColor(g.mean[i]))
                Text(
                    "${g.hitRate[i]?.let { "%.0f%%".format(Locale.US, it * 100) } ?: "—"} (${pts(g.excess[i])})",
                    style = MaterialTheme.typography.labelSmall,
                    color = signColor(g.excess[i]),
                )
            }
        }
    }
}

@Composable
private fun IcRow(label: String, ic: IcStats) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text("%+.3f".format(Locale.US, ic.mean), style = NumStyle, color = signColor(ic.mean), modifier = Modifier.width(64.dp))
        Text(
            "%.1f".format(Locale.US, ic.tStat),
            style = NumStyle,
            fontWeight = if (abs(ic.tStat) >= 2) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.width(48.dp),
        )
        Text("%.0f%%".format(Locale.US, ic.positiveShare * 100), style = NumStyle, modifier = Modifier.width(56.dp))
    }
}

private val DAY = DateTimeFormatter.ofPattern("d MMM yy", Locale.US)

private fun day(r: BacktestReport, index: Int): String = r.days.getOrNull(index)?.format(DAY).orEmpty()

private fun pct(v: Double?): String = v?.let { "%+.1f%%".format(Locale.US, it) } ?: "—"

private fun pts(v: Double?): String = v?.let { "%+.2f".format(Locale.US, it) } ?: "—"

@Composable
private fun signColor(v: Double?): Color = when {
    v == null -> Chalk500
    v > 0 -> QuoteUp
    v < 0 -> QuoteDown
    else -> MaterialTheme.colorScheme.onSurface
}

@Composable
private fun bandColor(label: String): Color =
    Verdict.entries.firstOrNull { it.label == label }?.let { verdictColor(it) } ?: MaterialTheme.colorScheme.onSurface

@Composable
private fun summaryColor(r: BacktestReport): Color? {
    val ic = r.ic.firstOrNull { it.horizon == StrengthBacktest.HORIZONS[r.mainHorizon] } ?: return null
    return when {
        ic.tStat >= 2 -> QuoteUp
        ic.tStat <= -2 -> QuoteDown
        else -> Chalk500
    }
}
