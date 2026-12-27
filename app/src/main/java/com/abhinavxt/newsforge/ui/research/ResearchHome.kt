package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.notify.AlertHealth
import com.abhinavxt.newsforge.core.research.HomeSection
import com.abhinavxt.newsforge.core.research.ResearchHome
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.components.Undo
import com.abhinavxt.newsforge.ui.components.UndoHost
import com.abhinavxt.newsforge.ui.components.rememberUndo
import com.abhinavxt.newsforge.ui.feed.SearchField
import com.abhinavxt.newsforge.ui.nav.Detail
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import com.abhinavxt.newsforge.ui.tools.Tool
import com.abhinavxt.newsforge.ui.tools.ToolRow
import com.abhinavxt.newsforge.work.watchedStocks
import java.util.Locale

/**
 * The research home: search, then what the reader has here already, then the other research pages.
 * Opening it asks no site for anything: every block reads what is on the phone, and a block with nothing
 * in it is left out.
 */
@Composable
fun ResearchScreen(
    app: AppContainer,
    state: ResearchUiState,
    tuning: com.abhinavxt.newsforge.data.StrengthTuning,
    onQueryChange: (String) -> Unit,
    onOpen: (Detail) -> Unit,
    onScoreMarket: () -> Unit,
    onBack: () -> Unit,
) {
    // Above the wait below, so that the place in the list outlives it.
    val list = rememberLazyListState()
    val undo = rememberUndo()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(title = "Research", subtitle = "Any NSE stock, from public sources", subtitleLines = 2, onBack = onBack)
            SearchPane(state, onQueryChange, { onOpen(Detail.Symbol(it)) }) {
                Home(app, state.finds, tuning, list, undo, onOpen, onScoreMarket)
            }
        }
        Box(Modifier.align(Alignment.BottomCenter)) { UndoHost(undo) }
    }
}

