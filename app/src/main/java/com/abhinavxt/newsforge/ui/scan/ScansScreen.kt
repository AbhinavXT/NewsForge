package com.abhinavxt.newsforge.ui.scan

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.ui.components.AlertHealthLine
import com.abhinavxt.newsforge.core.scan.Formula
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.quote.OptionChainSummary
import com.abhinavxt.newsforge.core.scan.Backtest
import com.abhinavxt.newsforge.core.scan.MarketMovers
import com.abhinavxt.newsforge.core.scan.Mover
import com.abhinavxt.newsforge.core.scan.NewsMover
import com.abhinavxt.newsforge.core.scan.Scan
import com.abhinavxt.newsforge.core.scan.GroupNames
import com.abhinavxt.newsforge.core.scan.ScanEdit
import com.abhinavxt.newsforge.core.scan.scanAlertNote
import com.abhinavxt.newsforge.core.scan.AlertUse
import com.abhinavxt.newsforge.core.scan.noteAtSwitch
import com.abhinavxt.newsforge.data.ColumnChoices
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.ui.components.UndoHost
import com.abhinavxt.newsforge.ui.components.rememberUndo
import androidx.compose.foundation.lazy.rememberLazyListState
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.ui.home.pinAction
import com.abhinavxt.newsforge.core.scan.ScanSide
import com.abhinavxt.newsforge.core.tag.Tone
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.PrimaryButton
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SwitchRow
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.SymbolField
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import com.abhinavxt.newsforge.ui.util.RelativeTime
import java.util.Locale

/**
 * Screeners on the phone, the market's day, and the names moving on news.
 *
 * The scans come first, being what the page is opened for; then the whole index (what moved),
 * the news (why) and the index options (where the money is positioned).
 */
