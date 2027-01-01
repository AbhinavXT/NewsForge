package com.abhinavxt.newsforge.ui.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.assist.ArticleAsk
import com.abhinavxt.newsforge.core.assist.AskField
import com.abhinavxt.newsforge.core.assist.RelatedReports
import com.abhinavxt.newsforge.core.reader.ReaderArticle
import com.abhinavxt.newsforge.data.ArticleSources
import com.abhinavxt.newsforge.data.AssistantAnswer
import com.abhinavxt.newsforge.data.AssistantModel
import com.abhinavxt.newsforge.data.AssistantRepository
import com.abhinavxt.newsforge.data.AssistantService
import com.abhinavxt.newsforge.data.ChatTurn
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ArticleAskUiState(
    val turns: List<ChatTurn> = emptyList(),
    val thinking: Boolean = false,
    val error: String? = null,
    val hasKey: Boolean = false,
    val model: AssistantModel = AssistantModel.OPUS,
    /** What was read besides the article; null until gathered, and when there was nothing. */
    val alsoRead: String? = null,
    /** A question is waiting for the other reports. */
    val gathering: Boolean = false,
)

/**
 * The questions about one article. Kept by the article's address, so closing the sheet or
 * turning the phone loses neither the chat nor a question on its way.
 */
class ArticleAskViewModel(
    private val assistant: AssistantRepository,
    private val sources: RelatedReports.Sources,
    /** The address the feed knows the article by. */
    private val url: String,
) : ViewModel() {
    private val state = MutableStateFlow(
        ArticleAskUiState(hasKey = assistant.apiKey.value.isNotBlank(), model = assistant.model.value),
    )
    val uiState: StateFlow<ArticleAskUiState> = state.asStateFlow()

    /** What is typed and not yet sent. */
    var field by mutableStateOf("")

    private var answeredBy: AssistantService? = null

    /** The chat's other reports, gathered once, so every question of it reads the same. */
    private var related: Deferred<RelatedReports.Sent>? = null

    init {
        viewModelScope.launch {
            combine(assistant.model, assistant.apiKey) { model, key -> model to key.isNotBlank() }.collect { (model, hasKey) ->
                // Runs only when one of them changes, and an error about the one before says nothing about the new one.
                state.update { it.copy(model = model, hasKey = hasKey, error = null) }
            }
        }
    }

    fun newChat(article: ReaderArticle) {
        if (state.value.thinking) return
        forget()
        state.update { it.copy(turns = emptyList(), error = null) }
        gather(article)
    }

    /** Starts the gathering for this chat, unless it has started. */
    fun gather(article: ReaderArticle): Deferred<RelatedReports.Sent> = related ?: viewModelScope.async {
        val sent = try {
            val found = RelatedReports.gather(sources, url, article.url)
            RelatedReports.compose(found, article.title, System.currentTimeMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The question goes with the article alone.
            RelatedReports.Sent()
        }
        state.update { it.copy(alsoRead = sent.alsoRead) }
        sent
    }.also { related = it }

    private fun forget() {
        related?.cancel()
        related = null
        state.update { it.copy(alsoRead = null) }
    }

    fun send(article: ReaderArticle, publishedAt: Long?) {
        if (state.value.thinking) return
        val sent = AskField.send(field)
        field = sent.field
        sent.question?.let { ask(it, article, publishedAt) }
    }

    fun ask(question: String, article: ReaderArticle, publishedAt: Long?) {
        if (state.value.thinking) return
        val before = state.value.turns
        val asked = ChatTurn(true, question)
        val gathered = gather(article)
        state.update { it.copy(turns = ArticleAsk.carried(before, answeredBy, it.model.service) + asked, thinking = true, gathering = !gathered.isCompleted, error = null) }
        viewModelScope.launch {
            val others = gathered.await().text
            // Only now, as the service may have been changed during the wait.
            val service = assistant.model.value.service
            val turns = ArticleAsk.carried(before, answeredBy, service) + asked
            state.update { it.copy(turns = turns, gathering = false) }
            // Public reports and the chat only: nothing of the reader's own goes with them.
            val data = listOf(ArticleAsk.data(article, publishedAt).text, others).filter { it.isNotEmpty() }.joinToString("\n\n")
            val answer = assistant.ask(turns, data, instructions = ArticleAsk.INSTRUCTIONS)
            when (answer) {
                is AssistantAnswer.Ok -> {
                    answeredBy = service
                    state.update { it.copy(turns = it.turns + ChatTurn(false, answer.text), thinking = false) }
                }
                is AssistantAnswer.Failed -> {
                    field = AskField.failed(field, question)
                    // A chat that never began and found nothing, as when offline, looks again next time.
                    if (before.isEmpty() && others.isEmpty()) forget()
                    // The chat as it was, also when this question had started a new one.
                    state.update { it.copy(turns = before, thinking = false, error = answer.message) }
                }
            }
        }
    }

    companion object {
        fun factory(app: AppContainer, url: String): ViewModelProvider.Factory = viewModelFactory { initializer {
            val sources = ArticleSources(app.repository, app.readerRepository, app.researchRepository, app.symbolDirectory)
            ArticleAskViewModel(app.assistantRepository, sources, url)
        } }
    }
}
