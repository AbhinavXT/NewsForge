package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.work.checkNotes
import com.abhinavxt.newsforge.work.noteCheckSteps

/** Every note, a holding's reason included. */
@Composable
fun NotesScreen(app: AppContainer, onOpenNote: (String) -> Unit, onOpenSymbol: (String) -> Unit, onBack: () -> Unit) {
    val notes = app.researchNoteRepository
    val records by notes.records.collectAsStateWithLifecycle()
    val holdings by app.holdingsRepository.holdings.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { checkNotes(noteCheckSteps(app)) }
    val drafts = notes.drafts()
    val saved = androidx.compose.runtime.remember(records, holdings) { notes.all() }
    val shown = saved + (drafts - saved.map { it.symbol }.toSet()).sorted().map(notes::note)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "My notes", onBack = onBack) },
    ) { padding ->
        if (shown.isEmpty()) {
            EmptyState(R.drawable.ic_bookmark, "No notes yet", body = "Open a stock and write under “My note”.", modifier = Modifier.padding(padding))
        } else {
            LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.symbol }) { note ->
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpenNote(note.symbol) }) {
                        Text(note.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                        NoteSummary(note, note.symbol in drafts)
                    }
                    if (note.condition.isNotEmpty() && note.happened == null && note.cannot.isNotEmpty()) {
                        TextButton(onClick = { onOpenSymbol(note.symbol) }, modifier = Modifier.padding(horizontal = ScreenGutter)) { Text("Open ${note.symbol}") }
                    }
                }
            }
        }
    }
}
