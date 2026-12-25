package com.abhinavxt.newsforge.ui.desk

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.desk.DeskMessage
import com.abhinavxt.newsforge.data.DeskPreferences
import com.abhinavxt.newsforge.data.DeskRepository
import kotlinx.coroutines.Dispatchers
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
)

class DeskViewModel(
    private val repository: DeskRepository,
    private val preferences: DeskPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    /** Bumped on a change so the flow re-reads SharedPreferences, which do not emit. */
    private val revision = MutableStateFlow(0)

    val uiState: StateFlow<DeskUiState> = combine(
        repository.recent(),
        repository.unreadCount(),
        revision,
    ) { messages, unread, _ ->
        DeskUiState(messages, unread, clock(), preferences.recentCommands)
    }
        // Also keeps the SharedPreferences read above off the main thread.
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeskUiState())

    fun clearRecentCommands() {
        preferences.recentCommands = emptyList()
        revision.value += 1
    }

    fun markAllRead() {
        viewModelScope.launch { repository.markAllRead() }
    }

    fun send(text: String) {
        val line = text.trim()
        if (line.isEmpty()) return
        viewModelScope.launch {
            repository.command(line)
            preferences.rememberCommand(line)
            revision.value += 1
        }
    }

    companion object {
        fun factory(
            repository: DeskRepository,
            preferences: DeskPreferences,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { DeskViewModel(repository, preferences) }
        }
    }
}
