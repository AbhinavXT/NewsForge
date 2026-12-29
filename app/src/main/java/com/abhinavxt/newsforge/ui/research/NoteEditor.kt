package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.core.research.NoteDraft
import com.abhinavxt.newsforge.core.research.NotePreset
import com.abhinavxt.newsforge.core.research.ResearchNote
import com.abhinavxt.newsforge.core.research.ResearchNotes
import com.abhinavxt.newsforge.data.PriceAlertItem
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.notify.Notifier
import com.abhinavxt.newsforge.ui.components.AlertHealthLine
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.UndoHost
import com.abhinavxt.newsforge.ui.components.rememberUndo
import com.abhinavxt.newsforge.work.checkNotes
import com.abhinavxt.newsforge.work.noteCheckSteps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val NOT_SAVED = "Could not save. Your text is still here; free some space and try again."

/** One of the two texts of a note or a holding. Says so when not all that was put in fitted. */
@Composable
internal fun ReasonField(
    value: String,
    onValue: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    var full by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value,
        {
            val next = ResearchNotes.typed(value, it)
            full = next != it
            if (next != value) onValue(next)
        },
        modifier, label = { Text(label) }, minLines = minLines, maxLines = maxLines, keyboardOptions = keyboardOptions,
        isError = full,
        supportingText = if (full) ({ Text("Not all of that fitted: a text holds 2,000 characters.") }) else null,
    )
}

/** The note as shown, holding's reason included, kept current. */
@Composable
internal fun noteOf(app: AppContainer, symbol: String): ResearchNote {
    val records by app.researchNoteRepository.records.collectAsStateWithLifecycle()
    val holdings by app.holdingsRepository.holdings.collectAsStateWithLifecycle()
    return remember(records, holdings, symbol) { app.researchNoteRepository.note(symbol) }
}

/** Judges the note again as prices or a company page arrive on the phone, so an old "cannot" does not stay. */
@Composable
private fun CheckWhenPagesArrive(app: AppContainer, note: ResearchNote) {
    val written by app.researchRepository.written.collectAsStateWithLifecycle()
    LaunchedEffect(note.symbol, note.condition, written) {
        if (note.condition.isNotEmpty()) {
            app.candleRepository.dailySeries(setOf(note.symbol), finalOnly = true).collect { checkNotes(noteCheckSteps(app), only = note.symbol) }
        }
    }
}

