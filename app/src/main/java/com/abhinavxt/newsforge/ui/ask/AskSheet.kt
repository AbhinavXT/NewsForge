@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.abhinavxt.newsforge.ui.ask

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.data.ChatTurn
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfBottomSheet
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500

/**
 * Questions about the one thing on the screen, an article or a PDF.
 *
 * Only the field stays put; the rest scrolls, so that it is still above the keyboard with
 * large text or a phone on its side.
 *
 * @param subject what is being asked about, by name.
 * @param notes said under [subject]: who answers, and what is sent.
 * @param canAsk false when there is nothing that can be asked, which [notes] then explain.
 * @param onSetUp goes to where the keys are set.
 */
@Composable
fun AskSheet(
    subject: String,
    notes: List<String>,
    noKey: String,
    turns: List<ChatTurn>,
    thinking: Boolean,
    thinkingNote: String,
    error: String?,
    hasKey: Boolean,
    canAsk: Boolean,
    suggestions: List<String>,
    placeholder: String,
    field: String,
    onField: (String) -> Unit,
    onSend: () -> Unit,
    onAsk: (String) -> Unit,
    onNewChat: () -> Unit,
    onSetUp: () -> Unit,
    onDismiss: () -> Unit,
) {
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < SHORT_WINDOW
    NfBottomSheet(onDismiss = onDismiss, containerColor = MaterialTheme.colorScheme.background) {
        val list = rememberLazyListState()
        // The first item is everything above the chat, so turn n is item n + 1.
        LaunchedEffect(turns.size, thinking, error) {
            val said = turns.size + (if (thinking) 1 else 0)
            when {
                error != null -> list.animateScrollToItem(1 + said)
                said > 0 -> list.animateScrollToItem(said)
            }
        }
        Column(Modifier.fillMaxHeight().imePadding()) {
            LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(bottom = 8.dp)) {
                item(key = "head") {
                    Column(Modifier.padding(horizontal = ScreenGutter)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Ask AI", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                            if (turns.isNotEmpty() && !thinking) IconCircleButton(R.drawable.ic_refresh, "New chat", onClick = onNewChat)
                            IconCircleButton(R.drawable.ic_close, "Close", onClick = onDismiss, modifier = Modifier.padding(start = 8.dp))
                        }
                        Text(subject, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                        if (hasKey) {
                            notes.forEach { Note(it) }
                        } else {
                            Text(noKey, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 16.dp))
                            TonalButton("Set up Ask NewsForge", onClick = onSetUp, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                        }
                    }
                }
                itemsIndexed(turns, key = { i, _ -> "turn$i" }) { _, turn -> Bubble(turn) }
                if (thinking) {
                    item(key = "thinking") {
                        Column(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
                            Note(thinkingNote)
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                    }
                }
                error?.let { e ->
                    item(key = "error") {
                        Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp))
                    }
                }
                if (hasKey && canAsk && turns.isEmpty()) {
                    item(key = "suggest") {
                        FlowRow(
                            Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (s in suggestions) NfChip(s, selected = false, onClick = { onAsk(s) })
                        }
                    }
                }
                item(key = "note") {
                    Text(
                        "Answers are written by AI and can be wrong. They are not investment advice.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Chalk500,
                        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp),
                    )
                }
            }
            if (hasKey && canAsk) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = if (short) 4.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = field,
                        onValueChange = onField,
                        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.weight(1f),
                        maxLines = if (short) 1 else 4,
                    )
                    IconCircleButton(
                        R.drawable.ic_send, "Send",
                        onClick = onSend,
                        enabled = field.isNotBlank() && !thinking,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
}
