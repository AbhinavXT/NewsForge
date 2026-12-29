package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.research.BandOutcome
import com.abhinavxt.newsforge.core.research.JudgedCall
import com.abhinavxt.newsforge.core.research.LedgerReport
import com.abhinavxt.newsforge.core.research.NewsLearning
import com.abhinavxt.newsforge.core.research.NewsLesson
import com.abhinavxt.newsforge.core.research.PredictionReport
import com.abhinavxt.newsforge.core.research.PredictionReview
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.data.BacktestRepository
import com.abhinavxt.newsforge.data.StrengthRepository
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

data class ScoreCheckUiState(
    val loading: Boolean = true,
    val report: LedgerReport? = null,
    /** Each call right or wrong, and what they taught; null when the Nifty could not be read. */
    val review: PredictionReport? = null,
    val learning: Boolean = true,
    val error: String? = null,
)

class ScoreCheckViewModel(private val strengths: StrengthRepository, private val backtests: BacktestRepository) : ViewModel() {
    private val state = MutableStateFlow(ScoreCheckUiState(learning = backtests.tuning.value.learning))
    val uiState: StateFlow<ScoreCheckUiState> = state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val report = strengths.report()
                val review = strengths.review()
                review?.let(backtests::learn)
                state.update { it.copy(loading = false, report = report, review = review) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(loading = false, error = "Could not load prices to check against.") }
            }
        }
    }

    fun clear() {
        viewModelScope.launch {
            strengths.clearLedger()
            backtests.forget()
            refresh()
        }
    }

    fun setLearning(on: Boolean) {
        backtests.setLearning(on)
        state.update { it.copy(learning = on) }
    }

    companion object {
        fun factory(strengths: StrengthRepository, backtests: BacktestRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { ScoreCheckViewModel(strengths, backtests) }
        }
    }
}

/**
 * Whether the buy-strength score has earned trust: every score the app gave, grouped by
 * band, set against what the stocks did 5 and 20 sessions later.
 */
