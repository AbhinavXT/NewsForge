package com.abhinavxt.newsforge.ui.earnings

import com.abhinavxt.newsforge.ui.components.PullFill
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.calendar.EarningsSeason
import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.ReportedResult
import com.abhinavxt.newsforge.core.calendar.UpcomingResult
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.quote.EarningsHistory
import com.abhinavxt.newsforge.core.quote.ResultsStory
import com.abhinavxt.newsforge.core.tag.Tone
import com.abhinavxt.newsforge.core.tag.Tones
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.Dot
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class EarningsUiState(
    val loading: Boolean = true,
    val upcoming: List<UpcomingResult> = emptyList(),
    val reported: List<ReportedResult> = emptyList(),
    val nowMillis: Long = System.currentTimeMillis(),
)

/**
 * Results season in one place: who reports next and how each usually takes its numbers,
 * and who just reported, with the headline's tone set against the price.
 */
class EarningsViewModel(
    private val news: NewsRepository,
    private val candles: CandleRepository,
    private val quotes: QuoteRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val state = MutableStateFlow(EarningsUiState())
    val uiState: StateFlow<EarningsUiState> = state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            state.update { it.copy(loading = true) }
            try {
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(loading = false) }
            }
        }
    }

    private suspend fun load() {
        val now = clock()
        val followed = news.watchlist().first().map { it.uppercase(Locale.US) }.toSet()
        val events = news.upcomingEvents().first()
            .filter { it.type == EventType.RESULTS && it.symbol.isNotBlank() && it.dateMillis <= now + HORIZON_MS }
            .groupBy { it.symbol.uppercase(Locale.US) }
            .map { (symbol, list) -> symbol to list.minOf { it.dateMillis } }

        val recent = news.stories().first()
            .filter { it.article.category == Category.RESULTS && it.article.publishedAt >= now - REPORTED_MS }
        val book = quotes.quotes().value
        val reported = recent
            .flatMap { s -> s.article.symbols.map { it.uppercase(Locale.US) to s } }
            .groupBy({ it.first }, { it.second })
            .map { (symbol, stories) ->
                val lead = stories.maxBy { it.article.publishedAt }
                ReportedResult(
                    symbol = symbol,
                    headline = lead.article.title,
                    source = lead.article.sourceName,
                    publishedAt = lead.article.publishedAt,
                    tone = Tones.of(lead.article.title, Category.RESULTS),
                    stories = stories.size,
                    followed = symbol in followed,
                    movePercent = book[symbol]?.changePercent,
                    link = lead.article.link,
                )
            }
            .sortedWith(compareByDescending<ReportedResult> { it.followed }.thenByDescending { it.publishedAt })

        // Reactions need bars and past results; followed names get a fetch if short, the
        // rest use whatever the phone already holds.
        val upcoming = EarningsSeason.order(events.map { (symbol, date) -> UpcomingResult(symbol, date, symbol in followed, null) })
        state.update { it.copy(upcoming = upcoming, reported = reported, nowMillis = now) }
        val withReaction = upcoming.mapIndexed { index, row ->
            if (index >= MAX_REACTIONS) return@mapIndexed row
            val stories = news.storiesForSymbol(row.symbol).first()
                .filter { it.article.category == Category.RESULTS }
                .map { ResultsStory(it.article.publishedAt, it.article.title, it.article.sourceName) }
            if (stories.isEmpty()) return@mapIndexed row
            val bars = if (row.followed) candles.dailyBars(row.symbol) else candles.series(row.symbol, CandleInterval.DAY).first()
            row.copy(reaction = EarningsSeason.reaction(EarningsHistory.of(stories, bars)))
        }
        state.update { it.copy(loading = false, upcoming = withReaction) }
    }

    companion object {
        const val HORIZON_MS = 30L * 24 * 60 * 60 * 1000
        const val REPORTED_MS = 3L * 24 * 60 * 60 * 1000
        const val MAX_REACTIONS = 20

        fun factory(news: NewsRepository, candles: CandleRepository, quotes: QuoteRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { EarningsViewModel(news, candles, quotes) } }
    }
}