@Composable
private fun Home(
    app: AppContainer,
    finds: Finds,
    tuning: com.abhinavxt.newsforge.data.StrengthTuning,
    list: LazyListState,
    undo: Undo,
    onOpen: (Detail) -> Unit,
    onScoreMarket: () -> Unit,
) {
    val recent by app.appearancePreferences.recentStocks.collectAsStateWithLifecycle()
    val bands by produceState(emptyMap<String, Verdict>(), recent) { value = app.strengthRepository.bands(recent) }

    val book by app.researchChangeRepository.book.collectAsStateWithLifecycle()
    val loaded by produceState(false) {
        app.researchChangeRepository.load()
        value = true
    }
    val watched by remember { watchedStocks(app) }.collectAsStateWithLifecycle(null)

    val records by app.researchNoteRepository.records.collectAsStateWithLifecycle()
    val holdings by app.holdingsRepository.holdings.collectAsStateWithLifecycle()
    val drafts = app.researchNoteRepository.drafts()
    val saved = remember(records, holdings) { app.researchNoteRepository.all() }
    val scans by app.scanPreferences.settings.collectAsStateWithLifecycle()
    val alerting = scans.activeAlerts().mapTo(HashSet()) { it.first.id }
    // What would keep every scan alert from arriving. Read again on coming back, most of it being set outside.
    val alertsOn by app.alertPreferences.enabledState.collectAsStateWithLifecycle()
    var silence by remember { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(alertsOn) {
        silence = AlertHealth.scanSilence(app.notifier.hasPermission(), alertsOn, app.notifier.scanAlertsBlocked())
        onPauseOrDispose { }
    }

    // Waited for, or a list that is shorter for a moment loses its place.
    val mine = watched?.all ?: return
    if (!loaded) return
    val sections = ResearchHome.sections(
        recent, book.changes, mine,
        saved + (drafts - saved.map { it.symbol }.toSet()).sorted().map(app.researchNoteRepository::note),
        drafts, app.researchNoteRepository::writtenAt,
        scans.custom, finds.scored, finds.left != null,
    )

    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 96.dp)) {
        for (section in sections) when (section) {
            HomeSection.NewLine -> item("new") {
                Text(
                    "Stocks you open, changes at the ones you follow, your notes and saved scans will appear here.",
                    style = MaterialTheme.typography.bodyMedium, color = Chalk500,
                    modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp),
                )
            }
            is HomeSection.Recent -> {
                item("recent-title") {
                    Title("Recent stocks") {
                        TextButton(onClick = {
                            val cleared = app.appearancePreferences.clearRecentStocks()
                            undo.offer("Recent stocks cleared") {
                                app.appearancePreferences.restoreRecentStocks(cleared)
                                // Else the list keeps its top line, and what came back is above it, unseen.
                                list.requestScrollToItem(0)
                            }
                        }) { Text("Clear") }
                    }
                }
                item("recent") {
                    FlowRow(Modifier.padding(horizontal = ScreenGutter), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        section.symbols.forEach { symbol ->
                            val band = bands[symbol]?.let { " · ${it.label}" }.orEmpty()
                            NfChip(symbol + band, selected = false, onClick = { onOpen(Detail.Symbol(symbol)) }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                    }
                }
            }
            is HomeSection.Changes -> {
                item("changes-title") { Title("What changed") }
                items(section.changes.size, key = { "change-$it" }) { ChangeCard(section.changes[it]) { symbol, tab -> onOpen(Detail.Symbol(symbol, tab)) } }
                item("changes-all") { SeeAll("See all changes") { onOpen(Detail.Changes) } }
            }
            is HomeSection.Notes -> {
                item("notes-title") { Title("My notes") }
                items(section.notes, key = { "note-" + it.symbol }) { note ->
                    Column { NoteRow(note, note.symbol in drafts, { onOpen(Detail.Note(it)) }, { onOpen(Detail.Symbol(it)) }, textLines = 2) }
                }
                item("notes-all") { SeeAll("See all notes") { onOpen(Detail.Notes) } }
            }
            is HomeSection.Scans -> {
                item("scans-title") { Title("Saved scans") }
                items(section.rules, key = { "scan-" + it.id }) { rule ->
                    ScanRow(rule.name, rule.id in alerting, silence) { onOpen(Detail.Scans(rule.id)) }
                }
                item("scans-all") { SeeAll("See all scans") { onOpen(Detail.Scans()) } }
            }
            HomeSection.Scores -> findsItems(finds, tuning, { onOpen(Detail.Symbol(it)) }, { onOpen(Detail.Rankings) }, onScoreMarket)
            HomeSection.ScoreStart -> item("score") {
                Column(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("After each close the app scores the Nifty 200 by itself and lists the best here. Nothing is scored yet.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
                    TonalButton("Score the Nifty 200 now", onScoreMarket, Modifier.fillMaxWidth(), icon = R.drawable.ic_refresh)
                }
            }
            HomeSection.More -> {
                item("more-title") { Title("More research") }
                items(ROWS, key = { "tool-" + it.first.name }) { (tool, detail) -> ToolRow(tool) { onOpen(detail) } }
            }
        }
    }
}

/** A saved scan. With an alert that cannot arrive, the row says why and its bell is struck through. */
@Composable
private fun ScanRow(name: String, alerting: Boolean, silence: String?, onClick: () -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                if (alerting) Text(if (silence == null) "Alert on" else "Alert on, but it cannot ring. $silence", style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
            if (alerting) Icon(painterResource(if (silence == null) R.drawable.ic_bell else R.drawable.ic_bell_off), contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun Title(title: String, trailing: (@Composable () -> Unit)? = null) =
    SectionTitle(title, Modifier.semantics(mergeDescendants = true) { heading() }, trailing = trailing)

@Composable
private fun SeeAll(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.padding(horizontal = ScreenGutter).heightIn(min = 48.dp)) { Text(label) }
}

@Composable
private fun SearchPane(
    state: ResearchUiState,
    onQueryChange: (String) -> Unit,
    onOpen: (String) -> Unit,
    home: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = ScreenGutter)) {
            SearchField(state.query, onQueryChange, placeholder = "Search a company or ticker", autoFocus = false)
        }
        // A fixed slot, so the bar coming and going between keystrokes never shifts the
        // results under the reader's finger.
        Box(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp).height(4.dp)) {
            if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (state.query.isBlank()) {
            home()
            return
        }
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            items(state.matches, key = { it.symbol }) { match ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpen(match.symbol) }
                        .padding(horizontal = ScreenGutter + 2.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(match.symbol, style = NumStyle, fontWeight = FontWeight.Bold, modifier = Modifier.width(110.dp))
                    Text(
                        match.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.matches.isEmpty() && !state.searching && state.query.trim().length >= 2) {
                item {
                    Text(
                        "No company matches. Try the NSE ticker.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Chalk500,
                        modifier = Modifier.padding(ScreenGutter),
                    )
                }
            }
        }
    }
}

