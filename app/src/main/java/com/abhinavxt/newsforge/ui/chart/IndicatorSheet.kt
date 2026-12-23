package com.abhinavxt.newsforge.ui.chart

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.ta.ChartStudies
import com.abhinavxt.newsforge.core.ta.Placement
import com.abhinavxt.newsforge.core.ta.StudyDef
import com.abhinavxt.newsforge.core.ta.StudyInstance
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.feed.SearchField
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown

/**
 * The indicator picker: what is on the chart, then favourites, then every study A–Z,
 * with a search over names and descriptions. Tapping a study adds it; a star pins it to
 * the favourites; an added study opens its inputs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IndicatorSheet(
    active: List<StudyInstance>,
    favourites: Set<String>,
    onAdd: (String) -> Unit,
    onRemove: (Long) -> Unit,
    onEdit: (StudyInstance) -> Unit,
    onToggleFavourite: (String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val q = query.trim().lowercase()
    val matches = ChartStudies.all.filter {
        q.isEmpty() || it.name.lowercase().contains(q) || it.short.lowercase().contains(q) || it.about.lowercase().contains(q)
    }
    val counts = active.groupingBy { it.id }.eachCount()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.92f)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter), verticalAlignment = Alignment.CenterVertically) {
                Text("Indicators", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onReset) { Text("Reset") }
                TextButton(onClick = onDismiss) { Text("Done") }
            }
            Row(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                SearchField(query, { query = it }, placeholder = "Search ${ChartStudies.all.size} indicators")
            }
            LazyColumn(Modifier.fillMaxWidth()) {
                if (q.isEmpty() && active.isNotEmpty()) {
                    item("on-h") { Header("On chart · tap to edit") }
                    items(active, key = { "on:${it.key}" }) { inst ->
                        val def = ChartStudies.byId(inst.id) ?: return@items
                        Row(
                            Modifier.fillMaxWidth().clickable { onEdit(inst) }.padding(horizontal = ScreenGutter, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(def.title(inst.params), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            PlaceTag(def)
                            Text(
                                "✕",
                                color = QuoteDown,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.clickable { onRemove(inst.key) }.padding(start = 16.dp, end = 4.dp),
                            )
                        }
                    }
                    item("on-d") { HorizontalDivider(Modifier.padding(vertical = 6.dp)) }
                }
                val favs = matches.filter { it.id in favourites }
                if (q.isEmpty() && favs.isNotEmpty()) {
                    item("fav-h") { Header("Favourites") }
                    items(favs, key = { "fav:${it.id}" }) { def -> StudyRow(def, true, counts[def.id] ?: 0, onAdd, onToggleFavourite) }
                    item("fav-d") { HorizontalDivider(Modifier.padding(vertical = 6.dp)) }
                    item("all-h") { Header("All indicators") }
                }
                items(matches, key = { "all:${it.id}" }) { def -> StudyRow(def, def.id in favourites, counts[def.id] ?: 0, onAdd, onToggleFavourite) }
                if (matches.isEmpty()) item("none") { Header("No indicator matches “$query”.") }
            }
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = Chalk500,
        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp),
    )
}

@Composable
private fun StudyRow(def: StudyDef, starred: Boolean, onChart: Int, onAdd: (String) -> Unit, onToggleFavourite: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onAdd(def.id) }.padding(start = 6.dp, end = ScreenGutter, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(if (starred) R.drawable.ic_star else R.drawable.ic_star_border),
            contentDescription = if (starred) "Unstar ${def.name}" else "Star ${def.name}",
            tint = if (starred) CatPolicy else Chalk500,
            modifier = Modifier.clickable { onToggleFavourite(def.id) }.padding(10.dp).size(22.dp),
        )
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(def.name, style = MaterialTheme.typography.bodyLarge)
            Text(def.about, style = MaterialTheme.typography.bodySmall, color = Chalk500, maxLines = 1)
        }
        if (onChart > 0) Text("on chart${if (onChart > 1) " ×$onChart" else ""}", style = MaterialTheme.typography.labelSmall, color = Accent, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun PlaceTag(def: StudyDef) {
    Text(
        when (def.placement) {
            Placement.OVERLAY -> "on price"
            Placement.PRICE_FOOT -> "under price"
            Placement.PANE -> "own pane"
        },
        style = MaterialTheme.typography.labelSmall,
        color = Chalk500,
    )
}

/** A study's inputs as number fields, with its description and a reset. */
@Composable
fun StudyEditor(
    instance: StudyInstance,
    onSave: (List<Double>) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val def = ChartStudies.byId(instance.id) ?: return onDismiss()
    val fields = remember(instance) {
        mutableStateListOf<String>().apply { def.inputs.forEachIndexed { i, input -> add(show(instance.params.getOrNull(i) ?: input.default, input.integer)) } }
    }
    val parsed = def.inputs.mapIndexed { i, input -> fields[i].toDoubleOrNull()?.takeIf { it in input.min..input.max } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(def.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(def.about, style = MaterialTheme.typography.bodySmall, color = Chalk500)
                if (def.inputs.isEmpty()) Text("No inputs to set.", style = MaterialTheme.typography.bodyMedium)
                def.inputs.forEachIndexed { i, input ->
                    OutlinedTextField(
                        value = fields[i],
                        onValueChange = { fields[i] = it },
                        label = { Text(input.name) },
                        singleLine = true,
                        isError = parsed[i] == null,
                        supportingText = { Text("${show(input.min, input.integer)} to ${show(input.max, input.integer)}") },
                        keyboardOptions = KeyboardOptions(keyboardType = if (input.integer) KeyboardType.Number else KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (def.inputs.isNotEmpty()) {
                    TextButton(onClick = { def.inputs.forEachIndexed { i, input -> fields[i] = show(input.default, input.integer) } }) { Text("Defaults") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = parsed.all { it != null }, onClick = { onSave(parsed.map { it!! }) }) { Text("Apply") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onRemove) { Text("Remove", color = QuoteDown) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

private fun show(v: Double, integer: Boolean) = if (integer || v == Math.floor(v)) v.toLong().toString() else v.toString()
