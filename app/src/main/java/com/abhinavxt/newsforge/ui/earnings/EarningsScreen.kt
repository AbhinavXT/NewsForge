package com.abhinavxt.newsforge.ui.earnings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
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
import com.abhinavxt.newsforge.core.calendar.ResultHeadlines
import com.abhinavxt.newsforge.core.calendar.UpcomingResult
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.quote.EarningsHistory
import com.abhinavxt.newsforge.core.quote.ResultsStory
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.ResultReading
import com.abhinavxt.newsforge.core.research.ResultReadings
import com.abhinavxt.newsforge.core.tag.Tone
import com.abhinavxt.newsforge.core.tag.Tones
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.ExcelButton
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.PullFill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class EarningsUiState(
    val loading: Boolean = true,
    val upcoming: List<UpcomingResult> = emptyList(),
    val reported: List<ReportedResult> = emptyList(),
    val nowMillis: Long = System.currentTimeMillis(),
    /** What each reporter's accounts say, filling in as pages are read. */
    val readings: Map<String, ResultReading> = emptyMap(),
)

/**
 * Results season in one place: who reports next and how each usually takes its numbers,
 * and who just reported, with the headline's tone set against the price.
 */
class EarningsViewModel(
    private val news: NewsRepository,
    private val candles: CandleRepository,
    private val quotes: QuoteRepository,
    private val research: ResearchRepository,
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
            .filter { it.article.category == Category.RESULTS && it.article.publishedAt >= now - REPORTED_MS && ResultHeadlines.isReport(it.article.title, it.article.summary) }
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
                .filter { it.article.category == Category.RESULTS && ResultHeadlines.isReport(it.article.title, it.article.summary) }
                .map { ResultsStory(it.article.publishedAt, it.article.title, it.article.sourceName) }
            if (stories.isEmpty()) return@mapIndexed row
            val bars = if (row.followed) candles.dailyBars(row.symbol) else candles.series(row.symbol, CandleInterval.DAY).first()
            row.copy(reaction = EarningsSeason.reaction(EarningsHistory.of(stories, bars)))
        }
        state.update { it.copy(loading = false, upcoming = withReaction) }
        // Last, because each page not already held takes a second or two.
        for (r in reported.take(MAX_READINGS)) {
            val reading = research.fundamentals(r.symbol)?.let { ResultReadings.of(it.quarters) } ?: continue
            state.update { it.copy(readings = it.readings + (r.symbol to reading)) }
        }
    }

    companion object {
        const val HORIZON_MS = 30L * 24 * 60 * 60 * 1000
        const val REPORTED_MS = 3L * 24 * 60 * 60 * 1000
        const val MAX_REACTIONS = 20
        const val MAX_READINGS = 40

        fun factory(news: NewsRepository, candles: CandleRepository, quotes: QuoteRepository, research: ResearchRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { EarningsViewModel(news, candles, quotes, research) } }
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
) {
    // Whichever has something to show, until the reader picks.
    var picked by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val showReported = picked ?: state.reported.isNotEmpty()
    var followedOnly by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf(ResultSort.NEWEST) }
    val reported = remember(state.reported, state.readings, followedOnly, sort) {
        val rows = state.reported.filter { !followedOnly || it.followed }
        when (sort) {
            ResultSort.NEWEST -> rows.sortedByDescending { it.publishedAt }
            ResultSort.PROFIT -> rows.sortedByDescending { fresh(it, state.readings[it.symbol])?.profitYoY ?: Double.NEGATIVE_INFINITY }
            ResultSort.PRICE -> rows.sortedByDescending { it.movePercent ?: Double.NEGATIVE_INFINITY }
        }
    }
    val upcoming = remember(state.upcoming, followedOnly) { state.upcoming.filter { !followedOnly || it.followed }.sortedBy { it.dateMillis }.groupBy { dateLabel(it.dateMillis, state.nowMillis) } }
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
                item(key = "which") {
                    ChipStrip {
                        NfChip("Just reported", selected = showReported, onClick = { picked = true }, count = state.reported.size)
                        NfChip("Coming up", selected = !showReported, onClick = { picked = false }, count = state.upcoming.size)
                        NfChip("Following only", selected = followedOnly, onClick = { followedOnly = !followedOnly })
                    }
                }
                if (showReported) {
                    item(key = "sort") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ChipStrip(Modifier.weight(1f)) { for (o in ResultSort.entries) NfChip(o.label, selected = sort == o, onClick = { sort = o }) }
                            if (reported.isNotEmpty()) ExcelButton("latest-results", "Results") {
                                listOf(listOf("Symbol", "Quarter", "Sales growth %", "Profit growth %", "Price today %", "In short")) +
                                    reported.map { r -> fresh(r, state.readings[r.symbol]).let { listOf(r.symbol, it?.period, it?.salesYoY, it?.profitYoY, r.movePercent, it?.text) } }
                            }
                        }
                    }
                    if (reported.isEmpty()) item(key = "rep-none") { Quiet(if (followedOnly) "None of the stocks you follow reported in the last three days." else "Nobody has reported in the last three days.") }
                    items(reported, key = { "rep-${it.symbol}" }) { r -> ReportedCard(r, state.readings[r.symbol], onOpenSymbol, onOpenLink) }
                    if (reported.isNotEmpty()) item(key = "rep-note") { Quiet("Growth is against the same quarter last year, from Screener.in, which can take a day to add new numbers.") }
                } else {
                    if (upcoming.isEmpty()) item(key = "up-none") { Quiet(if (followedOnly) "None of the stocks you follow has announced a date in the next 30 days." else "No dates announced for the next 30 days.") }
                    for ((day, rows) in upcoming) {
                        item(key = "day-$day") { SectionTitle(day, count = rows.size) }
                        items(rows, key = { "up-${it.symbol}" }) { row -> UpcomingCard(row, onOpenSymbol) }
                    }
                    if (upcoming.values.any { day -> day.any { it.reaction != null } }) item(key = "up-note") { Quiet("Usual move is the average size of the first day's move after past results, up or down. Expect about that much if you hold over the date.") }
                }
            }
        }
    }
}

