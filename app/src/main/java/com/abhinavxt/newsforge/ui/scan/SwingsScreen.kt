package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.ui.components.UpdatedAgo
import com.abhinavxt.newsforge.ui.components.PullFill
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.quote.SectorBreadths
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.scan.DaySwings
import com.abhinavxt.newsforge.core.scan.FallStory
import com.abhinavxt.newsforge.core.scan.MarketMoversBuilder
import com.abhinavxt.newsforge.core.scan.Mover
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.ChangePill
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.Instant
import java.util.Locale

data class Fall(
    val mover: Mover,
    val chance: Double? = null,
    /** Its own earlier hard falls: how many bounced the next session, of how many. */
    val record: Pair<Int, Int> = 0 to 0,
    /** What else was falling, in words. */
    val context: List<String> = emptyList(),
    /** Null until the news has been searched. */
    val stories: List<FallStory>? = null,
)

data class Swinger(val mover: Mover, val chance: Double, val averageRange: Double, val runDays: Int, val sessions: Int)

data class SwingsUiState(
    val loading: Boolean = true,
    val failed: Boolean = false,
    val falls: List<Fall> = emptyList(),
    /** Already up hard off today's low. */
    val running: List<Mover> = emptyList(),
    val swingers: List<Swinger> = emptyList(),
    /** When the prices above were fetched. */
    val atMillis: Long? = null,
)

class SwingsViewModel(private val app: AppContainer, private val clock: () -> Long = System::currentTimeMillis) : ViewModel() {
    private val mutable = MutableStateFlow(SwingsUiState())
    val state: StateFlow<SwingsUiState> = mutable.asStateFlow()
    private var job: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        job?.cancel()
        mutable.update { it.copy(loading = true, failed = false) }
        job = viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val rows = guard { app.marketDataRepository.indexRows(INDEX) }.orEmpty()
        val all = MarketMoversBuilder.all(rows, INDEX)
        if (all.isEmpty()) {
            mutable.update { it.copy(loading = false, failed = it.falls.isEmpty() && it.swingers.isEmpty()) }
            return
        }
        val index = MarketMoversBuilder.indexChange(rows, INDEX) ?: 0.0
        val sectors = SectorBreadths.fromRows(rows, SeedSymbols.SECTORS::sectorOf, INDEX, clock())
        val fallen = all.filter { it.changePercent <= -DaySwings.FALL_PERCENT }.sortedBy { it.changePercent }.take(MAX_FALLS)
        val wide = all.filter { range(it) != null }.sortedByDescending { range(it) }.take(WIDE)
        val falls = fallen.map { m ->
            val sector = SeedSymbols.SECTORS.sectorOf(m.symbol)?.let(sectors::get)
            Fall(m, context = listOfNotNull(
                "The market fell too (Nifty 500 %+.1f%%)".format(Locale.US, index).takeIf { index <= -1 },
                sector?.takeIf { it.medianChangePercent <= -1 }
                    ?.let { "${it.sector.label} fell as a group (median %+.1f%%)".format(Locale.US, it.medianChangePercent) },
            ))
        }
        val running = all.filter { m -> (offLow(m) ?: 0.0) >= DaySwings.RUN_PERCENT && (m.placeInDay ?: 0.0) >= 0.5 }.sortedByDescending { offLow(it) }.take(MAX_RUNNING)
        mutable.update { it.copy(falls = falls, running = running, atMillis = clock()) }

        val gate = Semaphore(PARALLEL)
        // News first: it is what the reader came for, and each answer shows as it lands.
        val news = fallen.map { m ->
            viewModelScope.async {
                val stories = gate.withPermit { app.morningBriefRepository.whyMoved(m.symbol) }
                mutable.update { s -> s.copy(falls = s.falls.map { if (it.mover.symbol == m.symbol) it.copy(stories = stories) else it }) }
            }
        }
        val phase = MarketClock.phase(clock())
        val session = dayOf(if (phase == MarketPhase.OPEN || phase == MarketPhase.POST_CLOSE) clock() else MarketClock.lastCloseMillis(clock()))
        val swingers = (fallen + wide).distinctBy { it.symbol }.map { m ->
            viewModelScope.async {
                val bars = gate.withPermit { guard { app.candleRepository.dailyBars(m.symbol) } }.orEmpty()
                val before = bars.filter { dayOf(it.openTimeMillis) < session }
                val usual = DaySwings.averageRange(before) ?: return@async null
                if (m in fallen) {
                    val chance = DaySwings.bounceChance(index, usual, (m.volume ?: 0L) / (DaySwings.averageVolume(before) ?: return@async null), m.placeInDay ?: 0.5)
                    mutable.update { s ->
                        s.copy(falls = s.falls.map { if (it.mover.symbol == m.symbol) it.copy(chance = chance, record = DaySwings.ownBounces(before)) else it })
                    }
                }
                val lately = before.takeLast(RECENT)
                Swinger(m, DaySwings.runChance(usual, range(m) ?: usual), usual, lately.count(DaySwings::isRun), lately.size)
            }
        }.awaitAll().filterNotNull().sortedWith(compareByDescending<Swinger> { it.chance }.thenByDescending { it.averageRange }).take(MAX_SWINGERS)
        mutable.update { it.copy(swingers = swingers) }
        news.awaitAll()
        mutable.update { it.copy(loading = false) }
    }

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val INDEX = "NIFTY 500"
        private const val MAX_FALLS = 15
        private const val MAX_RUNNING = 10
        private const val WIDE = 40
        private const val MAX_SWINGERS = 15
        private const val RECENT = 60
        private const val PARALLEL = 4

        fun factory(app: AppContainer): ViewModelProvider.Factory = viewModelFactory { initializer { SwingsViewModel(app) } }
    }
}

