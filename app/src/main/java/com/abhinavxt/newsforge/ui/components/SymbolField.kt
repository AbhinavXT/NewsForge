package com.abhinavxt.newsforge.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import java.util.Locale

/**
 * A box for one stock's ticker that suggests companies as you type, by ticker or by name.
 * Every place that takes a ticker uses this one.
 *
 * @param extra names the company list lacks, such as the indices with options.
 * @param onPick called with a chosen suggestion; by default it only fills the box.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SymbolField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    extra: List<String> = emptyList(),
    onDone: (() -> Unit)? = null,
    onPick: (String) -> Unit = onValueChange,
) {
    val directory = (LocalContext.current.applicationContext as NewsForgeApp).container.symbolDirectory
    var open by remember { mutableStateOf(false) }
    var matches by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(value, open) {
        if (open) {
            matches = extra.filter { value.isNotBlank() && it.startsWith(value.trim()) }.map { it to "Index" } +
                directory.search(value).map { it.symbol to it.name }
        }
    }
    val showing = open && matches.isNotEmpty()
    ExposedDropdownMenuBox(expanded = showing, onExpandedChange = {}, modifier = modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = {
                open = true
                onValueChange(it.uppercase(Locale.US).filter { c -> c.isLetterOrDigit() || c in "&- " })
            },
            label = { Text(label) },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                imeAction = if (onDone != null) ImeAction.Go else ImeAction.Default,
            ),
            keyboardActions = KeyboardActions(onGo = { open = false; onDone?.invoke() }),
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable, enabled),
        )
        ExposedDropdownMenu(expanded = showing, onDismissRequest = { open = false }) {
            matches.forEach { (symbol, name) ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(symbol, style = NumStyle, fontWeight = FontWeight.Bold)
                            Text(name, style = MaterialTheme.typography.labelSmall, color = Chalk500, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    onClick = { open = false; onPick(symbol) },
                )
            }
        }
    }
}
