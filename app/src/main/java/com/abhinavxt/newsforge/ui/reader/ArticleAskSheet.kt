package com.abhinavxt.newsforge.ui.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.assist.ArticleAsk
import com.abhinavxt.newsforge.core.assist.RelatedReports
import com.abhinavxt.newsforge.core.reader.ReaderArticle
import com.abhinavxt.newsforge.data.AssistantService
import com.abhinavxt.newsforge.ui.ask.AskSheet

/** Questions about the article on the screen. */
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
    LaunchedEffect(state.hasKey) { if (state.hasKey) vm.gather(article) }
    AskSheet(
        subject = article.title,
        notes = listOfNotNull(
            "Answered by ${state.model.label}",
            state.alsoRead,
            if (state.model.service == AssistantService.CLAUDE) "Each question is charged to your Claude key and sends this article to Anthropic."
            // Both Gemini models offered are on the free plan.
            else "On Gemini's free plan, Google may use what is sent, this article included, to improve its products.",
            "This article is long: only its first part is sent.".takeIf { cut },
        ),
        noKey = "Questions about an article are answered with your own Gemini or Claude key. Add one in Ask NewsForge, then come back.",
        turns = state.turns,
        thinking = state.thinking,
        thinkingNote = if (state.gathering) "Reading other reports…" else "Reading the article and thinking…",
        error = state.error,
        hasKey = state.hasKey,
        canAsk = true,
        suggestions = ArticleAsk.SUGGESTIONS + listOfNotNull(RelatedReports.SUGGESTION.takeIf { state.alsoRead != null }),
        placeholder = "Ask about this article…",
        field = vm.field,
        onField = { vm.field = it },
        onSend = { vm.send(article, publishedAt) },
        onAsk = { vm.ask(it, article, publishedAt) },
        onNewChat = { vm.newChat(article) },
        onSetUp = onSetUp,
        onDismiss = onDismiss,
    )
}
