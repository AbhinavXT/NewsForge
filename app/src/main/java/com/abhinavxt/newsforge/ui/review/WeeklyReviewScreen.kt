package com.abhinavxt.newsforge.ui.review

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.summary.WeekMove
import com.abhinavxt.newsforge.core.summary.WeeklyReview
import com.abhinavxt.newsforge.ui.components.ChangePill
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import com.abhinavxt.newsforge.ui.components.PullFill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DATE = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
private val RANG = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)

/** The week behind and the one ahead, as last built. */
@Composable
fun WeeklyReviewScreen(model: WeeklyReviewViewModel, onOpenSymbol: (String) -> Unit, onBack: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    // On every resume: a tapped notification may have a newer review than the one on screen.
    LifecycleResumeEffect(model) {
        model.load()
        onPauseOrDispose {}
    }
    val review = state.review

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "Weekly review",
                subtitle = review?.let { "Week of ${it.weekOf.format(DATE)} to ${it.weekOf.plusDays(6).format(DATE)}" } ?: "Your week",
                onBack = onBack,
                actions = { IconCircleButton(R.drawable.ic_refresh, "Refresh", onClick = model::refresh) },
            )
        },
    ) { padding ->
        NfPullToRefresh(state.loading, model::refresh, Modifier.padding(padding)) {
            if (review == null) {
                if (!state.loading) PullFill {
                    EmptyState(
                        R.drawable.ic_today, if (state.failed) "The review could not be built" else "No review yet",
                        actionLabel = "Try again", onAction = model::refresh,
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                    if (state.failed) item(key = "failed") { Note("Could not build a new review. This is the last one.") }
                    if (!review.hasStocks) item(key = "no-stocks") {
                        Note("You follow and hold no stocks yet. Follow a stock or add a holding, and its week shows here.")
                    } else {
                        if (review.hasHoldings) item(key = "holdings") { Holdings(review) }
                        item(key = "moves") { Moves(review, onOpenSymbol) }
                    }
                    item(key = "alerts") { Alerts(review) }
                    item(key = "ahead") { Ahead(review, onOpenSymbol) }
                }
            }
        }
    }
}

@Composable
private fun Holdings(review: WeeklyReview) = Section("Your holdings") {
    val h = review.holdings
    if (h == null) {
        Line("Not known: no shares held have prices for this week.")
    } else {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Text("${h.priced} of ${h.priced + h.leftOut.size} priced", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            ChangePill(h.percent)
        }
        if (h.leftOut.isNotEmpty()) Small("Not counted, no price: ${h.leftOut.joinToString()}")
    }
}

@Composable
private fun Moves(review: WeeklyReview, onOpenSymbol: (String) -> Unit) = Section("Followed and held") {
    val pricedTo = review.pricedTo
    Line("${review.moves.size} of ${review.moves.size + review.notPriced.size} priced")
    if (pricedTo == null) {
        Line("Moves not known: no prices are held for this week yet.")
    } else {
        Small("Closes to ${pricedTo.format(DAY)}, against the week before")
        MoveList("Up most", review.gainers, onOpenSymbol)
        MoveList("Down most", review.losers, onOpenSymbol)
        if (review.gainers.isEmpty() && review.losers.isEmpty()) Line("No priced stock moved.")
    }
    if (review.notPriced.isNotEmpty()) Small("No prices: ${review.notPriced.joinToString()}")
}

@Composable
private fun MoveList(title: String, moves: List<WeekMove>, onOpenSymbol: (String) -> Unit) {
    if (moves.isEmpty()) return
    Eyebrow(title, Modifier.padding(top = 8.dp))
    moves.forEach { move ->
        Tappable(move.symbol, onOpenSymbol) {
            Column(Modifier.weight(1f)) {
                Text(move.symbol, style = NumStyle)
                if (move.partial) Small("Since ${move.from.format(DAY)} only")
            }
            ChangePill(move.percent)
        }
    }
}

@Composable
private fun Alerts(review: WeeklyReview) {
    val alerts = review.alerts
    Section("Alerts that rang") {
        alerts.since?.let { Small("Counted since ${it.format(DAY)}, when the log began") }
        if (alerts.total == 0) Line("None logged.")
        else Line(if (alerts.total == 1) "1 alert" else "${alerts.total} alerts")
        alerts.counts.forEach { (type, n) -> Small("$n · ${type.title}") }
        if (alerts.latest.isNotEmpty()) Eyebrow("Latest", Modifier.padding(top = 8.dp))
        alerts.latest.forEach {
            val at = Instant.ofEpochMilli(it.at).atZone(MarketClock.ZONE).format(RANG)
            Text("$at · ${it.title}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun Ahead(review: WeeklyReview, onOpenSymbol: (String) -> Unit) {
    val ahead = review.ahead
    val monday = review.weekOf.plusWeeks(1)
    SectionTitle(
        "Week ahead, from ${monday.format(DATE)}",
        Modifier.semantics(mergeDescendants = true) { heading() },
    )
    Card("Results") {
        if (ahead.results.isEmpty()) Line("None known.")
        ahead.results.forEach { Dated(it.symbol, it.date, null, onOpenSymbol) }
    }
    Card("Ex-dates") {
        if (ahead.exDates.isEmpty()) Line("None known.")
        ahead.exDates.forEach { Dated(it.symbol, it.date, it.label, onOpenSymbol) }
    }
    Card("IPOs") {
        if (ahead.ipos.isEmpty()) Line("None known to open or list.")
        ahead.ipos.forEach {
            Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).semantics(mergeDescendants = true) {}) {
                Text(it.name, style = MaterialTheme.typography.bodyMedium)
                Small("${if (it.opens) "Opens" else "Lists"} ${it.date.format(DAY)}")
            }
        }
    }
}

@Composable
private fun Dated(symbol: String, date: LocalDate, detail: String?, onOpenSymbol: (String) -> Unit) =
    Tappable(symbol, onOpenSymbol) {
        Column(Modifier.weight(1f)) {
            Text(symbol, style = NumStyle)
            detail?.let { Small(it) }
        }
        Text(date.format(DAY), style = MaterialTheme.typography.labelMedium, color = Chalk500)
    }

@Composable
private fun Tappable(symbol: String, onOpenSymbol: (String) -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClickLabel = "Open $symbol") { onOpenSymbol(symbol) }.heightIn(min = 48.dp).padding(vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    content = content,
)

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    SectionTitle(title, Modifier.semantics(mergeDescendants = true) { heading() })
    NfCard(Modifier.padding(horizontal = ScreenGutter)) { content() }
}

@Composable
private fun Card(title: String, content: @Composable () -> Unit) =
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
        Eyebrow(title, Modifier.semantics { heading() })
        content()
    }

@Composable
private fun Line(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))

@Composable
private fun Small(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 2.dp))

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 10.dp))
