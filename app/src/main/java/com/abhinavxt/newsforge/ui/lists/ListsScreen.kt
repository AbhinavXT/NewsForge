package com.abhinavxt.newsforge.ui.lists

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.core.lists.NamedListRules
import com.abhinavxt.newsforge.data.NamedLists
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.PrimaryButton
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SymbolField
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import kotlinx.coroutines.launch

private fun stocks(n: Int) = if (n == 1) "1 stock" else "$n stocks"

/** The reader's own lists: all of them, or one opened. [openOn] is a list to start in; back from it leaves. */
@Composable
fun ListsScreen(store: NamedLists, onOpenSymbol: (String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier, openOn: String? = null) {
    val lists by store.lists.collectAsStateWithLifecycle()
    var openId by rememberSaveable { mutableStateOf(openOn) }
    val open = lists.firstOrNull { it.id == openId }
    // The list it was opened on was asked for by name, so there is nothing of this screen behind it.
    val inner = open != null && open.id != openOn
    BackHandler(enabled = inner) { openId = null }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = open?.name ?: "My lists",
                subtitle = open?.let { stocks(it.symbols.size) } ?: "For scans and the news filter. Alerts follow only the stocks you follow",
                subtitleLines = 3,
                onBack = { if (inner) openId = null else onBack() },
            )
        },
    ) { padding ->
        val body = Modifier.padding(padding).imePadding().fillMaxSize()
        if (open != null) OneList(store, open, lists, onOpenSymbol, { openId = null }, body)
        else AllLists(store, lists, { openId = it }, body)
    }
}

@Composable
private fun AllLists(store: NamedLists, lists: List<NamedList>, onOpen: (String) -> Unit, modifier: Modifier) {
    var name by rememberSaveable { mutableStateOf("") }
    val refusal = NamedListRules.nameRefusal(name, lists).takeIf { name.isNotBlank() }
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "new") {
            Column(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(NamedListRules.MAX_NAME) },
                    label = { Text("Name of a new list") },
                    singleLine = true,
                    isError = refusal != null,
                    supportingText = refusal?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                PrimaryButton(
                    "Create list",
                    { store.create(name)?.let { name = ""; onOpen(it) } },
                    Modifier.fillMaxWidth(),
                    enabled = name.isNotBlank() && refusal == null,
                )
            }
        }
        items(lists, key = { it.id }) { list ->
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpen(list.id) }) {
                Text(list.name, style = MaterialTheme.typography.titleSmall)
                Text(stocks(list.symbols.size), style = MaterialTheme.typography.bodySmall, color = Chalk500)
            }
        }
    }
}

@Composable
private fun OneList(
    store: NamedLists, list: NamedList, lists: List<NamedList>,
    onOpenSymbol: (String) -> Unit, onDeleted: () -> Unit, modifier: Modifier,
) {
    val directory = (LocalContext.current.applicationContext as NewsForgeApp).container.symbolDirectory
    val scope = rememberCoroutineScope()
    var typed by rememberSaveable(list.id) { mutableStateOf("") }
    var unknown by rememberSaveable(list.id) { mutableStateOf(false) }
    var renaming by rememberSaveable(list.id) { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable(list.id) { mutableStateOf(false) }
    fun add(symbol: String) {
        if (store.add(list.id, symbol)) typed = ""
    }
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "add") {
            Column(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                SymbolField(
                    value = typed,
                    onValueChange = { typed = it; unknown = false },
                    label = "Add a stock",
                    onPick = ::add,
                    onDone = {
                        val asked = NamedListRules.symbol(typed)
                        scope.launch {
                            if (directory.search(asked).any { it.symbol == asked }) add(asked) else unknown = true
                        }
                    },
                )
                if (NamedListRules.isFull(list)) Text(NamedListRules.FULL, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                if (unknown) Text("Choose a company from the suggestions.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TonalButton("Rename", { renaming = list.name })
                    TonalButton("Delete list", { deleting = true }, contentColor = QuoteDown)
                }
            }
        }
        if (list.symbols.isEmpty()) {
            item(key = "none") {
                Text(
                    "No stocks yet. Add them above, or with “Add to list” on a stock's page.",
                    style = MaterialTheme.typography.bodyMedium, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp),
                )
            }
        }
        items(list.symbols, key = { it }) { symbol ->
            Row(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    symbol,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f).clickable(onClickLabel = "Open $symbol") { onOpenSymbol(symbol) }
                        .heightIn(min = 48.dp).padding(vertical = 12.dp),
                )
                TextButton(
                    { store.remove(list.id, symbol) },
                    Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Remove $symbol from ${list.name}" },
                ) { Text("Remove") }
            }
        }
    }
    renaming?.let { name ->
        val refusal = NamedListRules.nameRefusal(name, lists, list.id)
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename list") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { renaming = it.take(NamedListRules.MAX_NAME) },
                    label = { Text("Name") },
                    singleLine = true,
                    isError = refusal != null,
                    supportingText = refusal?.let { { Text(it) } },
                )
            },
            confirmButton = { TextButton({ if (store.rename(list.id, name)) renaming = null }, enabled = refusal == null) { Text("Save") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete “${list.name}”?") },
            text = { Text("The list and its ${stocks(list.symbols.size)} go. What you follow is not changed.") },
            confirmButton = { TextButton({ deleting = false; if (store.delete(list.id)) onDeleted() }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = false }) { Text("Cancel") } },
        )
    }
}
