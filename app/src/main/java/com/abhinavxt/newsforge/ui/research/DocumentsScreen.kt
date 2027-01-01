package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Document
import com.abhinavxt.newsforge.core.research.DocumentKind
import com.abhinavxt.newsforge.core.research.Documents
import com.abhinavxt.newsforge.core.research.SavedDocuments
import com.abhinavxt.newsforge.data.MarketExtrasRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.util.LocalOpenFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val READ_ON = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
private val SINCE = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)

/**
 * What a company has published: annual reports, call slides, transcripts and ratings from its saved
 * Screener.in page, and announcements asked of NSE when the screen opens.
 */
@Composable
fun DocumentsScreen(
    research: ResearchRepository,
    extras: MarketExtrasRepository,
    symbol: String,
    onBack: () -> Unit,
    onCompany: () -> Unit,
    /** The kind showing when the screen is first opened. */
    start: DocumentKind = DocumentKind.ANNUAL_REPORT,
) {
    val loaded by produceState<Result<SavedDocuments?>?>(null, symbol) {
        value = Result.success(withContext(Dispatchers.IO) { research.savedDocuments(symbol) })
    }
    var attempt by remember { mutableIntStateOf(0) }
    // Null while asking; a failure when NSE would not answer.
    // Asked only once the saved page is there to show them under.
    val hasPage = loaded?.getOrNull() != null
    val announced by produceState<Result<List<Document>>?>(null, symbol, attempt, hasPage) {
        value = null
        if (!hasPage) return@produceState
        value = extras.filings(symbol, HELD_MS)?.let { Result.success(withContext(Dispatchers.Default) { Documents.announcements(it) }) }
            ?: Result.failure(java.io.IOException())
    }
    var kind by rememberSaveable { mutableStateOf(start) }
    var query by rememberSaveable { mutableStateOf("") }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "Documents", subtitle = symbol, onBack = onBack) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            val page = loaded?.getOrNull()
            if (page == null) {
                val why = if (loaded == null) "Reading the saved page…"
                else "The page for $symbol is not saved on this phone. The Company tab reads it."
                Note(why)
                if (loaded != null) {
                    TextButton(onCompany, Modifier.padding(horizontal = ScreenGutter).heightIn(min = 48.dp)) { Text("Go to the Company tab") }
                }
                return@Column
            }
            ChipStrip {
                DocumentKind.entries.forEach {
                    val selected = it == kind
                    NfChip(it.label, selected, { kind = it }, Modifier.minimumInteractiveComponentSize().semantics { this.selected = selected })
                }
            }
            // Not in the list: one this short would lose the place kept in it while a PDF was open.
            if (kind == DocumentKind.ANNOUNCEMENT && announced == null) {
                Note("Asking NSE…")
                return@Column
            }
            key(kind) {
                LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    item {
                        Text(
                            kind.label,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = ScreenGutter).semantics { heading() },
                        )
                    }
                    if (kind == DocumentKind.ANNOUNCEMENT) {
                        announcementItems(symbol, announced, query, { query = it }, { attempt++ })
                    } else {
                        val listed = page.documents.of(kind)
                        val readOn = READ_ON.format(Instant.ofEpochMilli(page.readAtMillis).atZone(MarketClock.ZONE))
                        item { Note("From Screener.in, page read on $readOn.") }
                        when {
                            listed == null -> item { Note("This section is not on the page.") }
                            listed.isEmpty() -> item { Note("None listed on the page.") }
                            else -> items(listed) { Entry(it, symbol) }
                        }
                    }
                }
            }
        }
    }
}

/** So that coming back from a PDF does not ask NSE again. */
private const val HELD_MS = 10L * 60 * 1000

private fun LazyListScope.announcementItems(
    symbol: String,
    announced: Result<List<Document>>?,
    query: String,
    onQuery: (String) -> Unit,
    onRetry: () -> Unit,
) {
    val all = announced?.getOrNull()
    if (all == null) {
        item { Note("Announcements could not be read from NSE.") }
        item {
            TextButton(onRetry, Modifier.padding(horizontal = ScreenGutter).heightIn(min = 48.dp)) { Text("Try again") }
        }
        return
    }
    item {
        val since = SINCE.format(Instant.ofEpochMilli(System.currentTimeMillis()).atZone(MarketClock.ZONE).minusYears(2))
        Column {
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                label = { Text("Search announcements") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter),
            )
            Note("Announcements since $since, from NSE. Not the text inside the PDFs.")
        }
    }
    val found = Documents.search(all, query)
    if (found.isEmpty()) item { Note(if (all.isEmpty()) "NSE lists none." else "No announcement has all those words.") }
    items(found) { Entry(it, symbol) }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp))
}

/** One document, one TalkBack stop; a tap opens a PDF in the app and anything else in the browser. */
@Composable
private fun Entry(document: Document, symbol: String) {
    val openFile = LocalOpenFile.current
    val url = document.url
    val tap = if (url == null) Modifier.semantics(mergeDescendants = true) {}
    else Modifier.clickable(onClickLabel = "open") { openFile(url, "${document.title}, ${document.date.orEmpty()}".removeSuffix(", "), symbol) }
    Column(tap.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = ScreenGutter, vertical = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(document.title, style = MaterialTheme.typography.bodyMedium)
            val about = listOfNotNull(document.agency, document.date, document.host?.let { "on $it" }).joinToString(" · ")
            if (about.isNotEmpty()) Text(about, style = MaterialTheme.typography.bodySmall, color = Chalk500)
            document.text?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
        }
        HorizontalDivider()
    }
}