@Composable
fun ScoreCheckScreen(
    state: ScoreCheckUiState,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
    onOpenRankings: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenBacktest: () -> Unit = {},
    onSetLearning: (Boolean) -> Unit = {},
) {
    var confirm by remember { mutableStateOf(false) }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "Score check",
                subtitle = state.report?.let { r -> "${r.total} scores since ${r.firstDay ?: "today"}" } ?: "How the buy-strength score has done",
                onBack = onBack,
                actions = { IconCircleButton(R.drawable.ic_refresh, "Check again", onRefresh) },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            if (state.loading) item("loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp)) }
            state.error?.let { e -> item("error") { Text(e, color = QuoteDown, modifier = Modifier.padding(ScreenGutter)) } }
            item("about") {
                Text(
                    "Every time a stock is scored in a report or a ranking, the score and price are kept. " +
                        "Once five and twenty sessions have passed, this shows what each band went on to do. " +
                        "A score worth using puts Strong and Favourable above the average of everything, and Weak and Avoid below it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                    modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp),
                )
            }
            item("backtest") {
                TextButton(onClick = onOpenBacktest, modifier = Modifier.padding(horizontal = ScreenGutter)) {
                    Text("Not willing to wait? Backtest two years of prices now")
                }
            }
            val r = state.report
            if (r != null && r.all.checked5 == 0) {
                item("empty") {
                    EmptyState(
                        icon = R.drawable.ic_rank,
                        title = if (r.total == 0) "No scores kept yet" else "Too soon to judge",
                        body = if (r.total == 0) {
                            "Run a ranking or open a stock's report: each score is kept from then on."
                        } else {
                            "${r.total} scores kept. The first results appear five sessions after the first score."
                        },
                        actionLabel = "Run a ranking now",
                        onAction = onOpenRankings,
                    )
                }
            }
            if (r != null && r.all.checked5 > 0) {
                item("table-title") { SectionTitle("By band") }
                item("table") {
                    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                        HeaderRow()
                        r.bands.forEach { BandRow(it, r.all) }
                        BandRow(r.all, null)
                    }
                }
                item("verdict") { VerdictCard(r) }
                if (state.review == null && !state.loading) {
                    item("no-nifty") {
                        Text(
                            "Could not read the Nifty's closes, so calls cannot be judged right or wrong. Check again later.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Chalk500,
                            modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            state.review?.takeIf { it.news.isNotEmpty() }?.let { review ->
                item("news-title") { SectionTitle("What news led to") }
                item("news") { NewsCard(review.news) }
            }
            state.review?.takeIf { it.calls.isNotEmpty() }?.let { review ->
                item("calls-title") { SectionTitle("Right or wrong") }
                item("calls-summary") { CallsCard(review) }
                items(review.calls.filter { it.call != 0 }.take(20)) { CallRow(it) }
                item("learned-title") { SectionTitle("What it learned") }
                item("learned") { LearnedCard(review, state.learning, onSetLearning) }
            }
            if (r != null && r.total > 0) {
                item("clear") {
                    TextButton(onClick = { confirm = true }, modifier = Modifier.padding(horizontal = ScreenGutter)) {
                        Text("Clear the record", color = QuoteDown)
                    }
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Clear every kept score?") },
            text = { Text("The check starts again from nothing. This cannot be undone.") },
            confirmButton = { TextButton(onClick = { confirm = false; onClear() }) { Text("Clear", color = QuoteDown) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep") } },
        )
    }
}

@Composable
private fun CallsCard(r: PredictionReport) {
    val decided = r.right + r.wrong
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        Text(
            if (decided == 0) "No clear calls yet" else "%d right, %d wrong (%.0f%% right)".format(Locale.US, r.right, r.wrong, r.right * 100.0 / decided),
            style = MaterialTheme.typography.titleSmall,
        )
        if (r.wrong > 0) {
            Text(
                "Later news explains ${r.wrongByNews} of the ${r.wrong} wrong ones.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Text(
            "Strong and Favourable should beat the Nifty over five sessions, Weak and Avoid should trail it. Within 1 point is too close to call. " +
                "A score given before the close counts from then, the stock and the Nifty from the same moment, and that day is the first of the five sessions. " +
                "Before the open it counts from the close before. After the close, or where the price or the Nifty's level then is not known, " +
                "both count from that day's close over the next five.",
            style = MaterialTheme.typography.bodySmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun NewsCard(news: List<NewsLesson>) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        for (n in news.take(8)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                    Text(n.category.label, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "%d cases, %.0f%% kept going".format(Locale.US, n.events, n.followRate * 100),
                        style = MaterialTheme.typography.labelSmall,
                        color = Chalk500,
                    )
                }
                androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.End) {
                    Text("%+.1f pts".format(Locale.US, n.follow), style = NumStyle)
                    Text(
                        when {
                            n.multiplier != 1.0 -> "trust %+.0f%%".format(Locale.US, (n.multiplier - 1) * 100)
                            n.events < NewsLearning.MIN_EVENTS -> "too few to learn"
                            else -> "no clear pattern"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (n.multiplier > 1) QuoteUp else if (n.multiplier < 1) QuoteDown else Chalk500,
                    )
                }
            }
        }
        Text(
            "How far stocks kept moving the way the news pointed, against the Nifty, from the first close after it to five sessions later. " +
                "Below zero, the move reversed. Kinds with a clear pattern count for more or less in the News part of the score.",
            style = MaterialTheme.typography.bodySmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun CallRow(c: JudgedCall) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                Text("${c.mark.symbol} · ${c.mark.verdict.label} ${c.mark.score}", style = MaterialTheme.typography.titleSmall)
                Text(
                    "${c.why} · ${c.mark.day} · ${c.countedFrom.text}",
                    style = MaterialTheme.typography.labelSmall,
                    color = when (c.correct) {
                        true -> QuoteUp
                        false -> QuoteDown
                        null -> Chalk500
                    },
                )
                c.headline?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500, maxLines = 2) }
            }
            androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.End) {
                Text("%+.1f pts".format(Locale.US, c.excessPercent), style = NumStyle)
                Text("against Nifty", style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
        }
    }
}

@Composable
private fun LearnedCard(r: PredictionReport, learning: Boolean, onSetLearning: (Boolean) -> Unit) {
    val moved = r.lessons.filter { it.multiplier != 1.0 }.sortedByDescending { it.multiplier }
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Let results adjust the score", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = learning, onCheckedChange = onSetLearning)
        }
        for (l in moved) {
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(l.pillar.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(
                    "weight %+.0f%% · %d checks".format(Locale.US, (l.multiplier - 1) * 100, l.checked),
                    style = NumStyle,
                    color = if (l.multiplier > 1) QuoteUp else QuoteDown,
                )
            }
        }
        if (moved.isEmpty()) {
            val checked = r.lessons.maxOf { it.checked }
            Text(
                when {
                    r.passedTest == false ->
                        "New weights were tried but did no better on later scores, so they were turned down."
                    checked < PredictionReview.MIN_CHECKS || r.days < PredictionReview.MIN_DAYS ->
                        "Nothing yet. It needs ${PredictionReview.MIN_CHECKS} checked scores over ${PredictionReview.MIN_DAYS} days, then newer ones to test on; so far $checked usable scores, ${r.days} days."
                    else -> "No part of the score has been clearly right or wrong and tested on newer scores yet, so every weight stays as it is."
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            "Parts of the score that matched what stocks did count for more, those that ran against it for less, by at most half, and only if that also works on newer scores it did not learn from. " +
                "A window with fresh company news teaches half as much, because the score could not have seen it.",
            style = MaterialTheme.typography.bodySmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun HeaderRow() {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Eyebrow("Band", Modifier.weight(1f))
        Eyebrow("5 days", Modifier.width(92.dp))
        Eyebrow("20 days", Modifier.width(92.dp))
    }
}

@Composable
private fun BandRow(b: BandOutcome, all: BandOutcome?) {
    val label = if (all == null) "All scored" else b.verdict.label
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (all == null) FontWeight.Bold else FontWeight.Normal,
                color = if (all == null) MaterialTheme.colorScheme.onSurface else verdictColor(b.verdict),
            )
            Text("${b.marks} scored", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
        Cell(b.average5, b.hitRate5, b.checked5, all?.average5)
        Cell(b.average20, b.hitRate20, b.checked20, all?.average20)
    }
}

@Composable
private fun Cell(average: Double?, hit: Double?, n: Int, baseline: Double?) {
    androidx.compose.foundation.layout.Column(Modifier.width(92.dp)) {
        Text(
            average?.let { "%+.2f%%".format(Locale.US, it) } ?: "—",
            style = NumStyle,
            fontWeight = FontWeight.Bold,
            color = when {
                average == null -> Chalk500
                baseline != null && average > baseline -> QuoteUp
                baseline != null && average < baseline -> QuoteDown
                average >= 0 -> QuoteUp
                else -> QuoteDown
            },
            textAlign = TextAlign.Start,
        )
        Text(
            hit?.let { "%.0f%% up · n %d".format(Locale.US, it * 100, n) } ?: "n 0",
            style = MaterialTheme.typography.labelSmall,
            color = Chalk500,
        )
    }
}

@Composable
private fun VerdictCard(r: LedgerReport) {
    val top = r.bands.filter { it.verdict == Verdict.STRONG || it.verdict == Verdict.FAVOURABLE }
    val bottom = r.bands.filter { it.verdict == Verdict.WEAK || it.verdict == Verdict.AVOID }
    fun pooled(bands: List<BandOutcome>): Pair<Double?, Int> {
        val n = bands.sumOf { it.checked5 }
        if (n == 0) return null to 0
        return bands.sumOf { (it.average5 ?: 0.0) * it.checked5 } / n to n
    }
    val (topAvg, topN) = pooled(top)
    val (bottomAvg, bottomN) = pooled(bottom)
    val spread = if (topAvg != null && bottomAvg != null) topAvg - bottomAvg else null
    val text = when {
        topN < 30 || bottomN < 30 ->
            "Too few scores to judge yet (%d high, %d low checked at 5 days). Thirty or more each makes a fair first look.".format(Locale.US, topN, bottomN)
        spread != null && spread > 0.5 ->
            "So far, high-scored names beat low-scored ones by %.2f points over five sessions. Encouraging, but markets change: keep checking.".format(Locale.US, spread)
        spread != null && spread < -0.5 ->
            "So far, low-scored names did better than high-scored ones by %.2f points. On these stocks the score is not helping: lean on it less.".format(Locale.US, -spread)
        else -> "So far, high and low scores did about the same over five sessions: the score is not separating winners from losers yet."
    }
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
        Eyebrow("What it says")
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        Text(
            "Returns are from the price when scored to the close 5 and 20 sessions later, before costs. One score per stock per day, the first you were given. " +
                "A price that no longer matches the stock's history, after a split say, gives way to that day's close.",
            style = MaterialTheme.typography.bodySmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}
