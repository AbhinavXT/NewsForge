@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.news.BrokerCall
import com.abhinavxt.newsforge.core.news.BrokerShown
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500

/**
 * The stock's broker calls as one card: the range, how many say buy, hold and sell, and each call on tap.
 *
 * @param onSetOpen null where the card stays open.
 * @param opened the page's open entries; a call's versions are kept there under "call:" and its first id.
 */
@Composable
internal fun BrokerCard(
    shown: BrokerShown,
    symbol: String,
    nowMillis: Long,
    open: Boolean,
    onSetOpen: ((Boolean) -> Unit)?,
    opened: Set<String>,
    onSetOpened: (Set<String>) -> Unit,
    onOpen: (NewsVersion) -> Unit,
    onSetSaved: (String, Boolean) -> Unit,
) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
        FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { heading() }, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("BROKER CALLS", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(shown.countLine(), style = MaterialTheme.typography.labelMedium, color = Chalk500)
        }
        shown.rangeLine()?.let { Text(it, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium) }
        shown.ratingLine()?.let { Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium) }
        shown.noRangeLine()?.let { Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        shown.incompleteLine()?.let { Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text("Read from headlines, so check the story.", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall, color = Chalk500)
        if (onSetOpen != null) {
            val action = "${if (open) "Hide" else "Show"} broker calls on $symbol"
            TextButton(
                onClick = { onSetOpen(!open) },
                modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp).semantics {
                    contentDescription = action
                    stateDescription = if (open) "Expanded" else "Collapsed"
                },
            ) {
                Text(if (open) "Hide calls" else "Show calls", Modifier.clearAndSetSemantics {})
            }
        }
        if (!open) return@NfCard
        val calls: @Composable (List<BrokerCall>) -> Unit = { list ->
            for (call in list) CallRow(shown, call, nowMillis, opened, onSetOpened, onOpen, onSetSaved)
        }
        calls(shown.view.calls)
        if (shown.view.earlier.isNotEmpty()) {
            Part("Earlier, replaced by a newer call")
            calls(shown.view.earlier)
        }
        if (shown.view.older.isNotEmpty()) {
            Part("Older than 4 months, or undated")
            calls(shown.view.older)
        }
    }
}

@Composable
private fun Part(title: String) {
    Text(
        title,
        Modifier.fillMaxWidth().padding(top = 14.dp).semantics { heading() },
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** One call, read as one line; a tap opens its newest headline. */
@Composable
private fun CallRow(
    shown: BrokerShown,
    call: BrokerCall,
    nowMillis: Long,
    opened: Set<String>,
    onSetOpened: (Set<String>) -> Unit,
    onOpen: (NewsVersion) -> Unit,
    onSetSaved: (String, Boolean) -> Unit,
) {
    val told = call.versions.first()
    // One headline can hold two brokers' calls, so the broker is part of the key.
    val key = "call:${told.id}:${call.broker}"
    val all = key in opened
    // Web stories are not stored, so there is nothing of theirs to save.
    val saved = call.versions.filter { it.saved }.mapNotNull { it.clusterId }.distinct()
    val toSave = call.versions.firstNotNullOfOrNull { it.clusterId }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(role = Role.Button) { onOpen(told) }.heightIn(min = 48.dp).padding(vertical = 4.dp)) {
                Text(shown.callLine(call, nowMillis), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                call.leftOut?.let {
                    Text("Target not counted: ${it.words}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    told.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (told.read) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
            }
            if (toSave != null) {
                IconButton(
                    onClick = {
                        when (saved.size) {
                            0 -> onSetSaved(toSave, true)
                            1 -> onSetSaved(saved.single(), false)
                            // With several, each version has its own star.
                            else -> onSetOpened(opened + key)
                        }
                    },
                ) {
                    Icon(
                        painter = painterResource(if (saved.isNotEmpty()) R.drawable.ic_star else R.drawable.ic_star_border),
                        contentDescription = when (saved.size) {
                            0 -> "Save"
                            1 -> "Remove from saved"
                            else -> "Saved in ${saved.size} headlines, show them"
                        },
                        tint = if (saved.isNotEmpty()) MaterialTheme.colorScheme.primary else Chalk500,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        if (call.versions.size > 1) {
            val action = "${if (all) "Hide" else "Show"} all ${call.versions.size} headlines of ${call.broker ?: "this call"}"
            TextButton(
                onClick = { onSetOpened(if (all) opened - key else opened + key) },
                modifier = Modifier.heightIn(min = 48.dp).semantics {
                    contentDescription = action
                    stateDescription = if (all) "Expanded" else "Collapsed"
                },
            ) {
                Text(if (all) "Hide headlines" else "All ${call.versions.size} headlines", Modifier.clearAndSetSemantics {})
            }
            if (all) for (version in call.versions) VersionRow(version, nowMillis, onOpen, onSetSaved)
        }
    }
}
