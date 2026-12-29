package com.abhinavxt.newsforge.ui.desk

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.desk.AskSetup
import com.abhinavxt.newsforge.core.desk.DeskFilter
import com.abhinavxt.newsforge.core.desk.DeskMessage
import com.abhinavxt.newsforge.core.desk.DeskPins
import com.abhinavxt.newsforge.core.desk.DeskSchedule
import com.abhinavxt.newsforge.core.desk.DeskSchedules
import com.abhinavxt.newsforge.core.desk.DeskShortcutList
import com.abhinavxt.newsforge.core.desk.DeskSuggester
import com.abhinavxt.newsforge.core.desk.deskView
import com.abhinavxt.newsforge.core.desk.joinsRecent
import com.abhinavxt.newsforge.data.DeskPreferences
import com.abhinavxt.newsforge.data.DeskRepository
import com.abhinavxt.newsforge.data.DeskShortcuts
import com.abhinavxt.newsforge.data.desk.DeskJob
import com.abhinavxt.newsforge.data.desk.DeskTerminal
import com.abhinavxt.newsforge.work.DeskScheduling
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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
    /** The chip [messages] were read for. */
    val filter: DeskFilter = DeskFilter.ALL,
    /** Lines the reader pinned, in their order. */
    val pins: List<String> = emptyList(),
    /** Commands set to run by themselves, in the order they were added; null until they have been read. */
    val schedules: List<DeskSchedule>? = null,
    /** The last change to [pins] or [schedules] did not reach the disk. */
    val saveFailed: Boolean = false,
    /** How Ask NewsForge is set up; null until it has been read. */
    val ask: AskSetup? = null,
)

class DeskViewModel(
    private val repository: DeskRepository,
    private val terminal: DeskTerminal,
    private val preferences: DeskPreferences,
    suggestions: Flow<DeskSuggester>,
    /** Asked for off the main thread: the first call reads a file. */
    shortcutStore: () -> DeskShortcuts,
    private val scheduling: DeskScheduling,
    askSetup: Flow<AskSetup>,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val shortcuts by lazy(shortcutStore)

    private val saveFailed = MutableStateFlow(false)

    /** One write at a time, in the order they were asked for. */
    private val shortcutWrites = Dispatchers.IO.limitedParallelism(1)

    /** Bumped on a change so the flow re-reads SharedPreferences, which do not emit. */
    private val revision = MutableStateFlow(0)

    /** One at a time and in order: each write of the recent lines reads the one before. */
    private val recentWrites = Dispatchers.Default.limitedParallelism(1)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val log: Flow<DeskUiState> = combine(
        repository.filter.flatMapLatest { filter -> repository.recent(filter).map { filter to it } },
        repository.unreadCount(),
        revision,
        terminal.running,
        terminal.unstored,
    ) { (filter, messages), unread, _, running, unstored ->
        val view = deskView(messages, running.mapTo(HashSet()) { it.key }, unstored, terminal.startedAt)
        DeskUiState(view.messages, unread, clock(), preferences.recentCommands, running, view.lost, filter)
    }

    val uiState: StateFlow<DeskUiState> = combine(log, flow { emitAll(shortcuts.state) }, saveFailed, askSetup) { state, saved, failed, ask ->
        state.copy(pins = saved.pins, schedules = saved.schedules, saveFailed = failed, ask = ask)
    }
        // Also keeps the SharedPreferences read above off the main thread.
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeskUiState(filter = repository.filter.value))

    val suggester: StateFlow<DeskSuggester> =
        suggestions.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeskSuggester())

    fun clearRecentCommands() {
        viewModelScope.launch(recentWrites) {
            preferences.recentCommands = emptyList()
            revision.value += 1
        }
    }

    fun show(filter: DeskFilter) {
        repository.filter.value = filter
    }

    fun markAllRead() {
        viewModelScope.launch { repository.markAllRead() }
    }

    fun send(text: String) {
        val line = text.trim()
        if (line.isEmpty()) return
        // The answer has to be somewhere the reader is looking.
        if (repository.filter.value != DeskFilter.MINE) show(DeskFilter.ALL)
        terminal.send(line)
        if (!joinsRecent(line)) return
        viewModelScope.launch(recentWrites) {
            preferences.rememberCommand(line)
            revision.value += 1
        }
    }

    fun cancel(key: String) = terminal.cancel(key)

    fun pin(line: String) = changePins { DeskPins.add(it, line) }

    fun unpin(line: String) = changePins { it - line }

    /** By the line, not its place: a second tap can arrive before the first has moved it. */
    fun movePin(line: String, by: Int) = changePins { DeskPins.move(it, it.indexOf(line), by) }

    fun addSchedule(line: String, minuteOfDay: Int) = changeSchedules {
        DeskSchedules.add(it, DeskSchedule("new", line, minuteOfDay))
    }

    fun changeSchedule(id: String, line: String, minuteOfDay: Int) = changeSchedules { DeskSchedules.change(it, id, line, minuteOfDay) }

    fun switchSchedule(id: String, on: Boolean) = changeSchedules { list -> list.map { if (it.id == id) it.copy(on = on) else it } }

    fun removeSchedule(id: String) = changeSchedules { list -> list.filterNot { it.id == id } }

    fun forgetSaveFailure() {
        saveFailed.value = false
    }

    private fun changePins(change: (List<String>) -> List<String>) = save { it.copy(pins = change(it.pins)) }

    /** Saved first; then what differs is told to the scheduler, so that it takes effect at once. */
    private fun changeSchedules(change: (List<DeskSchedule>) -> List<DeskSchedule>) {
        var before = emptyList<DeskSchedule>()
        var after = emptyList<DeskSchedule>()
        save(
            done = {
                (after - before.toSet()).forEach(scheduling.set)
                val kept = after.mapTo(HashSet()) { it.id }
                before.filterNot { it.id in kept }.forEach { scheduling.remove(it.id) }
            },
        ) {
            before = it.schedules
            after = change(it.schedules)
            it.copy(schedules = after)
        }
    }

    private fun save(done: () -> Unit = {}, change: (DeskShortcutList) -> DeskShortcutList) {
        viewModelScope.launch(shortcutWrites) {
            val saved = shortcuts.update(change)
            saveFailed.value = !saved
            if (saved) done()
        }
    }

    companion object {
        fun factory(
            repository: DeskRepository,
            terminal: DeskTerminal,
            preferences: DeskPreferences,
            suggestions: Flow<DeskSuggester>,
            shortcuts: () -> DeskShortcuts,
            scheduling: DeskScheduling,
            askSetup: Flow<AskSetup>,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { DeskViewModel(repository, terminal, preferences, suggestions, shortcuts, scheduling, askSetup) }
        }
    }
}
