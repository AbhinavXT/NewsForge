package com.abhinavxt.newsforge.ui.desk

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.desk.DeskMessage
import com.abhinavxt.newsforge.core.desk.DeskSuggester
import com.abhinavxt.newsforge.core.desk.deskView
import com.abhinavxt.newsforge.data.DeskPreferences
import com.abhinavxt.newsforge.data.DeskRepository
import com.abhinavxt.newsforge.data.desk.DeskJob
import com.abhinavxt.newsforge.data.desk.DeskTerminal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DeskUiState(
    val messages: List<DeskMessage> = emptyList(),
    val unread: Int = 0,
    val nowMillis: Long = 0L,
    /** Lines typed before, newest first, for one-tap reuse. */
    val recentCommands: List<String> = emptyList(),
    /** Commands still being answered. */
    val running: List<DeskJob> = emptyList(),
    /** What to say under a question the app closed on, by message id. */
    val lost: Map<String, String> = emptyMap(),
)

class DeskViewModel(
    private val repository: DeskRepository,
    private val terminal: DeskTerminal,
    private val preferences: DeskPreferences,
    suggestions: Flow<DeskSuggester>,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    /** Bumped on a change so the flow re-reads SharedPreferences, which do not emit. */
    private val revision = MutableStateFlow(0)

    /** One at a time and in order: each write of the recent lines reads the one before. */
    private val recentWrites = Dispatchers.Default.limitedParallelism(1)

    val uiState: StateFlow<DeskUiState> = combine(
        repository.recent(),
        repository.unreadCount(),
        revision,
        terminal.running,
        terminal.unstored,
    ) { messages, unread, _, running, unstored ->
        val view = deskView(messages, running.mapTo(HashSet()) { it.key }, unstored, terminal.startedAt)
        DeskUiState(view.messages, unread, clock(), preferences.recentCommands, running, view.lost)
    }
        // Also keeps the SharedPreferences read above off the main thread.
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeskUiState())

    val suggester: StateFlow<DeskSuggester> =
        suggestions.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeskSuggester())

    fun clearRecentCommands() {
        viewModelScope.launch(recentWrites) {
            preferences.recentCommands = emptyList()
            revision.value += 1
        }
    }

    fun markAllRead() {
        viewModelScope.launch { repository.markAllRead() }
    }

    fun send(text: String) {
        val line = text.trim()
        if (line.isEmpty()) return
        terminal.send(line)
        viewModelScope.launch(recentWrites) {
            preferences.rememberCommand(line)
            revision.value += 1
        }
    }

    fun cancel(key: String) = terminal.cancel(key)

    companion object {
        fun factory(
            repository: DeskRepository,
            terminal: DeskTerminal,
            preferences: DeskPreferences,
            suggestions: Flow<DeskSuggester>,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { DeskViewModel(repository, terminal, preferences, suggestions) }
        }
    }
}
