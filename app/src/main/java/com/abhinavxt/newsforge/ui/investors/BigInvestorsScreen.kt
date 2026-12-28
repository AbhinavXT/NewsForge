package com.abhinavxt.newsforge.ui.investors

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.research.HolderChange
import com.abhinavxt.newsforge.core.research.HolderIndex
import com.abhinavxt.newsforge.core.research.Investor
import com.abhinavxt.newsforge.core.research.Position
import com.abhinavxt.newsforge.core.research.QuarterHolders
import com.abhinavxt.newsforge.core.research.Shareholders
import com.abhinavxt.newsforge.data.FollowedInvestors
import com.abhinavxt.newsforge.data.HolderScan
import com.abhinavxt.newsforge.data.ShareholderRepository
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext

/** What well-known investors own, from the filings that name every holder of 1% or more, and what each changed in the quarter. */
@Composable
fun BigInvestorsScreen(
    repository: ShareholderRepository,
    followed: FollowedInvestors,
    nifty500: suspend () -> Collection<String>,
    onOpenSymbol: (String) -> Unit,
    onBack: () -> Unit,
) {
    val book by repository.book.collectAsStateWithLifecycle()
    val scan by repository.scan.collectAsStateWithLifecycle()
    val names by followed.names.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var unsaved by remember { mutableStateOf(false) }
    var all by rememberSaveable { mutableStateOf(false) }
    var changedOnly by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { repository.load() }
    // A scan adds a filing a second or so, and what follows goes through every holder of every company.
    val settled by remember(repository) { repository.book.paced(REBUILD_MS) { repository.scan.value.running } }
        .collectAsStateWithLifecycle(remember(repository) { repository.book.value })
    // Off the main thread.
    val index by produceState<HolderIndex?>(null, settled) {
        value = withContext(Dispatchers.Default) { HolderIndex.of(settled) { ensureActive() } }
    }
    val held by produceState(emptyList<Pair<Investor, List<Position>>>(), settled, names) {
        value = withContext(Dispatchers.Default) { investorsHeld(names, settled) { ensureActive() } }
    }
    val follow = { name: String, on: Boolean -> unsaved = !(if (on) followed.follow(name) else followed.unfollow(name)) }

    val lacking = remember(book, scan.running) { repository.lackingPrevious(book).size }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "Big investors", subtitle = "What they own, and what changed in the quarter", onBack = onBack) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "scan") { ScanCard(scan, book.size, names.isNotEmpty(), all, { all = it }, { repository.start(if (all) null else nifty500) }, repository::stop) }
            if (lacking > 0 && !scan.running) item(key = "previous") { PreviousCard(lacking, repository::startPrevious) }
            if (unsaved) item(key = "unsaved") {
                Text("That could not be saved on this phone.", style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp))
            }
            if (book.isNotEmpty()) holderSearch(index, query, { query = it }, names, follow)
            if (book.isEmpty() && names.isEmpty()) return@LazyColumn
            if (held.isEmpty()) return@LazyColumn
            item(key = "filter") {
                ChipStrip {
                    NfChip("All holdings", selected = !changedOnly, onClick = { changedOnly = false })
                    NfChip("Changed this quarter", selected = changedOnly, onClick = { changedOnly = true })
                }
            }
            val listed = if (changedOnly) held.filter { (_, positions) -> positions.any { it.change.direction != 0 } } else held
            if (listed.isEmpty()) item(key = "none") {
                Text("No changes found in the companies read so far.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 10.dp))
            }
            items(listed, key = { "${it.first.exact}:${it.first.name}" }) { (investor, positions) ->
                val shown = if (changedOnly) positions.filter { it.change.direction != 0 } else positions
                val key = "${investor.exact}:${investor.name}"
                InvestorCard(investor.name, positions, shown, open == key, { open = if (open == key) null else key }, onOpenSymbol, if (investor.exact) ({ follow(investor.name, false) }) else null)
            }
            item(key = "note") {
                Text(
                    "Filings name only holders of 1% or more, once a quarter, so smaller stakes and trades since then are not here. They give a name and nothing else: someone who shares the name would be counted too.",
                    style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun ScanCard(scan: HolderScan, read: Int, following: Boolean, all: Boolean, onAll: (Boolean) -> Unit, onStart: () -> Unit, onStop: () -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        when {
            scan.running && scan.total == 0 -> Text("Asking NSE for the list of filings…", style = MaterialTheme.typography.bodyMedium)
            scan.running -> {
                Text("Read ${scan.done} of ${scan.total} companies", style = MaterialTheme.typography.titleSmall)
                LinearProgressIndicator(progress = { scan.done.toFloat() / scan.total }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), trackColor = MaterialTheme.colorScheme.surfaceVariant)
                Text("Holdings appear below as they are found. You can leave this page; closing the app pauses it.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            }
            else -> {
                Text(if (read == 0) "Read the shareholding filings" else "$read companies read", style = MaterialTheme.typography.titleSmall)
                Text(
                    scanEstimate(all, following),
                    style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 2.dp),
                )
                Text("Each filing is read once and kept; after that only new quarters are fetched.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            }
        }
        scan.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 6.dp)) }
        if (scan.running) {
            TonalButton("Pause", onStop, Modifier.fillMaxWidth().padding(top = 8.dp))
        } else {
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                NfChip("Nifty 500", selected = !all, onClick = { onAll(false) })
                NfChip("Every company", selected = all, onClick = { onAll(true) })
            }
            TonalButton(if (read == 0) "Start reading" else "Check for new filings", onStart, Modifier.fillMaxWidth().padding(top = 8.dp))
        }
    }
}

