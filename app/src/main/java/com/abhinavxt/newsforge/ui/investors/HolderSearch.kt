package com.abhinavxt.newsforge.ui.investors

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.research.FoundHolder
import com.abhinavxt.newsforge.core.research.HolderIndex
import com.abhinavxt.newsforge.core.research.Shareholders
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import java.util.Locale

/** A search by name over the filings already read, and what each name found holds. Asks nothing of anyone. */
internal fun LazyListScope.holderSearch(
    index: HolderIndex?,
    query: String,
    onQuery: (String) -> Unit,
    followed: List<String>,
    onFollow: (String, Boolean) -> Unit,
) {
    item(key = "search") {
        OutlinedTextField(
            query, onQuery, Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
            label = { Text("Search holders by name") }, singleLine = true,
        )
    }
    if (query.isBlank() || index == null) return
    val matches = index.search(query)
    item(key = "search-scope") {
        val found = matches.size
        Column(Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp)) {
            index.quarter?.let {
                val read = if (index.companies == 1) "1 company" else "${index.companies} companies"
                Text("In the $read read, quarter ended ${QUARTER.format(it)}, holders of 1% or more.", style = MaterialTheme.typography.bodySmall)
            }
            if (index.otherQuarter > 0) Text("${index.otherQuarter} of them are read to another quarter, named beside the share.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            Text("The same name can be another person.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            when {
                index.tooShort(query) -> Text("Type 2 letters or more", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                found == 0 -> Text("No name found.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                found > SHOWN -> Text("Showing $SHOWN of $found names. Type more to narrow them.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            }
        }
    }
    items(matches.take(SHOWN), key = { "found:${it.key}" }) { holder -> FoundCard(holder, index, followed, onFollow) }
}

/** The whole card is the button, so that each name is one stop for a screen reader. */
@Composable
private fun FoundCard(holder: FoundHolder, index: HolderIndex, followed: List<String>, onFollow: (String, Boolean) -> Unit) {
    val known = remember(holder.key) { Shareholders.KNOWN.firstOrNull { it.owns(holder.name) } }
    val on = remember(holder.key, followed) { followed.any { Shareholders.nameWords(it).sorted().joinToString(" ") == holder.key } }
    var card = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (known == null) card = card.clickable(role = Role.Button, onClickLabel = if (on) "Stop following" else "Follow") { onFollow(holder.name, !on) }
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), contentPadding = PaddingValues(0.dp)) {
        // Merged by the click; a known investor's card has none and is merged here.
        Column((if (known == null) card else card.semantics(mergeDescendants = true) {}).padding(16.dp)) {
            Text(holder.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            holder.stakes.take(STAKES).forEach {
                val other = if (it.quarter == index.quarter) "" else ", quarter to ${QUARTER.format(it.quarter)}"
                Text("${it.symbol} %.2f%%".format(Locale.US, it.percent) + other, style = MaterialTheme.typography.bodySmall)
            }
            if (holder.stakes.size > STAKES) Text("and ${holder.stakes.size - STAKES} more companies", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            Text(
                when {
                    known != null -> "Followed already, as ${known.name}"
                    on -> "Following · tap to stop"
                    else -> "Follow"
                },
                style = MaterialTheme.typography.labelLarge, color = if (known == null) MaterialTheme.colorScheme.primary else Chalk500,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

private const val SHOWN = 20
private const val STAKES = 8
