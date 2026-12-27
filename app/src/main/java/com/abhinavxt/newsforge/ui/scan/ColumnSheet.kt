package com.abhinavxt.newsforge.ui.scan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.core.scan.ScanValue
import com.abhinavxt.newsforge.core.scan.ScanValues
import com.abhinavxt.newsforge.data.ColumnChoices
import com.abhinavxt.newsforge.ui.components.NfBottomSheet
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500

/** Chooses and orders the table's columns, after close and change. */
@Composable
fun ColumnSheet(chosen: List<String>, onSet: (List<String>) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val full = chosen.size >= ColumnChoices.MAX
    val found = ScanValues.search(query).map { it.value }.distinct().filter { it.word !in ScanTable.FIXED }
    fun move(at: Int, by: Int) = onSet(chosen.toMutableList().apply { add(at + by, removeAt(at)) })
    NfBottomSheet(onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter)) {
            item {
                Text("Columns", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(
                    "Close and change are always shown. ${chosen.size} of ${ColumnChoices.MAX} chosen." +
                        if (full) " Remove one to add another." else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (full) MaterialTheme.colorScheme.primary else Chalk500,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            items(chosen.size, key = { "chosen:${chosen[it]}" }) { at ->
                val name = ScanValues.of(chosen[at])?.let { ScanValues.name(it.operand()) } ?: chosen[at]
                Column(Modifier.fillMaxWidth()) {
                    Text("${at + 1}. $name", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        @Composable
                        fun act(label: String, said: String, enabled: Boolean, run: () -> Unit) =
                            TextButton(run, enabled = enabled, modifier = Modifier.semantics { contentDescription = said }) { Text(label) }
                        act("▲ Earlier", "Move $name earlier", at > 0) { move(at, -1) }
                        act("▼ Later", "Move $name later", at < chosen.lastIndex) { move(at, 1) }
                        act("Remove", "Remove $name", true) { onSet(chosen - chosen[at]) }
                    }
                }
            }
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp), label = { Text("Search values") }, singleLine = true)
            }
            fun values(list: List<ScanValue>) = items(list, key = { it.word }) { value ->
                val on = value.word in chosen
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(on, enabled = on || !full, role = Role.Checkbox) { onSet(if (it) chosen + value.word else chosen - value.word) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(on, onCheckedChange = null, enabled = on || !full)
                    Text(value.label, style = MaterialTheme.typography.bodyMedium, color = if (on || !full) MaterialTheme.colorScheme.onSurface else Chalk500, modifier = Modifier.padding(start = 8.dp))
                }
            }
            if (query.isBlank()) {
                for ((group, list) in found.groupBy { it.group }) {
                    item(key = "group:${group.name}") {
                        Text(group.title, style = MaterialTheme.typography.labelLarge, color = Chalk500, modifier = Modifier.padding(top = 10.dp).semantics { heading() })
                    }
                    values(list)
                }
            } else {
                values(found)
                if (found.isEmpty()) item { Text("No value matches.", color = Chalk500) }
            }
        }
    }
}