@Composable
fun ScansScreen(
    state: ScansUiState,
    onSelectRule: (String) -> Unit,
    onExplain: suspend (ScanRule, String) -> List<Formula.Reading>?,
    onSetUniverse: (ScanUniverse) -> Unit,
    onSetNamedList: (NamedList) -> Unit,
    onAddPipe: (String, List<Scan>, String, ScanSide) -> Unit,
    onUpdatePipe: (String, String, List<Scan>, String, ScanSide) -> Unit,
    onRenamePipe: (String, String) -> Unit,
    onDuplicatePipe: (String) -> ScanRule?,
    onRemovePipe: (String) -> Unit,
    onRestorePipe: (ScanRule, Int) -> Unit,
    onSetAlert: (String, ScanUniverse) -> Unit,
    onRemoveAlert: (String) -> Unit,
    previewCount: PreviewCount,
    /** Read only to say, in the builder, what a saved scan joins. */
    liveScanAlerts: Boolean,
    alertsEnabled: Boolean,
    onPreview: (ScanRule?) -> Unit,
    loadGroups: suspend () -> GroupNames,
    onLoadOptions: (String) -> Unit,
    onSetMorningDigest: (Boolean) -> Unit,
    onSetCloseDigest: (Boolean) -> Unit,
    onSetPaperTrade: (Boolean) -> Unit,
    onOpenSymbol: (String) -> Unit,
    onBack: () -> Unit,
    choices: ColumnChoices.Choices,
    table: HitTable?,
    onSetTable: (Boolean) -> Unit,
    grouped: Boolean,
    onGroup: (Boolean) -> Unit,
    onSort: (String?, Boolean) -> Unit,
    onSetColumns: (List<String>) -> Unit,
    onLoadRest: () -> Unit = {},
    onLoadNow: () -> Unit = {},
    onOpenFeeds: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var editing by rememberSaveable(stateSaver = ScanEditSaver) { mutableStateOf<ScanEdit?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var newName by rememberSaveable { mutableStateOf("") }
    val undo = rememberUndo()
    // Kept here so that coming back from the builder lands where it was opened.
    val list = rememberLazyListState()
    var moverTab by rememberSaveable { mutableIntStateOf(0) }
    var toneFilter by rememberSaveable { mutableStateOf<Tone?>(null) }
    val results = state.results
    val alertUse = state.settings.let { s ->
        AlertUse(s.morningDigest, s.closeDigest, liveScanAlerts, s.paperTrade, alertsEnabled, s.universe.label.takeIf { s.universe.index != null }, wholeMarket = s.universe == ScanUniverse.ALL)
    }

    val alerts = state.settings.activeAlerts()
    fun alerting(id: String?) = alerts.any { it.second.ruleId == id }
    fun chip(rule: ScanRule) = if (alerting(rule.id)) "${rule.name} · alert on" else rule.name

    val hitsTable = rememberTableUi(table, state, list)
    // A kept place is lost if the list is drawn before what was there has come back, as after a process kill.
    var ready by remember { mutableStateOf(false) }
    ready = ready || results.loaded && (!choices.table || state.selectedHits.isEmpty() || hitsTable.shown != null)

    editing?.let { edit ->
        ScanBuilderScreen(
            edit = edit,
            onEdit = { editing = it },
            count = previewCount,
            onPreview = onPreview,
            loadGroups = loadGroups,
            hadAlerts = state.liveRecords.any { it.ruleId == edit.id },
            joins = { rule ->
                val again = alerting(edit.id) && edit.id?.let(state.settings::rule)?.sameConditions(rule) == false
                scanAlertNote(rule, alertUse.copy(entry = alerting(edit.id))) +
                    if (again) " Its alert starts again quietly: stocks already in it when first checked do not ring." else ""
            },
            onSave = { rule ->
                val id = edit.id
                if (id == null) onAddPipe(rule.name, rule.steps, edit.draft.text, rule.bias)
                else onUpdatePipe(id, rule.name, rule.steps, edit.draft.text, rule.bias)
                onPreview(null)
                editing = null
            },
            onClose = { onPreview(null); editing = null },
            modifier = modifier,
        )
        return
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { UndoHost(undo) },
        topBar = {
            ScreenHeader(
                title = "Scans",
                subtitle = "${results.withHistory} of ${results.universe} names with history",
                onBack = onBack,
            )
        },
    ) { padding ->
        if (!ready && remember { list.firstVisibleItemIndex > 0 }) {
            Column(Modifier.padding(padding)) { Note("Reading the bars on the phone…") }
        } else LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "scan-title") { SectionTitle("Scans") }
            item(key = "universe") {
                ChipStrip {
                    for (u in ScanUniverse.entries) {
                        NfChip(u.label, selected = state.namedId == null && state.list == u, onClick = { onSetUniverse(u) })
                    }
                    for (own in state.lists) {
                        val on = own.id == state.namedId
                        NfChip(
                            own.name, selected = on, onClick = { onSetNamedList(own) }, count = own.symbols.size,
                            modifier = Modifier.heightIn(min = 48.dp).semantics { selected = on; contentDescription = "Your list ${own.name}, ${if (own.symbols.size == 1) "1 stock" else "${own.symbols.size} stocks"}" },
                        )
                    }
                }
            }
            val visit = state.visiting
            if (visit != null && (visit != state.settings.universe || state.settings.namedList != null)) {
                val chosen = state.settings.namedList?.let { own -> state.lists.firstOrNull { it.id == own.id }?.name ?: own.name } ?: state.settings.universe.label
                item(key = "visiting") { Note("${visit.label} is shown for the alert you opened. $chosen is still your chosen list.") }
            }
            state.namedNote?.let { item(key = "own-list") { Note(it) } }
            state.prices?.let { item(key = "prices") { PriceLoadNote(it, onLoadRest, onLoadNow) } }
            item(key = "build") {
                PrimaryButton("Build a scan", { editing = ScanEdit.new() }, Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp))
            }
            item(key = "rules") {
                ChipStrip {
                    for (rule in state.rules.filter { it !in ScanRule.SCREENS && it !in ScanRule.MOVES }) {
                        val count = results.hits[rule.id]?.size ?: 0
                        NfChip(
                            label = chip(rule),
                            selected = rule.id == state.selectedId,
                            onClick = { onSelectRule(rule.id) },
                            count = count.takeIf { it > 0 },
                            accent = sideColor(rule.side),
                        )
                    }
                }
            }
            item(key = "moves") {
                Column {
                    for ((title, side) in listOf("Rose a lot" to ScanSide.BULL, "Fell a lot" to ScanSide.BEAR)) {
                        Text(title, style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = Modifier.padding(start = ScreenGutter + 2.dp, top = 6.dp))
                        ChipStrip {
                            for (rule in ScanRule.MOVES.filter { it.side == side }) {
                                NfChip(chip(rule), selected = rule.id == state.selectedId, onClick = { onSelectRule(rule.id) }, count = results.hits[rule.id]?.size, accent = sideColor(side))
                            }
                        }
                    }
                }
            }
            item(key = "screens") {
                Column {
                    for ((title, screens) in listOf(
                        "Ready-made screens on the business" to ScanRule.SCREENS - ScanRule.RECORD_SCREENS.toSet(),
                        "Screens on years and quarters of accounts" to ScanRule.RECORD_SCREENS,
                    )) {
                        Text(title, style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = Modifier.padding(start = ScreenGutter + 2.dp, top = 6.dp))
                        ChipStrip {
                            for (rule in screens) {
                                NfChip(chip(rule), selected = rule.id == state.selectedId, onClick = { onSelectRule(rule.id) }, count = results.hits[rule.id]?.size)
                            }
                        }
                    }
                }
            }
            state.selected?.let { rule ->
                item(key = "rule-detail") {
                    Column(Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp)) {
                        if (rule.note.isNotEmpty()) Text(rule.note, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 4.dp))
                        Text(rule.description, style = MaterialTheme.typography.bodySmall, color = Chalk500)
                        if (rule.id in results.ran) {
                            results.sessionNote(state.offline)?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = Chalk500)
                            }
                            val note = results.checkedNote(rule)
                            if (note != null) {
                                Text(
                                    note,
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                        if (state.loading.affects(rule)) {
                            Text("Still loading, so these numbers can change.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        noteAtSwitch(rule, alertUse.copy(entry = alerting(rule.id)))?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Chalk500) }
                        if (state.namedId == null) {
                            ScanAlertSwitch(rule, state.settings, state.list, state.alert, onSetAlert, onRemoveAlert, onLoadRest, onOpenFeeds)
                        } else {
                            Text("Alerts are set on Followed, an index or all NSE stocks, not on your own lists.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
                        }
                        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (rule.custom) {
                                TonalButton("Edit", { editing = ScanEdit.of(rule) })
                                TonalButton("Rename", { renaming = rule.id; newName = rule.name })
                                TonalButton("Duplicate", {
                                    onDuplicatePipe(rule.id)?.let { copy ->
                                        val note = if (copy.unreadable != null) "" else " " + scanAlertNote(copy, alertUse, where = false)
                                        val alone = if (alerting(rule.id)) " The copy has no alert." else ""
                                        undo.offer("Copy saved.$alone$note", stays = true) {
                                            onRemovePipe(copy.id)
                                            onSelectRule(rule.id)
                                        }
                                    }
                                })
                                TonalButton(
                                    "Delete",
                                    {
                                        val position = state.settings.custom.indexOfFirst { it.id == rule.id }
                                        val had = if (alerting(rule.id)) " and its alert" else ""
                                        onRemovePipe(rule.id)
                                        undo.offer("Deleted ${rule.name}$had", stays = true) { onRestorePipe(rule, position) }
                                    },
                                    contentColor = QuoteDown,
                                )
                            } else {
                                TonalButton("Change the limits", { editing = ScanEdit.copy(rule) })
                            }
                            pinAction(HomePin.Scan(rule.id))?.let { TonalButton(it.label, it.toggle) }
                        }
                    }
                }
                if (!rule.onlyToday) item(key = "backtest") { BacktestCard(state.backtest?.takeIf { it.rule == rule }, state.backtestProblem) }
                state.liveRecords.firstOrNull { it.ruleId == state.selectedId }?.let { live ->
                    item(key = "live-record") { LiveRecordCard(live) }
                }
            }
            val hits = state.selectedHits
            state.selected?.let { rule -> item(key = "hits-title") { SectionTitle(rule.name, count = hits.size.takeIf { rule.id in results.ran }) } }
            if (!results.loaded) {
                item(key = "hits-loading") { Note("Reading the bars on the phone…") }
            } else if (hits.isEmpty()) {
                item(key = "hits-empty") {
                    Note(
                        results.problem ?: if (results.withHistory == 0 && state.selected?.accountsOnly != true) {
                            "No daily history on the phone yet. Bars are fetched from Zerodha when you are " +
                                "signed in, otherwise from NSE, a few names per sync."
                        } else {
                            state.selected?.let(results::emptyNote) ?: "Nothing matches."
                        },
                    )
                }
            }
            if (hits.isNotEmpty()) {
                item(key = "hits-view") {
                    SegmentedControl(
                        listOf("Cards", "Table"), if (choices.table) 1 else 0, { onSetTable(it == 1) },
                        Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp), height = 48.dp,
                    )
                }
            }
            if (choices.table && hits.isNotEmpty()) {
                scanTableItems(hitsTable, choices, grouped, state, onGroup, onSort, onOpenSymbol)
            } else {
                items(hits, key = { "hit:${it.symbol}" }) { hit ->
                    HitRow(
                        hit = hit,
                        session = results.sessionMillis.takeIf { hit.symbol !in results.paged },
                        followed = hit.symbol in state.followed,
                        headline = state.headlines[hit.symbol]?.title,
                        onClick = { onOpenSymbol(hit.symbol) },
                    )
                }
            }

            state.selected?.let { rule -> item(key = "why") { WhyCard(rule, onExplain) } }

            state.movers?.let { movers ->
                item(key = "market-title") { SectionTitle("${movers.index} today", count = movers.constituents) }
                item(key = "market") {
                    MarketCard(movers, moverTab, { moverTab = it }, onOpenSymbol)
                }
            }

            item(key = "news-title") {
                SectionTitle("Moving on news", count = state.newsMovers.size)
            }
            item(key = "news-filter") {
                ChipStrip {
                    NfChip("All", selected = toneFilter == null, onClick = { toneFilter = null })
                    NfChip("Positive", selected = toneFilter == Tone.POSITIVE, onClick = { toneFilter = Tone.POSITIVE }, accent = QuoteUp)
                    NfChip("Negative", selected = toneFilter == Tone.NEGATIVE, onClick = { toneFilter = Tone.NEGATIVE }, accent = QuoteDown)
                }
            }
            val news = state.newsMovers.filter { toneFilter == null || it.tone == toneFilter }
            if (news.isEmpty()) {
                item(key = "news-empty") {
                    Note(
                        "No name in the news is trading at ${"%.1f".format(Locale.US, com.abhinavxt.newsforge.core.scan.NewsMovers.MIN_RATIO)}× " +
                            "its normal volume right now. Volume baselines need a few sessions of the app running.",
                    )
                }
            }
            items(news, key = { "news:${it.symbol}" }) { mover ->
                NewsMoverRow(mover, state.nowMillis) { onOpenSymbol(mover.symbol) }
            }

            item(key = "options-title") { SectionTitle("Index options") }
            item(key = "options") {
                OptionsCard(
                    symbol = state.optionsSymbol,
                    chain = state.options,
                    loading = state.optionsLoading,
                    failed = state.optionsFailed,
                    onLoad = onLoadOptions,
                )
            }

            if (alerts.isNotEmpty()) {
                item(key = "alerts-title") { SectionTitle("Scan alerts", count = alerts.size) }
                item(key = "alerts") { ScanAlertList(alerts, onRemoveAlert) }
            }

            item(key = "digest-title") { SectionTitle("Digests") }
            item(key = "digests") {
                AlertHealthLine()
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                    SwitchRow("Set-ups before the open (08:30)", state.settings.morningDigest, onSetMorningDigest)
                    SwitchRow("Results after the close (17:00)", state.settings.closeDigest, onSetCloseDigest)
                    SwitchRow("Paper trade every new bullish hit", state.settings.paperTrade, onSetPaperTrade)
                    Text(
                        "Trading days, on the ready-made pipes and any you build, for the names above. Paper trades are ₹25,000 each with a trailing stop; read them under Paper trading, Scans.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Chalk500,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }

    TableDialogs(hitsTable, choices, onSetColumns)

    renaming?.let { id ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename scan") },
            text = {
                OutlinedTextField(value = newName, onValueChange = { newName = it.take(ScanPreferences.MAX_NAME) }, label = { Text("Name") }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = { onRenamePipe(id, newName); renaming = null }, enabled = newName.isNotBlank()) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
}

/** Why a stock is, or is not, on the selected scan's list. */
@Composable
private fun WhyCard(rule: ScanRule, onExplain: suspend (ScanRule, String) -> List<Formula.Reading>?) {
    var symbol by rememberSaveable { mutableStateOf("") }
    var asked by remember(rule.id) { mutableStateOf<String?>(null) }
    // Null while it is being worked out.
    val answer by produceState<Result<List<Formula.Reading>?>?>(null, rule, asked) {
        value = null
        value = asked?.let {
            try { Result.success(onExplain(rule, it)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
        }
    }
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        Text("Why isn't a stock here?", style = MaterialTheme.typography.titleSmall)
        SymbolField(symbol, { symbol = it }, "Stock", Modifier.padding(top = 4.dp))
        TonalButton("Check it", { asked = symbol.trim().uppercase() }, Modifier.fillMaxWidth().padding(top = 6.dp), enabled = symbol.isNotBlank())
        val name = asked ?: return@NfCard
        val readings = answer?.getOrNull()
        when {
            answer == null -> Text("Checking $name…", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
            readings == null -> Text((answer?.exceptionOrNull() as? com.abhinavxt.newsforge.data.NotEnoughMemory)?.message ?: "No prices for $name could be read. Check the symbol, or try again in a minute.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
            else -> {
                Text(
                    if (readings.all { it.holds == true }) "$name passes every part. If it isn't listed, it is outside the stocks scanned or below the “top” cut."
                    else "$name fails ${readings.count { it.holds != true }} of ${readings.size}.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 6.dp),
                )
                readings.forEach { r ->
                    Text(
                        (when (r.holds) { true -> "✓ "; false -> "✗ "; null -> "? " }) + r.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = when (r.holds) { true -> QuoteUp; false -> QuoteDown; null -> Chalk500 },
                    )
                    Text(r.values + if (r.holds == null) " (not enough is known to say)" else "", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(bottom = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = Chalk500,
        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp),
    )
}

private fun sideColor(side: ScanSide): Color? = when (side) {
    ScanSide.BULL -> QuoteUp
    ScanSide.BEAR -> QuoteDown
    ScanSide.NEUTRAL -> null
}

private fun arrow(side: ScanSide): String = when (side) {
    ScanSide.BULL -> "▲"
    ScanSide.BEAR -> "▼"
    ScanSide.NEUTRAL -> "◆"
}

@Composable
private fun MarketCard(
    movers: MarketMovers,
    tab: Int,
    onTab: (Int) -> Unit,
    onOpenSymbol: (String) -> Unit,
) {
    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
        StatStrip(
            listOf(
                Stat("52w highs", movers.newHighs.size.toString(), color = QuoteUp),
                Stat("52w lows", movers.newLows.size.toString(), color = QuoteDown),
                Stat("Up 5 %+", movers.gainers.size.toString(), color = QuoteUp),
                Stat("Down 5 %+", movers.losers.size.toString(), color = QuoteDown),
            ),
        )
        val tabs = listOf("▲ Highs", "▼ Lows", "Gainers", "Losers", "Near high", "Leaders", "Laggards")
        ChipStrip(Modifier.padding(vertical = 8.dp)) {
            tabs.forEachIndexed { index, label -> NfChip(label, selected = tab == index, onClick = { onTab(index) }) }
        }
        val list = when (tab) {
            0 -> movers.newHighs
            1 -> movers.newLows
            2 -> movers.gainers
            3 -> movers.losers
            4 -> movers.nearHighs
            5 -> movers.leaders
            else -> movers.laggards
        }
        if (tab >= 5) {
            Text(
                movers.indexChangePercent?.let { "Against ${movers.index} at %+.2f%%; points ahead or behind.".format(Locale.US, it) }
                    ?: "Index move unknown; ranked by the day's move.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
            )
        }
        if (list.isEmpty()) {
            Text("None today.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
        }
        for (mover in list.take(10)) {
            MoverRow(mover, relative = if (tab >= 5) movers.relative(mover) else null) { onOpenSymbol(mover.symbol) }
        }
    }
}

@Composable
private fun MoverRow(mover: Mover, relative: Double? = null, onClick: () -> Unit) {
    NameAndPrice(
        Modifier
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp),
        name = { Text(mover.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) },
    ) {
        Text("%,.2f".format(Locale.US, mover.last), style = NumStyle, modifier = Modifier.padding(end = 4.dp))
        relative?.let {
            Text(
                "%+.1f pts".format(Locale.US, it),
                style = NumStyle,
                color = if (it >= 0) QuoteUp else QuoteDown,
                modifier = Modifier.padding(end = 4.dp),
            )
        }
        Delta(mover.changePercent)
    }
}

/** A stock's name on the left and its figures on the right; where large text leaves no room, the figures go below. */
@Composable
private fun NameAndPrice(
    modifier: Modifier = Modifier,
    name: @Composable () -> Unit,
    figures: @Composable () -> Unit,
) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        FlowRow(Modifier.padding(end = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) { name() }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) { figures() }
    }
}

@Composable
private fun NewsMoverRow(mover: NewsMover, nowMillis: Long, onClick: () -> Unit) {
    NfCard(
        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
        onClick = onClick,
        contentPadding = PaddingValues(12.dp),
    ) {
        NameAndPrice(
            name = {
                Text(mover.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Pill("Vol ${"%.1f".format(Locale.US, mover.relativeVolume)}×", CatPolicy, monospace = true)
                val (label, color) = when (mover.tone) {
                    Tone.POSITIVE -> "▲ Positive" to QuoteUp
                    Tone.NEGATIVE -> "▼ Negative" to QuoteDown
                    Tone.NEUTRAL -> "Neutral" to Chalk500
                }
                Pill(label, color)
            },
        ) {
            mover.changePercent?.let { Delta(it) }
        }
        Text(
            mover.headline,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            RelativeTime.ago(mover.publishedAt, nowMillis),
            style = MaterialTheme.typography.labelSmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * The selected rule's paper record: the hits the app announced, priced from the moment it
 * announced them. Next to the backtest so the two can disagree in plain sight.
 */
@Composable
private fun LiveRecordCard(record: com.abhinavxt.newsforge.core.scan.LiveRecord) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), contentPadding = PaddingValues(14.dp)) {
        Eyebrow("Live record · ${record.signals} signals announced")
        val stats = com.abhinavxt.newsforge.core.scan.SignalTracker.HORIZONS.mapNotNull { h ->
            record.byHorizon[h]?.let { (average, right) ->
                Stat(
                    label = if (h == 0) "Same close" else "+$h d",
                    value = "%+.1f%%".format(Locale.US, average),
                    caption = "%.0f%% right".format(Locale.US, right * 100),
                    color = if (average >= 0) QuoteUp else QuoteDown,
                )
            }
        }
        if (stats.isEmpty()) {
            Text(
                "No closes since these signals yet.",
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 6.dp),
            )
        } else {
            StatStrip(stats, Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun BacktestCard(backtest: Backtest?, problem: String?) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), contentPadding = PaddingValues(14.dp)) {
        Eyebrow("Track record on the bars held")
        if (backtest == null || backtest.signals == 0) {
            Text(
                if (backtest == null) problem ?: "Working out its past signals…" else "No past signals in the history on the phone yet.",
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 6.dp),
            )
            return@NfCard
        }
        Text(
            "${backtest.signals} ${if (backtest.signals == 1) "signal" else "signals"} across " +
                "${backtest.symbols} ${if (backtest.symbols == 1) "stock" else "stocks"}. " +
                "\"Right\" means it moved the scan's way (${arrow(backtest.rule.side)}).",
            style = MaterialTheme.typography.bodySmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
        )
        val large = LocalDensity.current.fontScale > 1.15f
        for (stat in backtest.stats) {
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(if (large) 12.dp else 0.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                fun column(weight: Float) = if (large) Modifier else Modifier.weight(weight)
                Text(
                    "${stat.horizon} d".padStart(4),
                    style = NumStyle,
                    color = Chalk500,
                    modifier = column(0.8f),
                )
                Delta(stat.averagePercent, modifier = column(1f))
                Text(
                    "med ${"%+.1f".format(Locale.US, stat.medianPercent)}%",
                    style = NumStyle,
                    color = Chalk500,
                    modifier = column(1.2f),
                )
                Text(
                    "${(stat.hitRate * 100).toInt()}% right",
                    style = NumStyle,
                    modifier = column(1.2f),
                )
            }
        }
        Text(
            "Close to close, before costs. Past signals on a few names say little about the next one.",
            style = MaterialTheme.typography.labelSmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun HitRow(hit: ScanHit, session: Long?, followed: Boolean, headline: String?, onClick: () -> Unit) {
    NfCard(
        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
        onClick = onClick,
        contentPadding = PaddingValues(12.dp),
    ) {
        NameAndPrice(
            name = {
                Text(
                    hit.symbol,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (followed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                if (!hit.rule.onlyToday) Pill(
                    if (hit.fresh) "New ${ScanResults.date(hit.barMillis)}" else "Day ${hit.streak}" + if (hit.streak >= 99) "+" else "",
                    if (hit.fresh) MaterialTheme.colorScheme.primary else Chalk500,
                )
            },
        ) {
            Text("%,.2f".format(Locale.US, hit.close), style = NumStyle)
            hit.changePercent?.let { Delta(it) }
        }
        hit.figure?.let { Text(it, style = NumStyle, modifier = Modifier.align(Alignment.End).padding(top = 2.dp)) }
        // Stocks can be a session ahead of the list, or for the plain scans behind it.
        val other = session?.let { ScanResults.date(hit.barMillis).takeIf { own -> own != ScanResults.date(session) } }
        listOfNotNull(other?.let { "Prices of $it" }, EventGaps.UNCHECKED.replaceFirstChar(Char::uppercase).takeIf { hit.bonusUnchecked }).takeIf { it.isNotEmpty() }?.let {
            Text(it.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp))
        }
        headline?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun OptionsCard(
    symbol: String,
    chain: OptionChainSummary?,
    loading: Boolean,
    failed: Boolean,
    onLoad: (String) -> Unit,
) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), contentPadding = PaddingValues(14.dp)) {
        ChipStrip {
            for (s in ScansUiState.OPTION_SYMBOLS) NfChip(s, selected = s == symbol, onClick = { onLoad(s) })
        }
        when {
            loading -> Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("  Reading the chain from NSE…", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            }
            chain != null -> Column(Modifier.padding(top = 8.dp)) {
                Eyebrow("Expiry ${chain.expiry}")
                chain.underlying?.let { KeyValue("Underlying", "%,.2f".format(Locale.US, it)) }
                chain.putCallRatio?.let { pcr ->
                    KeyValue(
                        "Put/call ratio (OI)",
                        "%.2f".format(Locale.US, pcr) + when {
                            pcr >= 1.2 -> " · put-heavy"
                            pcr <= 0.8 -> " · call-heavy"
                            else -> ""
                        },
                    )
                }
                chain.maxPain?.let { KeyValue("Max pain", "%,.0f".format(Locale.US, it)) }
                if (chain.callWalls.isNotEmpty()) {
                    KeyValue("Call OI walls", chain.callWalls.joinToString { "%,.0f".format(Locale.US, it.strike) }, valueColor = QuoteDown)
                }
                if (chain.putWalls.isNotEmpty()) {
                    KeyValue("Put OI walls", chain.putWalls.joinToString { "%,.0f".format(Locale.US, it.strike) }, valueColor = QuoteUp)
                }
                TonalButton("Refresh", onClick = { onLoad(symbol) }, modifier = Modifier.padding(top = 8.dp))
            }
            else -> Column(Modifier.padding(top = 8.dp)) {
                Text(
                    if (failed) {
                        "NSE did not return a chain. It refuses some networks and phones; try again later."
                    } else {
                        "Put/call ratio, max pain and the biggest open-interest strikes for the nearest expiry."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                )
                TonalButton("Load $symbol chain", onClick = { onLoad(symbol) }, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}
