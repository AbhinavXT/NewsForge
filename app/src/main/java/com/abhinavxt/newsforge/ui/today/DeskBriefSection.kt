package com.abhinavxt.newsforge.ui.today

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.desk.DeskBrief
import com.abhinavxt.newsforge.core.desk.DeskSignal
import com.abhinavxt.newsforge.data.DeskAnswer
import com.abhinavxt.newsforge.data.DeskRepository
import com.abhinavxt.newsforge.data.TickerForgeApi
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.symbol.DeskSignalsCard
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DeskBriefState(
    val brief: DeskBrief? = null,
    val error: String? = null,
    /** Everything the desk flagged since this time yesterday, across all companies. */
    val signals: List<DeskSignal> = emptyList(),
)

/**
 * Today's half of the desk: the pre-market brief, asked for over the API, and the events
 * the desk pushed over ntfy in the last day.
 */
class DeskBriefViewModel(
    private val api: TickerForgeApi,
    deskRepository: DeskRepository,
    clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val remote = MutableStateFlow(DeskBriefState())

    val state: StateFlow<DeskBriefState> = combine(
        remote,
        deskRepository.signals(sinceMillis = clock() - DAY_MS, limit = 100).catch { emit(emptyList()) },
    ) { r, signals -> r.copy(signals = signals) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeskBriefState())

    init {
        refresh()
    }

    fun refresh() {
        if (!api.isConfigured) return
        viewModelScope.launch {
            remote.value = when (val a = api.brief()) {
                is DeskAnswer.Ok -> remote.value.copy(brief = a.value, error = null)
                is DeskAnswer.Failed -> remote.value.copy(error = a.message)
                DeskAnswer.NotConfigured -> remote.value
            }
        }
    }

    companion object {
        private const val DAY_MS = 24L * 60 * 60 * 1000

        fun factory(api: TickerForgeApi, deskRepository: DeskRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { DeskBriefViewModel(api, deskRepository) } }
    }
}

/** Desk signals and the brief, as items for Today's list; nothing when there are neither. */
fun LazyListScope.deskBriefItems(state: DeskBriefState, onOpenSymbol: (String) -> Unit) {
    if (state.signals.isNotEmpty()) {
        item(key = "desk-signals-title") { SectionTitle("From the desk", count = state.signals.size) }
        item(key = "desk-signals") {
            DeskSignalsCard(
                state.signals.take(12),
                Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
                showSymbol = true,
                onOpenSymbol = onOpenSymbol,
            )
        }
    }
    val brief = state.brief
    if (brief != null && brief.sections.isNotEmpty()) {
        item(key = "desk-brief-title") { SectionTitle("Desk brief") }
        items(brief.sections, key = { "desk-brief-${it.id}" }) { section ->
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                Text(section.heading, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                section.body.forEach { line ->
                    Text(line, style = NumStyle, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
        if (brief.failed.isNotEmpty()) {
            item(key = "desk-brief-failed") {
                Text(
                    "Unavailable on the desk: ${brief.failed.joinToString(", ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                    modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
                )
            }
        }
    }
    state.error?.let { error ->
        item(key = "desk-brief-error") {
            Text(
                "Desk brief: $error",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
            )
        }
    }
}
