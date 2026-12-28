package com.abhinavxt.newsforge.ui.lists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.lists.NamedListRules
import com.abhinavxt.newsforge.ui.components.NfBottomSheet
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.TonalButton

/** On a stock's page: which of the reader's own lists hold it. */
@Composable
fun AddToList(symbol: String, modifier: Modifier = Modifier) {
    val store = (LocalContext.current.applicationContext as NewsForgeApp).container.namedLists
    val lists by store.lists.collectAsStateWithLifecycle()
    var open by rememberSaveable(symbol) { mutableStateOf(false) }
    var name by rememberSaveable(symbol) { mutableStateOf("") }
    val key = NamedListRules.symbol(symbol)
    val holding = lists.filter { key in it.symbols }
    TonalButton(
        if (holding.isEmpty()) "Add to list" else "In ${holding.joinToString(", ") { it.name }}. Change lists",
        { open = true },
        modifier.fillMaxWidth(),
    )
    if (!open) return
    NfBottomSheet(onDismiss = { open = false }) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = ScreenGutter).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Lists holding $symbol", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            for (list in lists) {
                val on = key in list.symbols
                val full = !on && NamedListRules.isFull(list)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = on, enabled = !full, role = Role.Checkbox) {
                        if (it) store.add(list.id, key) else store.remove(list.id, key)
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = on, onCheckedChange = null, enabled = !full)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(list.name, style = MaterialTheme.typography.bodyLarge)
                        if (full) Text(NamedListRules.FULL, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            val refusal = NamedListRules.nameRefusal(name, lists).takeIf { name.isNotBlank() }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(NamedListRules.MAX_NAME) },
                label = { Text("New list") },
                singleLine = true,
                isError = refusal != null,
                supportingText = refusal?.let { { Text(it) } },
                modifier = Modifier.fillMaxWidth(),
            )
            TonalButton(
                "Create and add $symbol",
                { store.create(name)?.let { store.add(it, key); name = "" } },
                enabled = name.isNotBlank() && refusal == null,
            )
        }
    }
}
