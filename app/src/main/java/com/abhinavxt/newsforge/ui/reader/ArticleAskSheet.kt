@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.abhinavxt.newsforge.ui.reader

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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.assist.ArticleAsk
import com.abhinavxt.newsforge.core.assist.RelatedReports
import com.abhinavxt.newsforge.core.reader.ReaderArticle
import com.abhinavxt.newsforge.data.AssistantService
import com.abhinavxt.newsforge.ui.ask.Bubble
import com.abhinavxt.newsforge.ui.ask.SHORT_WINDOW
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfBottomSheet
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500

/**
 * Questions about the article on the screen.
 *
 * Only the field stays put; the rest scrolls, so that it is still above the keyboard with
 * large text or a phone on its side.
 *
 * @param onSetUp goes to where the keys are set.
 */
@Composable
fun ArticleAskSheet(
    vm: ArticleAskViewModel,
    article: ReaderArticle,
    publishedAt: Long?,
    onSetUp: () -> Unit,
    onDismiss: () -> Unit,
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val cut = remember(article, publishedAt) { ArticleAsk.data(article, publishedAt).cut }
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < SHORT_WINDOW
    NfBottomSheet(onDismiss = onDismiss, containerColor = MaterialTheme.colorScheme.background) {
        val list = rememberLazyListState()
        LaunchedEffect(state.hasKey) { if (state.hasKey) vm.gather(article) }
        // The first item is everything above the chat, so turn n is item n + 1.
        LaunchedEffect(state.turns.size, state.thinking, state.error) {
            val said = state.turns.size + (if (state.thinking) 1 else 0)
            when {
                state.error != null -> list.animateScrollToItem(1 + said)
                said > 0 -> list.animateScrollToItem(said)
            }
        }
        Column(Modifier.fillMaxHeight().imePadding()) {
            LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(bottom = 8.dp)) {
                item(key = "head") {
                    Column(Modifier.padding(horizontal = ScreenGutter)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Ask AI", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                            if (state.turns.isNotEmpty() && !state.thinking) IconCircleButton(R.drawable.ic_refresh, "New chat", onClick = { vm.newChat(article) })
                            IconCircleButton(R.drawable.ic_close, "Close", onClick = onDismiss, modifier = Modifier.padding(start = 8.dp))
                        }
                        Text(article.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                        if (state.hasKey) {
                            Note("Answered by ${state.model.label}")
                            state.alsoRead?.let { Note(it) }
                            Note(
                                if (state.model.service == AssistantService.CLAUDE) "Each question is charged to your Claude key and sends this article to Anthropic."
                                // Both Gemini models offered are on the free plan.
                                else "On Gemini's free plan, Google may use what is sent, this article included, to improve its products.",
                            )
                            if (cut) Note("This article is long: only its first part is sent.")
                        } else {
                            Text(
                                "Questions about an article are answered with your own Gemini or Claude key. Add one in Ask NewsForge, then come back.",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 16.dp),
                            )
                            TonalButton("Set up Ask NewsForge", onClick = onSetUp, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                        }
                    }
                }
                itemsIndexed(state.turns, key = { i, _ -> "turn$i" }) { _, turn -> Bubble(turn) }
                if (state.thinking) {
                    item(key = "thinking") {
                        Column(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
                            Note(if (state.gathering) "Reading other reports…" else "Reading the article and thinking…")
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                    }
                }
                state.error?.let { e ->
                    item(key = "error") {
                        Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp))
                    }
                }
                if (state.hasKey && state.turns.isEmpty()) {
                    item(key = "suggest") {
                        FlowRow(
                            Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val others = listOfNotNull(RelatedReports.SUGGESTION.takeIf { state.alsoRead != null })
                            for (s in ArticleAsk.SUGGESTIONS + others) NfChip(s, selected = false, onClick = { vm.ask(s, article, publishedAt) })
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
            if (state.hasKey) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = if (short) 4.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = vm.field,
                        onValueChange = { vm.field = it },
                        placeholder = { Text("Ask about this article…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.weight(1f),
                        maxLines = if (short) 1 else 4,
                    )
                    IconCircleButton(
                        R.drawable.ic_send, "Send",
                        onClick = { vm.send(article, publishedAt) },
                        enabled = vm.field.isNotBlank() && !state.thinking,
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