@Composable
fun EarningsScreen(
    state: EarningsUiState,
    onRefresh: () -> Unit,
    onOpenSymbol: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** The numbers of everyone in [EarningsUiState.reported], side by side. */
    table: @Composable (List<ReportedResult>) -> Unit = {},
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                ScreenHeader(
                    title = "Results season",
                    subtitle = "${state.upcoming.size} due in 30 days · ${state.reported.size} reported in 3",
                    onBack = onBack,
                    actions = { IconCircleButton(R.drawable.ic_refresh, "Refresh", onClick = onRefresh) },
                )
            }
        },
    ) { padding ->
        NfPullToRefresh(state.loading, onRefresh, Modifier.padding(padding)) {
            if (!state.loading && state.upcoming.isEmpty() && state.reported.isEmpty()) {
                PullFill {
                    EmptyState(
                        icon = R.drawable.ic_calendar,
                        title = "No results on the calendar",
                        body = "Results dates come from NSE's board-meeting filings and fill in as companies announce them.",
                    )
                }
                return@NfPullToRefresh
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                item(key = "up-title") { SectionTitle("Coming up", count = state.upcoming.size) }
                item(key = "up-note") {
                    Text(
                        "Typical move is the average size of the first session's move after past results, either way. Size positions held over the date for it.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Chalk500,
                        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 2.dp),
                    )
                }
                items(state.upcoming, key = { "up-${it.symbol}" }) { row -> UpcomingCard(row, state.nowMillis, onOpenSymbol) }
                // Below the calendar, which is fixed while this list grows as stories arrive:
                // inserting above would push the screen down under the reader's thumb.
                if (state.reported.isNotEmpty()) {
                    item(key = "rep-title") { SectionTitle("Just reported", count = state.reported.size) }
                    item(key = "rep-table") { table(state.reported) }
                    items(state.reported, key = { "rep-${it.symbol}" }) { r -> ReportedCard(r, onOpenSymbol, onOpenLink) }
                }
            }
        }
    }
}

@Composable
private fun ReportedCard(r: ReportedResult, onOpenSymbol: (String) -> Unit, onOpenLink: (String) -> Unit) {
    val toneColour = when (r.tone) {
        Tone.POSITIVE -> QuoteUp
        Tone.NEGATIVE -> QuoteDown
        Tone.NEUTRAL -> Chalk500
    }
    NfCard(
        Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
        onClick = { onOpenLink(r.link) },
        rail = toneColour,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                r.symbol,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (r.followed) Pill("Following", color = CatPolicy)
            r.movePercent?.let { Delta(it, Modifier.padding(start = 8.dp)) }
        }
        Text(r.headline, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Dot(toneColour)
            Text(
                " ${r.tone.label} read · ${r.source}" + if (r.stories > 1) " · ${r.stories} stories" else "",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.weight(1f),
            )
            androidx.compose.material3.TextButton(onClick = { onOpenSymbol(r.symbol) }) { Text("Stock") }
        }
        if (r.disagreement) {
            Text(
                if (r.tone == Tone.POSITIVE) "Good headline, falling price: the market expected more, or the detail is worse."
                else "Bad headline, rising price: the worst was priced in, or the detail is better.",
                style = MaterialTheme.typography.labelSmall,
                color = CatPolicy,
            )
        }
    }
}

@Composable
private fun UpcomingCard(row: UpcomingResult, now: Long, onOpenSymbol: (String) -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpenSymbol(row.symbol) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(row.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Eyebrow(dateLabel(row.dateMillis, now))
            }
            if (row.followed) Pill("Following", color = CatPolicy)
        }
        val r = row.reaction
        if (r == null) {
            Text("No past results held to judge its reaction.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        } else {
            Text(
                "Typical move ±%.1f%% · rose on %d of %d · ".format(Locale.US, r.averageAbsDayMove, Math.round(r.upShare * r.quarters).toInt(), r.quarters) +
                    (r.heldShare?.let { "first move held a week %.0f%% of the time".format(Locale.US, it * 100) } ?: ""),
                style = NumStyle,
                color = Chalk500,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.US)

private fun dateLabel(millis: Long, now: Long): String {
    val zone = ZoneId.of("Asia/Kolkata")
    val date = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    val days = java.time.temporal.ChronoUnit.DAYS.between(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), date)
    val rel = when {
        days < 0 -> "past"
        days == 0L -> "today"
        days == 1L -> "tomorrow"
        else -> "in $days days"
    }
    return "${DAY.format(date)} · $rel"
}
