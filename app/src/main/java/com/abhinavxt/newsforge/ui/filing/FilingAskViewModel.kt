package com.abhinavxt.newsforge.ui.filing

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
import com.abhinavxt.newsforge.core.assist.FilingAsk
import com.abhinavxt.newsforge.data.AssistantAnswer
import com.abhinavxt.newsforge.data.AssistantModel
import com.abhinavxt.newsforge.data.AssistantRepository
import com.abhinavxt.newsforge.data.AssistantService
import com.abhinavxt.newsforge.data.ChatTurn
import com.abhinavxt.newsforge.data.FilingDocuments
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class FilingAskUiState(
    val turns: List<ChatTurn> = emptyList(),
    val thinking: Boolean = false,
    val error: String? = null,
    val hasKey: Boolean = false,
    val model: AssistantModel = AssistantModel.OPUS,
    /** What of the document goes with a question; null while it is being read. */
    val plan: FilingAsk.Plan? = null,
)

/** The questions about one PDF. Kept by its link, like the questions about an article. */
class FilingAskViewModel(
    private val assistant: AssistantRepository,
    private val documents: FilingDocuments,
    private val title: String?,
    private val symbol: String?,
) : ViewModel() {
    private val state = MutableStateFlow(
        FilingAskUiState(hasKey = assistant.apiKey.value.isNotBlank(), model = assistant.model.value),
    )
    val uiState: StateFlow<FilingAskUiState> = state.asStateFlow()

    /** What is typed and not yet sent. */
    var field by mutableStateOf("")

    private var answeredBy: AssistantService? = null

    /** The document's words are read once. */
    private var reading: Deferred<FilingAsk.Plan>? = null

    init {
        viewModelScope.launch {
            combine(assistant.model, assistant.apiKey) { model, key -> model to key.isNotBlank() }.collect { (model, hasKey) ->
                state.update { it.copy(model = model, hasKey = hasKey, error = null) }
            }
        }
    }

    fun read(file: File, pages: Int): Deferred<FilingAsk.Plan> = reading ?: viewModelScope.async {
        FilingAsk.plan(documents.textIn(file), pages, file.length()).also { plan -> state.update { it.copy(plan = plan) } }
    }.also { reading = it }

    fun newChat() {
        if (state.value.thinking) return
        state.update { it.copy(turns = emptyList(), error = null) }
    }

    fun send(file: File, pages: Int) {
        if (state.value.thinking) return
        val sent = AskField.send(field)
        field = sent.field
        sent.question?.let { ask(it, file, pages) }
    }

    fun ask(question: String, file: File, pages: Int) {
        if (state.value.thinking) return
        val before = state.value.turns
        val asked = ChatTurn(true, question)
        val planned = read(file, pages)
        state.update { it.copy(turns = ArticleAsk.carried(before, answeredBy, it.model.service) + asked, thinking = true, error = null) }
        viewModelScope.launch {
            val plan = planned.await()
            // Only now, as the service may have been changed during the wait.
            val service = assistant.model.value.service
            val turns = ArticleAsk.carried(before, answeredBy, service) + asked
            state.update { it.copy(turns = turns) }
            val answer = if (plan == FilingAsk.Plan.TooLarge) {
                AssistantAnswer.Failed("This PDF is too large to send.")
            } else {
                // The document and the chat only: nothing of the reader's own goes with them.
                assistant.ask(
                    turns,
                    FilingAsk.data(title, symbol, plan),
                    instructions = FilingAsk.INSTRUCTIONS,
                    attached = file.takeIf { plan is FilingAsk.Plan.WholeFile },
                )
            }
            when (answer) {
                is AssistantAnswer.Ok -> {
                    answeredBy = service
                    state.update { it.copy(turns = it.turns + ChatTurn(false, answer.text), thinking = false) }
                }
                is AssistantAnswer.Failed -> {
                    field = AskField.failed(field, question)
                    state.update { it.copy(turns = before, thinking = false, error = answer.message) }
                }
            }
        }
    }

    companion object {
        fun factory(app: AppContainer, title: String?, symbol: String?): ViewModelProvider.Factory = viewModelFactory { initializer {
            FilingAskViewModel(app.assistantRepository, app.filingDocuments, title, symbol)
        } }
    }
}
