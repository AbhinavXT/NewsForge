package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.quote.IndexNames
import com.abhinavxt.newsforge.ui.components.ScreenGutter

/** The NSE indices a company is in; a tap shows them all. */
@Composable
internal fun IndexLine(symbol: String, names: List<String>?) {
    var all by rememberSaveable(symbol) { mutableStateOf(false) }
    val tap = if (IndexNames.hasMore(names)) {
        Modifier.clickable(onClickLabel = if (all) "show fewer" else "show all", role = Role.Button) { all = !all }
    } else {
        Modifier
    }
    Box(
        Modifier.fillMaxWidth().then(tap).heightIn(min = 48.dp).padding(horizontal = ScreenGutter, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(IndexNames.line(names, all), style = MaterialTheme.typography.bodyMedium)
    }
}
