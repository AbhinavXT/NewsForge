package com.abhinavxt.newsforge.ui.auto

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.auto.AutoPage
import com.abhinavxt.newsforge.core.auto.AutoPageState
import com.abhinavxt.newsforge.core.auto.AutoSettings
import com.abhinavxt.newsforge.core.auto.AutoState
import com.abhinavxt.newsforge.core.auto.AutoTrader
import com.abhinavxt.newsforge.core.auto.StockList
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperCosts
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.strategy.Curve
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.launch

/** What the page can ask of the trader. */
class AutoActions(
    val start: suspend (AutoSettings) -> Unit,
    val change: suspend (AutoSettings) -> Unit,
    val setPaused: suspend (Boolean) -> Unit,
    val learnAgain: suspend () -> Unit,
    val reset: suspend () -> Unit,
    /** Takes the last reset back; offered while [AutoPageState.canUndo]. */
    val undoReset: suspend () -> Unit,
)

/** The paper-only automatic trader: what it is doing, what it made and how far to trust that. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutoTraderScreen(page: AutoPageState, actions: AutoActions, onOpenSymbol: (String) -> Unit, onBack: () -> Unit) {
    val state = page.state
    val scope = rememberCoroutineScope()
    var settingsOpen by rememberSaveable { mutableStateOf(false) }

    // The form lives here so what was typed outlasts scrolling, and a reset keeps it.
    val from = state?.settings ?: AutoSettings()
    var money by rememberSaveable { mutableStateOf(AutoPage.number(from.money)) }
    var maxOpen by rememberSaveable { mutableStateOf("${from.maxOpen}") }
    var risk by rememberSaveable { mutableStateOf(AutoPage.number(from.riskPercent)) }
    var pauseFall by rememberSaveable { mutableStateOf(AutoPage.number(from.pauseFall)) }
    var list by rememberSaveable { mutableStateOf(from.list) }
    var trial by rememberSaveable { mutableStateOf(from.trial) }
    val form = AutoPage.Form(if (state == null) money else AutoPage.number(state.settings.money), maxOpen, risk, pauseFall)
    fun load(s: AutoSettings) {
        val f = AutoPage.Form.of(s)
        money = f.money; maxOpen = f.maxOpen; risk = f.risk; pauseFall = f.pauseFall; list = s.list; trial = s.trial
    }

    val reset = {
        state?.let { load(it.settings) }
        settingsOpen = false
        scope.launch { actions.reset() }
        Unit
    }

    val fields: @Composable () -> Unit = {
        val started = state != null
        Field(
            form.money, { money = it }, "Maximum money, ₹", form.moneyTyped.error, enabled = !started,
            help = if (started) "Changing this needs a reset, which starts again. You can undo it."
            else "This is the starting pot of pretend money. Profits stay in it and are used again; nothing is added.",
        )
        if (started) TextButton(onClick = reset, Modifier.padding(horizontal = ScreenGutter)) { Text("Reset to change the money") }
        Note("Stocks it may buy")
        ChipStrip {
            StockList.entries.forEach { NfChip(it.label, selected = it == list, onClick = { list = it }) }
        }
        if (list == StockList.FOLLOWED || list == StockList.HELD) Note("You chose these knowing how they did, so expect less than the test shows.")
        if (started) Note("A new list means learning again. The old choices keep trading until that ends.")
        Field(form.maxOpen, { maxOpen = it }, "Most trades at once", form.maxOpenTyped.error, whole = true)
        Field(
            form.risk, { risk = it }, "Most to lose on one trade, % of the pot", form.riskTyped.error,
            help = "Each trade is sold if it falls ${AutoPage.number(AutoTrader.STOP_PERCENT)}%, and is sized so that loses about this much. A price that jumps past that can lose more.",
        )
        Field(form.pauseFall, { pauseFall = it }, "Stop buying if the pot falls by, %", form.pauseFallTyped.error)
        Row(
            Modifier.fillMaxWidth().toggleable(trial, role = Role.Switch, onValueChange = { trial = it })
                .padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Trial trading", style = MaterialTheme.typography.titleSmall)
                Text(
                    "If no strategy passes its test, try the best one anyway, marked \"${AutoTrader.TRIAL_LABEL}\".",
                    style = MaterialTheme.typography.bodySmall, color = Chalk500,
                )
                Text(AutoPage.TRIAL_WARNING, style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = trial, onCheckedChange = null)
        }
        val m = form.moneyTyped.value
        val r = form.riskTyped.value
        if (m != null && r != null) Note(AutoPage.typicalTrade(m, r))
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "Auto trader", subtitle = "Paper only", onBack = onBack) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "pretend") {
                Card {
                    Text("Pretend money. NewsForge cannot place a real order.", style = MaterialTheme.typography.titleSmall)
                }
            }
            page.problem?.let { problem -> item(key = "problem") { Card { Text(problem, style = MaterialTheme.typography.bodySmall) } } }
            if (page.loading) {
                item(key = "loading") { Note("Reading the saved trader…") }
            } else if (state == null) {
                if (page.canUndo) item(key = "undo") {
                    Card {
                        Text("Auto trader reset.", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { scope.launch { actions.undoReset() } }) { Text("Undo") }
                    }
                }
                item(key = "setup") {
                    Column {
                        SectionTitle("Set it up")
                        Note("It tests trading rules on past prices, picks any that hold up, and trades them with pretend money after each day's close.")
                        fields()
                        val settings = form.settings(list, trial)
                        Button(
                            onClick = { settings?.let { scope.launch { actions.start(it) } } },
                            enabled = settings != null,
                            modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp),
                        ) { Text("Start") }
                    }
                }
            } else {
                item(key = "status") {
                    val status = AutoPage.status(page)
                    Column {
                        Card {
                            Text(status.headline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                            status.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
                            if (status.canResume) Button(onClick = { scope.launch { actions.setPaused(false) } }, Modifier.padding(top = 8.dp)) { Text("Resume") }
                        }
                        FlowRow(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter - 8.dp)) {
                            if (state.pause == null) TextButton(onClick = { scope.launch { actions.setPaused(true) } }) { Text("Pause") }
                            TextButton(onClick = { scope.launch { actions.learnAgain() } }, enabled = page.learning == null) { Text("Learn again now") }
                            TextButton(onClick = { if (!settingsOpen) load(state.settings); settingsOpen = !settingsOpen }) {
                                Text(if (settingsOpen) "Close settings" else "Settings")
                            }
                            TextButton(onClick = reset) { Text("Reset") }
                        }
                    }
                }
                if (settingsOpen) item(key = "settings") {
                    Column {
                        SectionTitle("Settings")
                        fields()
                        val settings = form.settings(list, trial)
                        Button(
                            onClick = { settings?.let { scope.launch { actions.change(it) } }; settingsOpen = false },
                            enabled = settings != null && settings != state.settings,
                            modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp),
                        ) { Text("Save") }
                    }
                }
                live(state, onOpenSymbol)
                tested(state)
                log(state)
            }
            item(key = "limits") {
                Column {
                    SectionTitle("What this can't tell you")
                    Card { AutoPage.CANNOT_TELL.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 3.dp)) } }
                }
            }
        }
    }
}

/** Everything that happened on paper since the start. No tested figure belongs here. */
private fun LazyListScope.live(state: AutoState, onOpenSymbol: (String) -> Unit) {
    item(key = "pot") {
        val pot = AutoPage.pot(state)
        Column {
            SectionTitle("Live on paper")
            Card {
                Fact("Pot now", PaperBook.rupees(pot.value))
                Fact("Started with", PaperBook.rupees(state.settings.money))
                Fact("Cash free to spend", PaperBook.rupees(pot.cash))
                Fact("Change since the start", AutoPage.percent(pot.changePercent), tone(pot.changePercent))
                Fact("Nifty 50 over the same days", pot.indexPercent?.let(AutoPage::percent) ?: pot.noIndex.orEmpty())
                Fact("Worst fall", "${AutoPage.number(pot.worstFall)}%")
                if (state.trades.any(AutoTrader::isTrial)) {
                    Text("The pot includes trial trades.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                }
                val lines = AutoPage.lines(state)
                if (lines.pot.isNotEmpty()) {
                    val span = "${AutoPage.date(lines.from)} to ${AutoPage.date(lines.to)}"
                    val said = "Chart, $span: your pot ${AutoPage.percent((lines.pot.last() - 1) * 100)}, Nifty 50 ${AutoPage.percent((lines.index.last() - 1) * 100)}"
                    Box(Modifier.semantics { contentDescription = said }) { Curve(lines.pot, lines.index) }
                    Text("Thick line: your pot. Thin line: Nifty 50. $span.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                }
                Text("As of the last close. These are not live prices.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
        }
    }
    listOf(false to AutoPage.PASSED, true to AutoTrader.TRIAL_LABEL).forEach { (trial, name) ->
        val r = AutoPage.results(state, trial) ?: return@forEach
        item(key = "results-$trial") {
            Card {
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Fact("Closed trades", "${r.closed}")
                Fact("Made money on", r.winPercent?.let { "${AutoPage.number(it)}% of them" } ?: "none closed yet")
                Fact("Closed, before charges", AutoPage.gain(r.beforeCharges), tone(r.beforeCharges))
                Fact("Charges", PaperBook.rupees(r.charges))
                Fact("Closed, after charges", AutoPage.gain(r.afterCharges), tone(r.afterCharges))
                Fact("Open trades", "${r.open}")
                Fact("Open, so far", AutoPage.gain(r.openResult), tone(r.openResult))
                if (r.setAside > 0) Fact("Charges still to take off", PaperBook.rupees(r.setAside))
                Strategy.entries.forEach { s ->
                    AutoTrader.record(state, trial, s)?.let {
                        Fact(s.label, "${it.trades} closed, ${AutoPage.percent(it.averagePercent)} each", tone(it.averagePercent))
                    }
                }
            }
        }
    }
    val waiting = state.trades.filter { it.pending && it.open }
    if (waiting.isNotEmpty()) {
        item(key = "waiting-title") { SectionTitle("Waiting for the next open", count = waiting.size) }
        items(waiting, key = { "w${it.id}" }) { t ->
            Card(onClick = { onOpenSymbol(t.symbol) }) {
                TradeTitle(t, "Buy about ${t.quantity} shares")
                Text("Sized again at the real opening price.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
        }
    }
    val open = state.trades.filter { it.open && !it.pending }.sortedByDescending { it.openedAtMillis }
    item(key = "open-title") { SectionTitle("Open trades", count = open.size) }
    if (open.isEmpty()) item(key = "open-empty") {
        Note(if (state.trades.isEmpty()) "No trades yet. It decides after each close." else "No open trades.")
    }
    items(open, key = { "o${it.id}" }) { t ->
        Card(onClick = { onOpenSymbol(t.symbol) }) {
            TradeTitle(t, "${t.quantity} shares")
            Fact("Bought at", AutoPage.paise(t.entry))
            Fact("Last close", AutoPage.lastClose(state, t.symbol)?.let(AutoPage::paise) ?: "not known")
            t.stop?.let { Fact("Sells if it falls to", AutoPage.paise(it)) }
            AutoPage.openResult(state, t)?.let { Fact("So far, before charges", AutoPage.gain(it), tone(it)) }
            if (t.sellAfter != null) Text("Sells at the next open.", style = MaterialTheme.typography.bodySmall)
            AutoPage.stale(state, t)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    val closed = state.trades.filter { !it.open }.sortedByDescending { it.closedAtMillis }
    if (closed.isNotEmpty()) {
        item(key = "closed-title") { SectionTitle("Closed trades", count = closed.size) }
        items(closed, key = { "c${it.id}" }) { ClosedTrade(it, onOpenSymbol) }
    }
}

@Composable
private fun ClosedTrade(t: PaperTrade, onOpenSymbol: (String) -> Unit) {
    var expanded by rememberSaveable(t.id) { mutableStateOf(false) }
    Card(onClick = { expanded = !expanded }) {
        TradeTitle(t, "${t.quantity} shares")
        Fact("Bought at", AutoPage.paise(t.entry))
        Fact("Sold at", AutoPage.paise(t.exit ?: 0.0))
        t.exitReason?.let { Fact("Why", it) }
        t.realised?.let { Fact("After charges", AutoPage.gain(it), tone(it)) }
        if (expanded) {
            t.gross?.let { Fact("Before charges", AutoPage.paise(it)) }
            PaperCosts.parts(t).forEach { (name, amount) -> Fact(name, AutoPage.paise(amount)) }
            Fact("All charges", AutoPage.paise(t.charges))
            TextButton(onClick = { onOpenSymbol(t.symbol) }) { Text("Open ${t.symbol}") }
        }
        Text(if (expanded) "Hide charges" else "Show every charge", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/** What the tests of past prices said. No live figure belongs here. */
private fun LazyListScope.tested(state: AutoState) {
    val report = state.report ?: return
    item(key = "tested-title") {
        Column {
            SectionTitle("Tested on past prices", count = Strategy.entries.size)
            Note(
                "Not what the trader did. Each rule was tried on days it was not tuned on, from ${AutoPage.fullDate(report.from)} " +
                    "to ${AutoPage.fullDate(report.learnedThrough)}, with your money and charges. Times learned: ${report.runs}.",
            )
        }
    }
    items(Strategy.entries, key = { "s${it.name}" }) { strategy ->
        val verdict = report.verdicts.firstOrNull { it.rule.strategy == strategy }
        Card {
            Text(verdict?.rule?.title ?: strategy.label, style = MaterialTheme.typography.titleSmall)
            Text(AutoPage.chosen(state, strategy), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 4.dp))
            verdict?.tested?.let { t -> AutoPage.testedFacts(t).forEach { (label, value) -> Fact(label, value) } }
        }
    }
}

private fun LazyListScope.log(state: AutoState) {
    if (state.log.isEmpty()) return
    item(key = "log-title") { SectionTitle("What it did and why") }
    items(state.log.asReversed()) { (day, text) -> Note("${AutoPage.date(day)}: $text") }
}

@Composable
private fun TradeTitle(t: PaperTrade, shares: String) {
    Text("${t.symbol} · $shares", style = MaterialTheme.typography.titleSmall)
    Text(
        AutoPage.title(t) + if (AutoTrader.isTrial(t)) " · ${AutoTrader.TRIAL_LABEL}" else "",
        style = MaterialTheme.typography.labelSmall, color = Chalk500,
    )
}

@Composable
private fun Card(onClick: (() -> Unit)? = null, content: @Composable () -> Unit) =
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = onClick) { content() }

/** A label and its value, wrapping instead of cutting either at a large font size. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Fact(label: String, value: String, color: Color = MaterialTheme.colorScheme.onSurface) {
    FlowRow(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(end = 12.dp))
        Text(value, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

/** Only an addition to the sign or words beside it. */
@Composable
private fun tone(v: Double): Color = if (v > 0) QuoteUp else if (v < 0) QuoteDown else MaterialTheme.colorScheme.onSurface

@Composable
private fun Note(text: String) = Text(
    text, style = MaterialTheme.typography.bodySmall, color = Chalk500,
    modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
)

@Composable
private fun Field(
    value: String, onChange: (String) -> Unit, label: String, error: String?,
    help: String? = null, enabled: Boolean = true, whole: Boolean = false,
) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true, enabled = enabled, isError = error != null,
        supportingText = (error ?: help)?.let { said -> { Text(if (error != null && help != null) "$error. $help" else said) } },
        keyboardOptions = KeyboardOptions(keyboardType = if (whole) KeyboardType.Number else KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
    )
}
