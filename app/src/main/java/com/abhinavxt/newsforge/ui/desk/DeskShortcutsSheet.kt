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
    failed: Boolean,
    /** A phone on its side: the heading scrolls with the list, which needs the room under a keyboard. */
    short: Boolean,
    onPin: (String) -> Unit,
    onUnpin: (String) -> Unit,
    onMove: (line: String, by: Int) -> Unit,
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
    val header: @Composable () -> Unit = {
        Column {
            Text("Pinned commands", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (full) Text("${DeskPins.MAX} pinned is the most. Unpin one first.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            if (failed) Text("Could not be saved.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
    NfBottomSheet(onDismiss) {
        // Above the list where there is room, so that it is in view wherever that was scrolled to.
        if (!short) Box(Modifier.padding(horizontal = ScreenGutter)) { header() }
        LazyColumn(Modifier.fillMaxWidth(), list, contentPadding = PaddingValues(horizontal = ScreenGutter, vertical = 8.dp)) {
            if (short) item(key = "header") { header() }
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
            val others = DeskPins.unpinned(recent, pins)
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
        }
    }
}
