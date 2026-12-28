package com.abhinavxt.newsforge.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.home.HomeEvent
import com.abhinavxt.newsforge.core.home.HomeItem
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomeList
import com.abhinavxt.newsforge.core.home.HomeSection
import com.abhinavxt.newsforge.core.home.HomeUniverse
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.data.HomePreferences
import com.abhinavxt.newsforge.ui.components.NfBottomSheet
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.SymbolField
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500

/** The index strip stays at the top, so it is switched but not moved. */
private val MOVABLE_SECTIONS = HomeLayout.SECTION_IDS - HomeSection.INDICES.id

private fun sectionLabel(id: String) = when (id) {
    HomeSection.INDICES.id -> "Index prices at the top"
    HomeSection.ACCOUNT.id -> "Account"
    HomeSection.LISTS.id -> "Stock lists"
    else -> "Calendars"
}

private fun eventLabel(id: String) = when (id) {
    HomeEvent.IPOS.id -> "IPOs"
    HomeEvent.EARNINGS.id -> "Earnings"
    else -> "Economic (expected dates)"
}

/** Every change is saved as it is made. */
@Composable
fun CustomiseHomeSheet(
    layout: HomeLayout,
    named: List<NamedList>,
    onChange: ((HomeLayout) -> HomeLayout) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    NfBottomSheet(onDismiss) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 20.dp, end = 12.dp, bottom = 32.dp)) {
            item(key = "title") {
                Text("Customise home", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            }
            item(key = "h-sections") { Heading("Sections") }
            item(key = "s-indices") {
                val shown = layout.sections.firstOrNull { it.id == HomeSection.INDICES.id }?.visible != false
                SwitchRow(sectionLabel(HomeSection.INDICES.id), shown, onShown = { on ->
                    onChange { it.copy(sections = HomeLayout.show(it.sections, HomeSection.INDICES.id, on)) }
                })
            }
            ordered("s", layout.sections, MOVABLE_SECTIONS, ::sectionLabel) { change -> onChange { it.copy(sections = change(it.sections)) } }

            item(key = "h-lists") { Heading("Stock list tabs") }
            ordered("l", layout.lists, HomePreferences.LIST_IDS, { HomeList.byId(it)?.label ?: it }, layout.newIds) { change ->
                onChange { it.copy(lists = change(it.lists)) }
            }

            item(key = "h-universe") { Heading("Lists are drawn from") }
            val choices: List<Pair<HomeUniverse, String>> =
                HomeUniverse.INDICES.map { HomeUniverse.Index(it) to indexLabel(it) } +
                    (HomeUniverse.Followed to "Followed stocks") +
                    named.map { HomeUniverse.Named(it.id) to it.name }
            items(choices, key = { "u-" + it.first }) { (choice, label) ->
                val selected = layout.shownUniverse == choice
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(selected, role = Role.RadioButton) { onChange { it.copy(universe = choice) } },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected, onClick = null)
                    Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
                }
            }

            item(key = "h-indices") { Heading("Index prices") }
            items(listOf(0, 1), key = { "i-$it" }) { at ->
                IndexChoice(if (at == 0) "First" else "Second", layout.indices.getOrNull(at)) { name ->
                    onChange { it.copy(indices = chooseIndex(it.indices, at, name)) }
                }
            }

            item(key = "h-events") { Heading("Calendar tabs") }
            ordered("e", layout.events, HomeLayout.EVENT_IDS, ::eventLabel) { change -> onChange { it.copy(events = change(it.events)) } }

            item(key = "h-chart") { Heading("Chart button") }
            item(key = "chart") { ChartChoice(layout, onChange) }

            item(key = "reset") {
                OutlinedButton(onClick = { confirming = true }, modifier = Modifier.padding(top = 20.dp).heightIn(min = 48.dp)) {
                    Text("Reset to defaults")
                }
            }
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Reset the home page?") },
            text = { Text("Sections, tabs, their order and your other home page choices go back to how they started.") },
            confirmButton = { TextButton(onClick = { confirming = false; onReset() }) { Text("Reset") } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = Accent,
        modifier = Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() },
    )
}

private fun androidx.compose.foundation.lazy.LazyListScope.ordered(
    prefix: String,
    rows: List<HomeItem>,
    known: List<String>,
    label: (String) -> String,
    new: Set<String> = emptySet(),
    change: ((List<HomeItem>) -> List<HomeItem>) -> Unit,
) {
    val shown = rows.filter { it.id in known }
    items(shown, key = { "$prefix-${it.id}" }) { row ->
        val at = shown.indexOf(row)
        val name = label(row.id)
        SwitchRow(
            name,
            row.visible,
            isNew = row.id in new,
            onShown = { on -> change { HomeLayout.show(it, row.id, on) } },
        ) {
            MoveButton("Move $name up", up = true, enabled = at > 0) { change { HomeLayout.move(it, row.id, true, known) } }
            MoveButton("Move $name down", up = false, enabled = at < shown.lastIndex) { change { HomeLayout.move(it, row.id, false, known) } }
        }
    }
}

@Composable
private fun SwitchRow(label: String, shown: Boolean, isNew: Boolean = false, onShown: (Boolean) -> Unit, after: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).toggleable(shown, role = Role.Switch, onValueChange = onShown),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Switch(shown, onCheckedChange = null)
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                if (isNew) Pill("New", color = Accent)
            }
        }
        after()
    }
}

@Composable
private fun MoveButton(label: String, up: Boolean, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        // The right-pointing chevron, turned.
        Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = label, modifier = Modifier.rotate(if (up) -90f else 90f))
    }
}

@Composable
private fun IndexChoice(which: String, chosen: String?, onChoose: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("$which: ${chosen ?: "none"}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            HomePreferences.HEADER_INDICES.forEach { name ->
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onChoose(name) })
            }
        }
    }
}

@Composable
private fun ChartChoice(layout: HomeLayout, onChange: ((HomeLayout) -> HomeLayout) -> Unit) {
    val indices = HomePreferences.HEADER_INDICES
    var typed by remember(layout.chartSymbol) {
        mutableStateOf(layout.chartSymbol.takeIf { chartable(it, indices) }.orEmpty())
    }
    fun choose(symbol: String) {
        val clean = symbol.trim()
        if (chartable(clean, indices)) onChange { it.copy(chartSymbol = clean, chartButton = true) }
    }
    Column {
        SwitchRow("Show a floating chart button", layout.chartButton, onShown = { on -> onChange { it.copy(chartButton = on) } })
        SymbolField(typed, { typed = it }, "Stock it opens", onDone = { choose(typed) }, onPick = { typed = it; choose(it) })
        if (!chartable(layout.chartSymbol, indices)) {
            Text(
                "Charts are of stocks, not indices. Choose a stock to show the button.",
                style = MaterialTheme.typography.labelMedium,
                color = Chalk500,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