private fun dayOf(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

private fun range(m: Mover): Double? {
    val low = m.dayLow?.takeIf { it > 0 } ?: return null
    return m.dayHigh?.let { (it - low) / m.last * 100 }
}

private fun offLow(m: Mover): Double? = m.dayLow?.takeIf { it > 0 }?.let { (m.last / it - 1) * 100 }

@Composable
fun SwingsScreen(
    state: SwingsUiState,
    onRefresh: () -> Unit,
    onOpenResearch: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "Falls and big swings", subtitle = "Nifty 500, latest session", onBack = onBack,
                actions = { IconCircleButton(R.drawable.ic_refresh, "Refresh", onClick = onRefresh) },
            )
        },
    ) { padding ->
        NfPullToRefresh(state.loading, onRefresh, Modifier.padding(padding)) {
            if (state.failed) {
                PullFill { EmptyState(R.drawable.ic_chart, "NSE did not answer", body = "Check the connection and try again.", actionLabel = "Try again", onAction = onRefresh) }
                return@NfPullToRefresh
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                state.atMillis?.let { item(key = "updated") { UpdatedAgo(it) } }
                item(key = "falls-title") { SectionTitle("Fell hard, and why", count = state.falls.size, accent = QuoteDown) }
                if (state.falls.isEmpty() && !state.loading) item(key = "no-falls") { Note("Nothing in the Nifty 500 fell 4% or more.") }
                items(state.falls, key = { "fall-" + it.mover.symbol }) { FallCard(it, onOpenResearch, onOpenLink) }
                if (state.running.isNotEmpty()) {
                    item(key = "running-title") { SectionTitle("Running off the low", count = state.running.size, accent = QuoteUp) }
                    item(key = "running-note") { Note("Up 5% or more from the day's low and still in the upper half of the range.") }
                    items(state.running, key = { "run-" + it.symbol }) { m ->
                        StockCard(m, onOpenResearch) { Note2("₹%,.0f → ₹%,.0f, %+.1f%% off the low".format(Locale.US, m.dayLow, m.last, offLow(m))) }
                    }
                }
                item(key = "swing-title") { SectionTitle("Could swing 5% next session", count = state.swingers.size, accent = Accent) }
                item(key = "swing-note") {
                    Note("Stocks that move this much most often, with the chance of a 5% run from low to high in one day. An average stock's is 3%. It says how far, not which way first.")
                }
                items(state.swingers, key = { "swing-" + it.mover.symbol }) { s ->
                    StockCard(s.mover, onOpenResearch, "${percent(s.chance)} chance") {
                        Note2("Usual day's range %.1f%% · ran 5%% on %d of the last %d sessions".format(Locale.US, s.averageRange, s.runDays, s.sessions))
                    }
                }
                item(key = "method") {
                    Note("Chances are measured from 151 NSE stocks over the two years to December 2026, and checked on months they were not fitted to. They are odds, not advice: most of these will not bounce or run.")
                }
            }
        }
    }
}

@Composable
private fun FallCard(fall: Fall, onOpenResearch: (String) -> Unit, onOpenLink: (String) -> Unit) {
    StockCard(fall.mover, onOpenResearch, fall.chance?.let { "${percent(it)} bounce" }) {
        fall.context.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        when {
            fall.stories == null -> Note2("Looking for the reason…")
            fall.stories.isEmpty() -> Note2(if (fall.context.isEmpty()) "No story explains it yet." else "No story of its own found.")
            else -> fall.stories.forEach { s ->
                Text(
                    s.title + (s.source?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = Accent,
                    modifier = Modifier.fillMaxWidth().clickable { onOpenLink(s.link) }.padding(vertical = 6.dp),
                )
            }
        }
        if (fall.chance != null) {
            val (up, of) = fall.record
            Note2(
                "Chance of trading 3% above this close next session." +
                    if (of > 0) " It did after $up of its last $of falls like this." else "",
            )
        }
    }
}

@Composable
private fun StockCard(m: Mover, onOpen: (String) -> Unit, badge: String? = null, content: @Composable () -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpen(m.symbol) }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(m.symbol, style = NumStyle, fontWeight = FontWeight.Bold)
            ChangePill(m.changePercent)
            Text(badge.orEmpty(), style = NumStyle, color = Accent, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
        }
        content()
    }
}

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp))

@Composable
private fun Note2(text: String) = Text(text, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 3.dp))

private fun percent(p: Double) = "%.0f%%".format(Locale.US, p * 100)