/** The stock page's "My note". */
@Composable
internal fun NoteCard(app: AppContainer, symbol: String, onEdit: () -> Unit) {
    val note = noteOf(app, symbol)
    val unsaved = app.researchNoteRepository.draft(symbol) != null
    CheckWhenPagesArrive(app, note)
    Column {
        SectionTitle("My note", Modifier.semantics(mergeDescendants = true) { heading() })
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = onEdit) {
            NoteSummary(note, unsaved)
            Text(
                if (note.isEmpty && !unsaved) "Write why this stock interests you" else "Open my note",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
internal fun NoteSummary(note: ResearchNote, unsaved: Boolean, textLines: Int = 6) {
    if (unsaved) Text("Unsaved changes", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    if (note.why.isNotBlank()) Text("Why it interests me: ${note.why}", style = MaterialTheme.typography.bodyMedium, maxLines = textLines, overflow = TextOverflow.Ellipsis)
    if (note.exitIf.isNotBlank()) Text("Proves me wrong: ${note.exitIf}", style = MaterialTheme.typography.bodyMedium, maxLines = textLines, overflow = TextOverflow.Ellipsis)
    note.target?.let { Text("Target price ${PriceAlerts.rupees(it)}", style = MaterialTheme.typography.bodyMedium) }
    if (note.condition.isNotEmpty()) {
        Text("Watching: ${ResearchNotes.words(note.condition)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text(ResearchNotes.state(note), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun NoteScreen(app: AppContainer, symbol: String, onOpenSymbol: (String) -> Unit, onBack: () -> Unit) {
    val notes = app.researchNoteRepository
    val saved = noteOf(app, symbol)
    val alerts by remember(symbol) { app.priceAlertRepository.alertsFor(symbol) }.collectAsStateWithLifecycle(emptyList())
    val holdings by app.holdingsRepository.holdings.collectAsStateWithLifecycle()
    var draft by remember(symbol) { mutableStateOf(notes.draft(symbol)) }
    var problem by remember { mutableStateOf<String?>(null) }
    var askMove by remember { mutableStateOf<PriceAlertItem?>(null) }
    var askDelete by remember { mutableStateOf<PriceAlertItem?>(null) }
    var discarded by rememberSaveable(symbol) { mutableStateOf<String?>(null) }
    val undo = rememberUndo()
    val shown = draft ?: NoteDraft.of(saved)
    val linked = alerts.firstOrNull { ResearchNotes.isItsAlert(saved, it.rule) }
    CheckWhenPagesArrive(app, saved)

    // Stored at each keystroke, so leaving, rotation and a killed app all keep it.
    fun edit(change: NoteDraft.() -> NoteDraft) {
        val base = draft ?: NoteDraft.of(saved)
        val next = base.change().takeUnless { it.sameAs(NoteDraft.of(saved)) }
        draft = next
        problem = null
        notes.setDraft(symbol, next)
    }

    /** Finishes even if the screen is left. */
    fun run(work: suspend () -> Unit) = app.appScope.launch(Dispatchers.Main) { work() }

    suspend fun setAlert(target: Double) {
        val last = app.quoteRepository.quotes().value[symbol]?.ltp ?: app.candleRepository.dailyBars(symbol).lastOrNull()?.close
        if (last == null) {
            problem = "Saved. No price for $symbol is on this phone yet, so no price alert was set. Open the stock, then use “Set price alert”."
            return
        }
        notes.setAlert(symbol, app.priceAlertRepository.add(symbol, ResearchNotes.alertKind(target, last), target))
    }

    fun commit(d: NoteDraft, condition: String, removeAlert: PriceAlertItem?) = run {
        val target = d.targetNumber()
        val old = notes.note(symbol)
        val done = checkNotes(noteCheckSteps(app), only = symbol, atSave = old.condition != condition) {
            notes.save(symbol, d.why.trim(), d.exitIf.trim(), target, condition).also {
                // Here, not after the check: what is typed while that runs is not this draft.
                if (it) {
                    notes.dropSaved(symbol, d)
                    draft = notes.draft(symbol)
                }
            }
        }
        if (!done) {
            problem = NOT_SAVED
            return@run
        }
        removeAlert?.let { app.priceAlertRepository.remove(it.rule.id) }
        if (target != null && target != old.target) setAlert(target)
    }

    fun save() {
        val d = draft ?: return
        val condition = d.condition()
        problem = when {
            d.target.isNotBlank() && d.targetNumber() == null -> "The target price must be a number above zero, or empty."
            condition == null -> "Type the number to watch for, or choose “Nothing”."
            d.kind == NoteDraft.FORMULA && condition.isEmpty() -> "Type a formula, or choose “Nothing”."
            condition.isNotEmpty() -> ResearchNotes.refusal(condition)?.let { "This cannot be watched: $it" }
            else -> null
        }
        if (problem != null) return
        if (linked != null && d.targetNumber() != saved.target) askMove = linked else commit(d, condition!!, null)
    }

    /** [alert] is one deleted with the note, to be set again. */
    fun bringBack(removed: ResearchNote, dropped: NoteDraft?, alert: PriceAlertItem?) = run {
        val newer = !notes.note(symbol).isEmpty || notes.draft(symbol) != null
        if (!notes.undoDelete(removed, dropped)) {
            problem = "Could not bring the note back."
            return@run
        }
        draft = notes.draft(symbol)
        problem = if (newer) "Brought back. What you wrote since is kept, with the old words after it." else null
        // One that has rung is not armed again.
        if (alert == null || alert.triggeredAt != null) return@run
        val rule = alert.rule
        if (app.priceAlertRepository.alertsFor(symbol).first().any { it.rule.kind == rule.kind && it.rule.threshold == rule.threshold }) return@run
        val id = app.priceAlertRepository.add(symbol, rule.kind, rule.threshold, alert.checkLevel)
        if (notes.note(symbol).target == rule.threshold) notes.setAlert(symbol, id)
    }

    fun delete(alert: PriceAlertItem?) = run {
        val dropped = notes.draft(symbol)
        val removed = notes.delete(symbol)
        if (removed == null) {
            problem = "Could not delete. The note is unchanged."
            return@run
        }
        draft = null
        alert?.let { app.priceAlertRepository.remove(it.rule.id) }
        undo.offer("$symbol note deleted", stays = true) { bringBack(removed, dropped, alert) }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { UndoHost(undo) },
        topBar = { ScreenHeader(title = "My note", subtitle = symbol, onBack = onBack) },
    ) { padding ->
        Column(
            Modifier.padding(padding).imePadding().fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenGutter, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            draft?.let { d ->
                Text("Unsaved changes. They stay here until you save or discard them.", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                if (d.baseWhy != saved.why || d.baseExit != saved.exitIf) {
                    Text(
                        "The saved text has changed since you began. Saving replaces it with what is below.\nSaved now: ${saved.why}\n${saved.exitIf}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextButton(onClick = {
                    discarded = ResearchNotes.encodeDraft(d)
                    draft = null
                    notes.setDraft(symbol, null)
                    problem = null
                }) { Text("Discard changes") }
            }
            // Here and not in the snackbar, which a delete's Undo may be in.
            discarded?.let { old ->
                TextButton(onClick = {
                    ResearchNotes.decodeDraft(old)?.let { notes.undoDiscard(symbol, it) }
                    draft = notes.draft(symbol)
                    discarded = null
                }) { Text("Undo discard") }
            }
            // Still here after a rotation, another page or a restart, when the snackbar is not.
            if (saved.isEmpty) {
                notes.deleted(symbol)?.let { (removed, dropped) ->
                    TextButton(onClick = { undo.dismiss(); bringBack(removed, dropped, null) }) { Text("Undo delete") }
                }
            }
            val words = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
            ReasonField(shown.why, { edit { copy(why = it) } }, "Why it interests me", Modifier.fillMaxWidth(), minLines = 2, keyboardOptions = words)
            ReasonField(shown.exitIf, { edit { copy(exitIf = it) } }, "What would prove me wrong", Modifier.fillMaxWidth(), minLines = 2, keyboardOptions = words)
            if (holdings.any { it.symbol == symbol }) {
                Text("$symbol is in your holdings: these two texts are also its reason there.", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(
                shown.target, { edit { copy(target = it) } }, Modifier.fillMaxWidth(), label = { Text("Target price, ₹ (optional)") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            saved.target?.let { target ->
                when {
                    linked == null -> {
                        Text("No price alert is set for the saved target of ${PriceAlerts.rupees(target)}.", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { problem = null; run { setAlert(target) } }) { Text("Set price alert") }
                    }
                    linked.triggeredAt != null -> Text("The price alert for ${PriceAlerts.rupees(target)} has rung.", style = MaterialTheme.typography.bodySmall)
                    linked.paused -> Text("${PriceAlerts.PAUSED} Re-arm it on the stock's page.", style = MaterialTheme.typography.bodySmall)
                    else -> Text("Price alert set: ${linked.rule.kind.label.lowercase()} ${PriceAlerts.rupees(target)}", style = MaterialTheme.typography.bodySmall)
                }
            }

            // Under the target, and named, so that its "every 15 minutes" is not read as the condition's.
            if (saved.target != null || shown.target.isNotBlank()) {
                AlertHealthLine(Modifier, prefix = "Target price alert: ")
                if (app.notifier.channelBlocked(Notifier.CHANNEL_PRICE)) {
                    Text("“Price alerts” notifications are off in the phone's settings, so the target will not ring.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }

            Text("Watch for it (optional)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            Text("The condition is checked once a day, after the close, from what is on this phone. It rings once.", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val kinds = listOf("" to "Nothing") + NotePreset.entries.map { it.name to it.label } + (NoteDraft.FORMULA to "A formula")
                for ((kind, label) in kinds) {
                    val selected = shown.kind == kind
                    FilterChip(
                        selected = selected,
                        onClick = { if (!selected) edit { copy(kind = kind, value = "") } },
                        label = { Text(if (selected) "✓ $label" else label) },
                    )
                }
            }
            val preset = NotePreset.entries.firstOrNull { it.name == shown.kind }
            if (preset != null) {
                OutlinedTextField(
                    shown.value, { edit { copy(value = it) } }, Modifier.fillMaxWidth(),
                    label = { Text("${preset.label}, ${preset.unit}") }, singleLine = true,
                    // Sales growth can be below a negative number, which the decimal pad cannot type.
                    keyboardOptions = KeyboardOptions(keyboardType = if (preset == NotePreset.SALES) KeyboardType.Text else KeyboardType.Decimal),
                )
                if (shown.condition() != null) Text("Watches: ${preset.words(shown.value.trim())}", style = MaterialTheme.typography.bodySmall)
            }
            if (shown.kind == NoteDraft.FORMULA) {
                OutlinedTextField(
                    shown.value, { edit { copy(value = it) } }, Modifier.fillMaxWidth(),
                    label = { Text("Formula, like close < sma(200)") },
                )
                shown.value.trim().takeIf { it.isNotEmpty() }?.let(ResearchNotes::refusal)?.let {
                    Text("This cannot be watched: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            if (saved.condition.isNotEmpty()) {
                NfCard {
                    Column(Modifier.semantics(mergeDescendants = true) {}) {
                        Text("Saved: ${ResearchNotes.words(saved.condition)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                        Text(ResearchNotes.state(saved), style = MaterialTheme.typography.bodyMedium)
                        if (saved.happened != null && saved.detail.isNotEmpty()) Text(saved.detail, style = MaterialTheme.typography.bodySmall)
                    }
                    if (saved.happened != null) {
                        TextButton(onClick = {
                            run {
                                val done = checkNotes(noteCheckSteps(app), only = symbol, atSave = true) {
                                    notes.update(symbol, saved.condition) { it.unchecked() }
                                }
                                if (!done) problem = NOT_SAVED
                            }
                        }) { Text("Watch again") }
                    }
                    if (saved.happened == null && saved.cannot.isNotEmpty()) TextButton(onClick = { onOpenSymbol(symbol) }) { Text("Open $symbol") }
                }
            }
            if (saved.condition.isNotEmpty() || shown.kind.isNotEmpty()) {
                // With a target the line above already says when alerts are off altogether.
                if (saved.target == null && shown.target.isBlank()) AlertHealthLine(Modifier, live = false)
                if (app.notifier.channelBlocked(Notifier.CHANNEL_NOTES)) {
                    Text("“Your notes' conditions” notifications are off in the phone's settings, so the condition will not ring.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }

            problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            Button(onClick = ::save, enabled = draft != null, modifier = Modifier.fillMaxWidth()) { Text("Save") }
            TextButton(onClick = { onOpenSymbol(symbol) }) { Text("Open the $symbol page") }
            if (!saved.isEmpty) {
                TextButton(onClick = { if (linked != null) askDelete = linked else delete(null) }) {
                    Text(if (holdings.any { it.symbol == symbol && it.reasonText != null }) "Delete note and the holding's reason" else "Delete note", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    askMove?.let { alert ->
        val d = draft
        val target = d?.targetNumber()
        AlertDialog(
            onDismissRequest = { askMove = null },
            title = { Text("The price alert") },
            text = {
                Text(
                    "You have a price alert at ${PriceAlerts.rupees(alert.rule.threshold)} from this note. " +
                        if (target == null) "Delete it too?" else "Move it to ${PriceAlerts.rupees(target)}, or keep it and add another?",
                )
            },
            confirmButton = {
                TextButton(onClick = { askMove = null; if (d != null) commit(d, d.condition().orEmpty(), alert) }) {
                    Text(if (target == null) "Delete alert" else "Move alert")
                }
            },
            dismissButton = {
                TextButton(onClick = { askMove = null; if (d != null) commit(d, d.condition().orEmpty(), null) }) {
                    Text(if (target == null) "Keep alert" else "Keep both")
                }
            },
        )
    }
    askDelete?.let { alert ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            title = { Text("Delete the price alert too?") },
            text = { Text("This note set a price alert at ${PriceAlerts.rupees(alert.rule.threshold)}.") },
            confirmButton = { TextButton(onClick = { askDelete = null; delete(alert) }) { Text("Delete both") } },
            dismissButton = {
                Column {
                    TextButton(onClick = { askDelete = null; delete(null) }) { Text("Keep the alert") }
                    TextButton(onClick = { askDelete = null }) { Text("Cancel") }
                }
            },
        )
    }
}
