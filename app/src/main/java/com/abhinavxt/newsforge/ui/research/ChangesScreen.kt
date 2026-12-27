package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.ChangeKind
import com.abhinavxt.newsforge.core.research.ResearchChange
import com.abhinavxt.newsforge.core.research.ResearchChanges
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.work.PagesRead
import com.abhinavxt.newsforge.work.readState
import com.abhinavxt.newsforge.work.watchedStocks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class ChangeFilter(val label: String, val kinds: Set<ChangeKind>, val none: String) {
    ALL("All", ChangeKind.entries.toSet(), "Nothing has changed"),
    SCORE("Score", setOf(ChangeKind.SCORE), "No score has changed band"),
    RESULTS("Results", setOf(ChangeKind.RESULTS), "No new results"),
    OWNERS("Owners", setOf(ChangeKind.PROMOTERS, ChangeKind.INVESTORS), "No change in owners"),
    VALUE("Value", setOf(ChangeKind.VALUE), "No price has crossed fair value"),
}

/** The stock page's Score and Company tabs. */
private const val SCORE_TAB = 2
private const val COMPANY_TAB = 4

private val DAY = DateTimeFormatter.ofPattern("EEEE, d MMM", Locale.US)
private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.US)
private val TIME = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.US)

private fun at(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE)

/** What changed at the followed and held stocks since the app last looked, newest first. */
@Composable
fun ChangesScreen(app: AppContainer, onOpen: (String, Int?) -> Unit, onBack: () -> Unit) {
    val book by app.researchChangeRepository.book.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { app.researchChangeRepository.load() }
    val watched by remember { watchedStocks(app) }.collectAsStateWithLifecycle(null)
    val written by app.researchRepository.written.collectAsStateWithLifecycle()
    // Which pages have been read lately; null until looked up.
    val pages by produceState<PagesRead?>(null, watched, written) {
        val all = watched?.all ?: return@produceState
        value = withContext(Dispatchers.IO) { readState(app.researchRepository, all, System.currentTimeMillis()) }
    }
    var held by rememberSaveable { mutableIntStateOf(0) }
    var filter by rememberSaveable { mutableStateOf(ChangeFilter.ALL) }
    var showUnread by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "What changed", onBack = onBack) },
    ) { padding ->
        val now = watched ?: return@Scaffold
        // Waited for, or the list keeps its place below the top line when that arrives.
        val state = pages ?: return@Scaffold
        val missing = state.unread
        val mine = if (held == 0) now.followed else now.held
        val shown = book.changes.filter { it.symbol in mine && it.kind in filter.kinds }
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "read") {
                val total = now.all.size
                Column(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                    Text(
                        if (total == 0) {
                            "Follow a stock or add a holding, and its changes will be listed here."
                        } else {
                            "Watching $total ${if (total == 1) "stock" else "stocks"}. Company pages are read when you open a stock, " +
                                "and sometimes for alerts and scores: ${state.read} read in the last 7 days." +
                                when (state.withoutAccounts) {
                                    0 -> ""
                                    1 -> " 1 is a fund or the like, with no accounts to read."
                                    else -> " ${state.withoutAccounts} are funds or the like, with no accounts to read."
                                }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (missing.isNotEmpty()) {
                        Text(
                            (if (showUnread) "Hide " else "See ") + if (missing.size == 1) "the one not read lately" else "the ${missing.size} not read lately",
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth().clickable { showUnread = !showUnread }.padding(vertical = 12.dp),
                        )
                    }
                }
            }
            if (showUnread) {
                items(missing, key = { "unread-$it" }) { symbol ->
                    Text(
                        "$symbol: open to read its page", style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().clickable { onOpen(symbol, null) }.padding(horizontal = ScreenGutter, vertical = 14.dp),
                    )
                }
            }
            item(key = "filters") {
                SegmentedControl(listOf("Followed", "Held"), held, { held = it }, Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp))
                ChipStrip { ChangeFilter.entries.forEach { NfChip(it.label, selected = it == filter, onClick = { filter = it }) } }
            }
            if (shown.isEmpty()) {
                val since = ResearchChanges.since(book.memory, mine, System.currentTimeMillis())
                item(key = "none") {
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = ScreenGutter, vertical = 24.dp)) {
                        Text(
                            when {
                                mine.isEmpty() -> "You have no ${if (held == 0) "followed" else "held"} stocks"
                                since == null -> "Nothing to compare yet"
                                else -> "${filter.none} since ${SHORT.format(at(since))}"
                            },
                            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                        )
                        if (mine.isNotEmpty()) Text(if (since == null) "Open a stock to read its page." else "This covers only what the app has read.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
                    }
                }
            }
            shown.groupBy { at(it.seenAtMillis).toLocalDate() }.forEach { (day, changes) ->
                item(key = "day-$day") { SectionTitle("Seen ${DAY.format(day)}", Modifier.semantics(mergeDescendants = true) { heading() }) }
                items(changes) { change -> ChangeCard(change, onOpen) }
            }
        }
    }
}

/** One change, here and on the research home. */
@Composable
internal fun ChangeCard(change: ResearchChange, onOpen: (String, Int?) -> Unit) {
    NfCard(
        Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
        onClick = { onOpen(change.symbol, if (change.kind == ChangeKind.SCORE) SCORE_TAB else COMPANY_TAB) },
    ) {
        Text(change.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(change.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp))
        Text("Seen ${TIME.format(at(change.seenAtMillis))}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
    }
}