private enum class ResultSort(val label: String) { NEWEST("Newest"), PROFIT("Profit growth"), PRICE("Price move") }

/** The reading, when it is of the quarter just reported and not the one before. */
private fun fresh(r: ReportedResult, reading: ResultReading?): ResultReading? =
    reading?.takeIf { it.period == ResultReadings.quarterReportedOn(Instant.ofEpochMilli(r.publishedAt).atZone(MarketClock.ZONE).toLocalDate()) }

@Composable
private fun Quiet(text: String) = Text(
    text, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp),
)

@Composable
private fun ReportedCard(r: ReportedResult, reading: ResultReading?, onOpenSymbol: (String) -> Unit, onOpenLink: (String) -> Unit) {
    val numbers = fresh(r, reading)
    val colour = when (numbers?.good ?: if (numbers == null) r.tone.takeIf { it != Tone.NEUTRAL }?.let { it == Tone.POSITIVE } else null) {
        true -> QuoteUp
        false -> QuoteDown
        null -> Chalk500
    }
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpenSymbol(r.symbol) }, rail = colour) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(r.symbol, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (r.followed) Pill("Following", color = CatPolicy)
            Box(Modifier.weight(1f))
            Text(numbers?.period.orEmpty(), style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
        if (numbers != null) {
            Text(numbers.text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = if (numbers.good == null) MaterialTheme.colorScheme.onSurface else colour, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Figure("Sales", numbers.salesYoY, 0)
                Figure("Profit", numbers.profitYoY, 0)
                Figure("Price today", r.movePercent, 1)
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Numbers not in yet", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.weight(1f))
                r.movePercent?.let { Delta(it) }
            }
        }
        if (r.disagreement) {
            Text(
                if (r.tone == Tone.POSITIVE) "Good headline, falling price: the market expected more, or the detail is worse."
                else "Bad headline, rising price: the worst was priced in, or the detail is better.",
                style = MaterialTheme.typography.labelSmall, color = CatPolicy, modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Read the story") { onOpenLink(r.link) }.heightIn(min = 48.dp).padding(vertical = 4.dp)) {
            Text(r.headline, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(r.source + if (r.stories > 1) " · ${r.stories} stories" else "", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
    }
}

@Composable
private fun RowScope.Figure(label: String, percent: Double?, digits: Int) = Column(Modifier.weight(1f)) {
    Text(label, style = MaterialTheme.typography.labelSmall, color = Chalk500)
    Text(
        percent?.let { "%+,.${digits}f%%".format(Locale.US, it) } ?: "–", style = NumStyle,
        color = if (percent == null) Chalk500 else if (percent >= 0) QuoteUp else QuoteDown,
    )
}

@Composable
private fun UpcomingCard(row: UpcomingResult, onOpenSymbol: (String) -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpenSymbol(row.symbol) }, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(row.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            if (row.followed) Pill("Following", color = CatPolicy)
            Box(Modifier.weight(1f))
            row.reaction?.let { Text("usual move ±%.1f%%".format(Locale.US, it.averageAbsDayMove), style = NumStyle) }
        }
        row.reaction?.let { r ->
            Text(
                "Rose after %d of its last %d results".format(Locale.US, Math.round(r.upShare * r.quarters).toInt(), r.quarters),
                style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 2.dp),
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
