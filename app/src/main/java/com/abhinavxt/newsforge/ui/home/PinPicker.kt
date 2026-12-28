package com.abhinavxt.newsforge.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.home.HomePins
import com.abhinavxt.newsforge.core.home.PinScreen
import com.abhinavxt.newsforge.ui.components.SymbolField
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import kotlinx.coroutines.launch

/** Choosing one more shortcut: a stock, a screen, a saved scan or a list. */
@Composable
internal fun PinPicker(pins: List<HomePin>, names: PinNames, onPick: (HomePin) -> Unit, onDismiss: () -> Unit) {
    val directory = (LocalContext.current.applicationContext as NewsForgeApp).container.symbolDirectory
    val scope = rememberCoroutineScope()
    var typed by rememberSaveable { mutableStateOf("") }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    fun chooseStock(entered: String) {
        scope.launch {
            val pin = HomePins.stock(entered)?.takeIf { pin -> directory.search(pin.symbol).any { it.symbol == pin.symbol } }
            problem = if (pin == null) "Choose a company from the suggestions." else HomePins.refusal(pins, pin)
            if (pin != null && problem == null) onPick(pin)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add shortcut") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        text = {
            LazyColumn(Modifier.fillMaxWidth()) {
                item(key = "stock") {
                    Column {
                        SymbolField(typed, { typed = it; problem = null }, "A stock", onDone = { chooseStock(typed) }, onPick = { typed = it; chooseStock(it) })
                        problem?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                }
                choices("Screens", PinScreen.entries.map { HomePin.Screen(it) }, pins, names, onPick)
                choices("Your saved scans", names.scans.custom.map { HomePin.Scan(it.id) }, pins, names, onPick)
                choices("Your lists", names.lists.map { HomePin.NamedList(it.id) }, pins, names, onPick)
            }
        },
    )
}

private fun LazyListScope.choices(title: String, choices: List<HomePin>, pins: List<HomePin>, names: PinNames, onPick: (HomePin) -> Unit) {
    if (choices.isEmpty()) return
    item(key = "h-$title") {
        Text(title, style = MaterialTheme.typography.titleSmall, color = Accent, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() })
    }
    choices.forEach { pin ->
        item(key = pin.key) {
            val pinned = pins.any { it.key == pin.key }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !pinned, role = Role.Button) { onPick(pin) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    names.of(pin).orEmpty(),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (pinned) Chalk500 else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                )
                if (pinned) Text("Pinned", style = MaterialTheme.typography.labelMedium, color = Chalk500)
            }
        }
    }
}
