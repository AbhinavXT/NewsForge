package com.abhinavxt.newsforge.ui.alerts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.notify.WordAlert
import com.abhinavxt.newsforge.core.notify.WordAlerts
import com.abhinavxt.newsforge.core.notify.WordMatch
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.theme.Chalk500
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val LIMITS = "Looks at the subject and NSE's short text, not inside the PDF. Filings can be missed when the phone was off for long. " +
    "Reads NSE only, while its sources are switched on, and rings only with Alerts on."

private val TIME = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH)

private fun scopeLabel(everyStock: Boolean) = if (everyStock) "All stocks" else "Followed and held"

/** The reader's words for filings, and the filings that held them. */
@Composable
fun WordAlertsScreen(app: AppContainer, onBack: () -> Unit) {
    val repository = app.wordAlertRepository
    val words by repository.alerts.collectAsStateWithLifecycle()
    val matches by repository.matches.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val openFile = com.abhinavxt.newsforge.ui.util.LocalOpenFile.current
    var typed by rememberSaveable { mutableStateOf("") }
    var everyStock by rememberSaveable { mutableStateOf(false) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun add() {
        val word = typed
        val stocks = everyStock
        // The save waits for the disk, so it is kept off the main thread.
        scope.launch {
            val why = withContext(Dispatchers.IO) { repository.add(word, stocks) }
            // Done pressed twice: the second finds the field already cleared.
            if (typed == word) {
                problem = why
                if (why == null) typed = ""
            }
        }
    }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "Words in filings", onBack = onBack) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "limits") { Note(LIMITS) }
            item(key = "add") {
                Column(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it; problem = null },
                        label = { Text("Word or phrase") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { add() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        for (choice in listOf(false, true)) {
                            NfChip(
                                scopeLabel(choice),
                                selected = everyStock == choice,
                                onClick = { everyStock = choice },
                                modifier = Modifier.heightIn(min = 48.dp).semantics { selected = everyStock == choice },
                            )
                        }
                    }
                    TextButton(onClick = ::add, modifier = Modifier.heightIn(min = 48.dp)) { Text("Add") }
                    problem?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
            item(key = "words-title") { Heading("Your words (${words.size} of ${WordAlerts.MAX_WORDS})") }
            if (words.isEmpty()) {
                item(key = "no-words") { Note("None yet. Try a phrase such as “order win” or “resignation of auditor”.") }
            }
            items(words, key = { "word-${it.phrase}" }) { word -> WordRow(word) { scope.launch(Dispatchers.IO) { repository.remove(word.phrase) } } }
            item(key = "matches-title") { Heading("Matches") }
            if (matches.isEmpty()) {
                item(key = "no-matches") { Note("Nothing found yet. A filing shows here after the next sync that reads it.") }
            }
            items(matches, key = { "match-${it.id}" }) { match -> MatchRow(match) { openFile(match.link, match.subject, match.symbol) } }
        }
    }
}

@Composable
private fun Heading(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    fontWeight = FontWeight.Bold,
    modifier = Modifier.padding(start = ScreenGutter, end = ScreenGutter, top = 16.dp, bottom = 4.dp).semantics { heading() },
)

@Composable
private fun Note(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodySmall,
    color = Chalk500,
    modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
)

@Composable
private fun WordRow(word: WordAlert, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(word.phrase, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(scopeLabel(word.everyStock), style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
        TextButton(
            onClick = onRemove,
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Remove ${word.phrase}" },
        ) { Text("Remove") }
    }
}

/** One stop for a screen reader; a tap opens the filing. */
@Composable
private fun MatchRow(match: WordMatch, onOpen: () -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = onOpen) {
        Text(match.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(
            "${TIME.format(Instant.ofEpochMilli(match.at).atZone(MarketClock.ZONE))} · “${match.phrase}”",
            style = MaterialTheme.typography.labelSmall,
            color = Chalk500,
        )
        Text(match.subject, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        // Where the word was only in the subject, the sentence is the subject.
        if (match.sentence.isNotEmpty() && match.sentence != match.subject) Text(match.sentence, style = MaterialTheme.typography.bodySmall)
        Text("Open the filing", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}
