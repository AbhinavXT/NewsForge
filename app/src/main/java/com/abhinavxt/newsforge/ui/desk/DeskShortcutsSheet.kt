@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.abhinavxt.newsforge.ui.desk

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.desk.DeskPins
import com.abhinavxt.newsforge.core.desk.DeskSchedule
import com.abhinavxt.newsforge.ui.components.TimePickerDialog
import java.time.LocalTime
import com.abhinavxt.newsforge.ui.components.NfBottomSheet
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Mono

private val TOO_LONG = "Too long to pin: ${DeskPins.MAX_LENGTH} characters is the most."

/** Pins, unpins and orders the commands that stay first in the Desk's strip. */
@Composable
internal fun DeskShortcutsSheet(
    pins: List<String>,
    recent: List<String>,
    schedules: List<DeskSchedule>?,
    failed: Boolean,
    /** A phone on its side: the heading scrolls with the list, which needs the room under a keyboard. */
    short: Boolean,
    onPin: (String) -> Unit,
    onUnpin: (String) -> Unit,
    onMove: (line: String, by: Int) -> Unit,
    onAddSchedule: (line: String, minuteOfDay: Int) -> Unit,
    onChangeSchedule: (id: String, line: String, minuteOfDay: Int) -> Unit,
    onSwitchSchedule: (id: String, on: Boolean) -> Unit,
    onRemoveSchedule: (id: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var typed by rememberSaveable { mutableStateOf("") }
    val full = pins.size >= DeskPins.MAX
    val line = typed.trim()
    val long = DeskPins.tooLong(line)
    val canPin = line.isNotEmpty() && !long && !full && line !in pins
    // Emptied only once the pin is there, so that a save that failed leaves the line to try again.
    LaunchedEffect(pins) { if (typed.trim() in pins) typed = "" }
    fun pinTyped() {
        if (canPin) onPin(line)
    }
    val list = rememberLazyListState()
    LaunchedEffect(failed) { if (failed && short) list.animateScrollToItem(0) }
    val timed = rememberScheduleForm(schedules)
    val notes = rememberScheduleNotes()
    val others = DeskPins.unpinned(recent, pins)
    // Counted as the list below lays its items out: the heading, "Pinned" and its rows, the field, the
    // recent ones, then "On trading days" and its rows.
    val formAt = (if (short) 1 else 0) + 1 + maxOf(1, pins.size) + 1 +
        (if (others.isEmpty()) 0 else 1 + others.size) + 1 + schedules.orEmpty().size
    // The form is brought to the top when it opens, so that its field is in view at any text size.
    LaunchedEffect(timed.open, timed.editing, schedules != null) {
        if (timed.open) list.animateScrollToItem(formAt)
    }
    val header: @Composable () -> Unit = {
        Column {
            Text("Pinned and scheduled", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (full) Text("${DeskPins.MAX} pinned is the most. Unpin one first.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            if (failed) Text("Could not be saved.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
    NfBottomSheet(onDismiss) {
        // Inside the sheet: a dialog opened from outside it comes up underneath, and after a rotation too.
        if (timed.picking) {
            TimePickerDialog(
                initial = LocalTime.of(timed.minute / 60, timed.minute % 60),
                title = "Run at, Indian time",
                onPick = {
                    timed.minute = it.hour * 60 + it.minute
                    timed.picking = false
                },
                onDismiss = { timed.picking = false },
            )
        }
        // Above the list where there is room, so that it is in view wherever that was scrolled to.
        if (!short) Box(Modifier.padding(horizontal = ScreenGutter)) { header() }
        LazyColumn(Modifier.fillMaxWidth(), list, contentPadding = PaddingValues(horizontal = ScreenGutter, vertical = 8.dp)) {
            if (short) item(key = "header") { header() }
            item(key = "pinned") { SectionTitle("Pinned") }
            if (pins.isEmpty()) {
                item {
                    Text("Nothing pinned yet. Pin a command you use often and it stays first.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
                }
            }
            items(pins.size, key = { "pin:${pins[it]}" }) { at ->
                val pin = pins[at]
                Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(pin, style = MaterialTheme.typography.bodyMedium, fontFamily = Mono)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        @Composable
                        fun act(label: String, said: String, enabled: Boolean, run: () -> Unit) =
                            TextButton(run, enabled = enabled, modifier = Modifier.semantics { contentDescription = said }) { Text(label) }
                        act("▲ Earlier", "Move $pin earlier", at > 0) { onMove(pin, -1) }
                        act("▼ Later", "Move $pin later", at < pins.lastIndex) { onMove(pin, 1) }
                        act("Unpin", "Unpin $pin", true) { onUnpin(pin) }
                    }
                }
            }
            item(key = "field") {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        isError = long,
                        supportingText = if (long) ({ Text(TOO_LONG) }) else null,
                        modifier = Modifier.weight(1f),
                        label = { Text("Command to pin") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { pinTyped() }),
                    )
                    TextButton(::pinTyped, enabled = canPin) { Text("Pin") }
                }
            }
            if (others.isNotEmpty()) {
                item(key = "recent") {
                    Text("Recent", style = MaterialTheme.typography.labelLarge, color = Chalk500, modifier = Modifier.padding(top = 6.dp).semantics { heading() })
                }
                items(others, key = { "recent:$it" }) { past ->
                    val tooLong = DeskPins.tooLong(past)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(past, style = MaterialTheme.typography.bodyMedium, fontFamily = Mono)
                            if (tooLong) Text(TOO_LONG, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        TextButton({ onPin(past) }, enabled = !full && !tooLong, modifier = Modifier.semantics { contentDescription = "Pin $past" }) { Text("Pin") }
                    }
                }
            }
            scheduleSection(schedules, timed, notes, onAddSchedule, onChangeSchedule, onSwitchSchedule, onRemoveSchedule)
        }
    }
}
