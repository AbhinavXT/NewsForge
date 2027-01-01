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
import com.abhinavxt.newsforge.core.reader.ReaderArticle
import com.abhinavxt.newsforge.data.AssistantAnswer
import com.abhinavxt.newsforge.data.AssistantModel
import com.abhinavxt.newsforge.data.AssistantRepository
import com.abhinavxt.newsforge.data.AssistantService
import com.abhinavxt.newsforge.data.ChatTurn
import com.abhinavxt.newsforge.di.AppContainer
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
)

/**
 * The questions about one article. Kept by the article's address, so closing the sheet or
 * turning the phone loses neither the chat nor a question on its way.
 */
class ArticleAskViewModel(private val assistant: AssistantRepository) : ViewModel() {
    private val state = MutableStateFlow(
        ArticleAskUiState(hasKey = assistant.apiKey.value.isNotBlank(), model = assistant.model.value),
    )
    val uiState: StateFlow<ArticleAskUiState> = state.asStateFlow()

    /** What is typed and not yet sent. */
    var field by mutableStateOf("")

    private var answeredBy: AssistantService? = null

    init {
        viewModelScope.launch {
            combine(assistant.model, assistant.apiKey) { model, key -> model to key.isNotBlank() }.collect { (model, hasKey) ->
                // Runs only when one of them changes, and an error about the one before says nothing about the new one.
                state.update { it.copy(model = model, hasKey = hasKey, error = null) }
            }
        }
    }

    fun newChat() {
        if (state.value.thinking) return
        state.update { it.copy(turns = emptyList(), error = null) }
    }

    fun send(article: ReaderArticle, publishedAt: Long?) {
        if (state.value.thinking) return
        val sent = AskField.send(field)
        field = sent.field
        sent.question?.let { ask(it, article, publishedAt) }
    }

    fun ask(question: String, article: ReaderArticle, publishedAt: Long?) {
        if (state.value.thinking) return
        val service = assistant.model.value.service
        val before = state.value.turns
        val turns = ArticleAsk.carried(before, answeredBy, service) + ChatTurn(true, question)
        state.update { it.copy(turns = turns, thinking = true, error = null) }
        viewModelScope.launch {
            // The article and the chat only: nothing of the reader's own goes with them.
            val answer = assistant.ask(turns, ArticleAsk.data(article, publishedAt).text, instructions = ArticleAsk.INSTRUCTIONS)
            when (answer) {
                is AssistantAnswer.Ok -> {
                    answeredBy = service
                    state.update { it.copy(turns = it.turns + ChatTurn(false, answer.text), thinking = false) }
                }
                is AssistantAnswer.Failed -> {
                    field = AskField.failed(field, question)
                    // The chat as it was, also when this question had started a new one.
                    state.update { it.copy(turns = before, thinking = false, error = answer.message) }
                }
            }
        }
    }

    companion object {
        fun factory(app: AppContainer): ViewModelProvider.Factory = viewModelFactory { initializer { ArticleAskViewModel(app.assistantRepository) } }
    }
}