@Composable
private fun PreviousCard(companies: Int, onRead: () -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        Text("Some holdings that ended may be missing", style = MaterialTheme.typography.titleSmall)
        Text(
            "Anyone no longer among holders of 1% in the latest quarter shows only if the quarter before is read. " +
                "For $companies ${if (companies == 1) "company" else "companies"} it has not been: about " +
                "${maxOf(1, companies / FILINGS_PER_MB)} MB and ${maxOf(1, (companies * SECONDS_PER_COMPANY + 59) / 60)} min.",
            style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 2.dp),
        )
        TonalButton("Read the quarter before", onRead, Modifier.fillMaxWidth().padding(top = 8.dp))
    }
}

@Composable
private fun InvestorCard(name: String, all: List<Position>, shown: List<Position>, open: Boolean, onToggle: () -> Unit, onOpenSymbol: (String) -> Unit, onUnfollow: (() -> Unit)?) {
    // A followed name opens even when it is found nowhere, to be able to stop following it.
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = onToggle.takeIf { all.isNotEmpty() || onUnfollow != null }) {
        val newest = all.maxOfOrNull { it.quarter }
        Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        if (onUnfollow != null) Text("Followed by you", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        Text(
            if (all.isEmpty()) "Not named in the companies read so far" else Shareholders.summary(all).joinToString(" · ") +
                if (open) " · quarter to ${QUARTER.format(newest)}" else " · tap to see",
            style = MaterialTheme.typography.bodySmall, color = Chalk500,
        )
        if (!open) return@NfCard
        shown.forEach { p -> HolderRow(p.symbol, if (p.quarter == newest) null else "Quarter to ${QUARTER.format(p.quarter)}", p.change) { onOpenSymbol(p.symbol) } }
        onUnfollow?.let { TonalButton("Stop following", it, Modifier.fillMaxWidth().padding(top = 8.dp)) }
    }
}

@Composable
private fun HolderRow(title: String, note: String?, change: HolderChange, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)).heightIn(min = 48.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500) }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(change.now?.let { "%.2f%%".format(Locale.US, it) } ?: "was %.2f%%".format(Locale.US, change.before), style = NumStyle)
            Text(
                change.word ?: if (change.beforeKnown) "No change" else "No earlier quarter",
                style = MaterialTheme.typography.labelSmall, color = when (change.direction) { 1 -> QuoteUp; -1 -> QuoteDown; else -> Chalk500 },
            )
        }
    }
}

/** On a company's page: everyone its filing names, against the quarter before. */
internal fun LazyListScope.namedHolderItems(quarters: List<QuarterHolders>, onNeeded: suspend () -> Unit) {
    item(key = "named-load") { LaunchedEffect(Unit) { onNeeded() } }
    val latest = quarters.maxByOrNull { it.quarter } ?: return
    val rows = Shareholders.changes(latest, Shareholders.previous(quarters, latest))
    if (rows.isEmpty()) return
    item(key = "named-title") { SectionTitle("Holders above 1%", count = rows.size, trailing = { Pill(QUARTER.format(latest.quarter), Chalk500) }) }
    item(key = "named") {
        var all by rememberSaveable { mutableStateOf(false) }
        NfCard(Modifier.padding(horizontal = ScreenGutter)) {
            (if (all) rows else rows.take(FIRST)).forEach { r ->
                val known = Shareholders.KNOWN.any { it.owns(r.name) }
                HolderRow(r.name, if (known) "Well-known investor" else if (r.promoter) "Promoter" else null, r)
            }
            if (rows.size > FIRST) androidx.compose.material3.TextButton(onClick = { all = !all }) { Text(if (all) "Show fewer" else "Show all ${rows.size}") }
        }
    }
}

/** Followed names first, then the known investors, who are left out until something is read. */
internal fun investorsHeld(names: List<String>, book: Map<String, List<QuarterHolders>>, onEach: () -> Unit = {}): List<Pair<Investor, List<Position>>> {
    fun of(investors: List<Investor>) = investors.map { onEach(); it to Shareholders.positions(it, book) }.sortedByDescending { it.second.size }
    return of(names.map(FollowedInvestors::investor)) + of(if (book.isEmpty()) emptyList() else Shareholders.KNOWN)
}

internal fun scanEstimate(all: Boolean, following: Boolean): String {
    val usual = if (all) "Every listed company: about 120 MB and an hour or more the first time." else "The Nifty 500: about 25 MB and a quarter of an hour the first time."
    return if (following) "$usual A little longer for followed names." else usual
}

/** At most one value each [millis] while [busy], always ending on the latest. An empty one does not hold up what follows. */
internal fun <K, V> Flow<Map<K, V>>.paced(millis: Long, busy: () -> Boolean): Flow<Map<K, V>> = conflate().transform {
    emit(it)
    if (it.isNotEmpty() && busy()) delay(millis)
}

private const val REBUILD_MS = 5_000L
private const val FIRST = 8
/** A filing is about 50 KB, so this many to a megabyte. */
private const val FILINGS_PER_MB = 20
/** A list and a filing each, one request a second. */
private const val SECONDS_PER_COMPANY = 2
internal val QUARTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