/** What the app found by itself: the best scores in the Nifty 200, and how such calls have done. */
private fun LazyListScope.findsItems(
    finds: Finds,
    tuning: com.abhinavxt.newsforge.data.StrengthTuning,
    onOpen: (String) -> Unit,
    onOpenRankings: () -> Unit,
    onScoreMarket: () -> Unit,
) {
    item("title") { SectionTitle("Good scores right now", Modifier.semantics(mergeDescendants = true) { heading() }, count = finds.picks.size.takeIf { it > 0 }, accent = QuoteUp) }
    item("about") {
        Column(Modifier.padding(horizontal = ScreenGutter + 2.dp)) {
            Text(
                when {
                    finds.scored == 0 -> "Scoring now."
                    finds.picks.isEmpty() -> "None of the ${finds.scored} stocks scored clears a favourable score. Waiting is a position too."
                    else -> "The best of ${finds.scored} stocks scored from the Nifty 200. A shortlist to research, not advice."
                },
                style = MaterialTheme.typography.bodySmall, color = Chalk500,
            )
            val (right, wrong) = listOf(Verdict.STRONG, Verdict.FAVOURABLE).mapNotNull { tuning.record[it] }
                .fold(0 to 0) { sum, r -> sum.first + r.first to sum.second + r.second }
            Text(
                if (right + wrong > 0) {
                    "Track record: %d of %d earlier good scores beat the Nifty over the next five sessions.".format(Locale.US, right, right + wrong)
                } else {
                    "Track record: none yet. Each score is checked against the Nifty five sessions later, and the weights learn from it."
                },
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
        }
    }
    items(finds.picks, key = { it.symbol }) { s ->
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpen(s.symbol) }, rail = verdictColor(s.verdict)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.symbol, style = NumStyle, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("${s.score} ${s.verdict.label}", style = NumStyle, fontWeight = FontWeight.Bold, color = verdictColor(s.verdict))
            }
            s.topFor?.let { Text("▲ $it", style = MaterialTheme.typography.bodySmall) }
            s.topAgainst?.let { Text("▼ $it", style = MaterialTheme.typography.bodySmall, color = Chalk500) }
        }
    }
    item("actions") {
        Column(Modifier.padding(horizontal = ScreenGutter, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (finds.left != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    if (finds.left > 0) "Scoring the Nifty 200: ${finds.left} to go" else "Scoring the Nifty 200…",
                    style = MaterialTheme.typography.labelSmall, color = Chalk500,
                )
            } else {
                TonalButton("Score the Nifty 200 now", onScoreMarket, Modifier.fillMaxWidth(), icon = R.drawable.ic_refresh)
            }
            TonalButton("Full rankings", onOpenRankings, Modifier.fillMaxWidth(), icon = R.drawable.ic_rank)
        }
    }
}

private val ROWS = listOf(
    Tool.STRENGTH to Detail.Rankings,
    Tool.COMPARE to Detail.Compare(),
    Tool.INVESTORS to Detail.Investors,
    Tool.VALUE to Detail.Value,
    Tool.ASK to Detail.Ask,
)
