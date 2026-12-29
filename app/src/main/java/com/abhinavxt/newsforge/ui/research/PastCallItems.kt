package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.CountedFrom
import com.abhinavxt.newsforge.core.research.FiveSessions
import com.abhinavxt.newsforge.core.research.NextSession
import com.abhinavxt.newsforge.core.research.PastCall
import com.abhinavxt.newsforge.core.research.PredictionReview
import com.abhinavxt.newsforge.core.research.RestOfDay
import com.abhinavxt.newsforge.core.research.ScoreLedger
import com.abhinavxt.newsforge.core.research.ScoreMark
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val PAST_SHOWN = 3
private val PAST_TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val PAST_DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)

/** This stock's kept scores and what it did after each: right, wrong or not known yet. */
internal fun LazyListScope.pastCallItems(
    report: StockReport,
    onLoad: () -> Unit,
    onToggleAll: () -> Unit,
    onOpenScoreCheck: () -> Unit,
) {
    val past = report.pastCalls
    val calls = past?.calls.orEmpty()
    item("past-title") {
        // Read only once this part of the tab is on screen.
        // A refresh starts a report with no reading, often under the same history as before.
        LaunchedEffect(report.symbol, report.scoreHistory, past == null) { onLoad() }
        SectionTitle("Past calls")
    }
    item("past-about") {
        PastNote(
            when {
                past == null || (calls.isEmpty() && report.loading) -> "Reading past scores…"
                past.onlyUnknown -> "Its kept scores had too little data to make a call."
                calls.isEmpty() -> "No score kept for this stock yet."
                else -> listOfNotNull(
                    "Every kept score is listed; Score check and learning count only calls that do not overlap.",
                    "Could not read daily prices.".takeIf { !past.pricesRead },
                    "Could not read the Nifty's closes, so calls are not judged.".takeIf { !past.niftyRead },
                ).joinToString(" ")
            },
        )
    }
    val shown = if (report.allPastCalls) calls else calls.take(PAST_SHOWN)
    items(shown, key = { "past:${it.mark.day}:${it.mark.givenAtMillis}" }) { PastCallCard(it) }
    if (calls.size > PAST_SHOWN) {
        item("past-more") {
            TextButton(onToggleAll, Modifier.padding(horizontal = ScreenGutter)) {
                Text(if (report.allPastCalls) "Show fewer" else "Show all ${calls.size}")
            }
        }
    }
    item("past-link") {
        TextButton(onOpenScoreCheck, Modifier.padding(horizontal = ScreenGutter)) { Text("See all calls and what it learned") }
    }
}

@Composable
private fun PastNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = Chalk500,
        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
    )
}

@Composable
private fun PastCallCard(c: PastCall) {
    NfCard(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 3.dp)) {
        val day = runCatching { LocalDate.parse(c.mark.day).format(PAST_DATE) }.getOrDefault(c.mark.day)
        val given = givenWords(c.mark)?.let { " · $it" }.orEmpty()
        Text("$day · ${c.mark.verdict.label} ${c.mark.score}$given", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        val countedFrom = (c.five as? FiveSessions.Judged)?.call?.countedFrom ?: c.countedFrom
        countedFrom?.let { PastLine("Counts ${it.text}", Chalk500) }
        // Within the five sessions' own move when those start at the score, so it says so.
        val inside = countedFrom != null && countedFrom != CountedFrom.DAY_CLOSE && (c.rest is RestOfDay.FromScore || c.rest is RestOfDay.WholeDay)
        val rest = c.rest?.let(::restLine)?.let { if (inside) "$it: part of the five sessions" else it }
        // Against the call, it goes beside the verdict in the move's own colour.
        val restColor = when {
            !c.restAgainst -> null
            c.mark.verdict == Verdict.WEAK || c.mark.verdict == Verdict.AVOID -> QuoteUp
            else -> QuoteDown
        }
        if (rest != null && restColor == null) PastLine(rest)
        val since = if (c.fromOwnClose) "from that day's close" else "from the close before"
        PastLine(
            when (val n = c.next) {
                is NextSession.Moved -> "Next session %+.1f%% %s".format(Locale.US, n.movePercent, since) +
                    (n.gapPercent?.let { " (opened %+.1f%%)".format(Locale.US, it) }.orEmpty())
                NextSession.Pending -> "Next session not over yet"
                NextSession.NotInYet -> "Next session: latest prices not in yet"
                NextSession.Missing -> "Next session: a day's price is missing"
                NextSession.NoPrices -> "Next session: no daily prices"
            },
        )
        when (val five = c.five) {
            is FiveSessions.Judged -> {
                val call = five.call
                PastLine(
                    "Five sessions %+.1f%%, %+.1f pts against the Nifty".format(Locale.US, call.movePercent, call.excessPercent),
                )
                if (five.dayMissing) PastLine(DAY_MISSING, Chalk500)
                if (rest != null && restColor != null) PastLine(rest, restColor)
                // No call, so nothing for later news to explain.
                if (c.mark.verdict == Verdict.NEUTRAL) {
                    PastLine("No call made", Chalk500)
                } else {
                    PastLine(
                        "Over five sessions: ${call.why.replaceFirstChar { it.lowercase() }}".takeIf { c.restAgainst } ?: call.why,
                        when (call.correct) {
                            true -> QuoteUp
                            false -> QuoteDown
                            null -> Chalk500
                        },
                    )
                    call.headline?.let { PastLine(it, Chalk500) }
                }
            }
            is FiveSessions.Pending -> PastLine("Judged after ${PredictionReview.SESSIONS} sessions: ${five.done} done", Chalk500)
            is FiveSessions.NoNifty -> {
                PastLine("Five sessions %+.1f%%".format(Locale.US, five.movePercent))
                if (five.dayMissing) PastLine(DAY_MISSING, Chalk500)
                PastLine("Not judged: Nifty closes missing", Chalk500)
            }
            FiveSessions.NotInYet -> PastLine("Five sessions: latest prices not in yet", Chalk500)
            FiveSessions.Missing -> PastLine("Five sessions: a day's price is missing", Chalk500)
            FiveSessions.NoPrices -> PastLine("Five sessions: no daily prices", Chalk500)
        }
        if (rest != null && restColor != null && c.five !is FiveSessions.Judged) PastLine(rest, restColor)
    }
}

/** Tells a day's two scores apart; nothing for an older mark that does not say. */
private fun givenWords(m: ScoreMark): String? {
    val close = runCatching { MarketClock.closeMillis(LocalDate.parse(m.day)) }.getOrNull() ?: return null
    return when {
        ScoreLedger.givenBeforeClose(m) -> "given at " + Instant.ofEpochMilli(m.givenAtMillis).atZone(MarketClock.ZONE).format(PAST_TIME)
        m.swept || m.givenAtMillis > 0 || m.pricedAtMillis >= close -> "after the close"
        else -> null
    }
}

private const val DAY_MISSING = "A day's price is missing in between"

private fun restLine(rest: RestOfDay): String = when (rest) {
    is RestOfDay.FromScore -> "Rest of that day %+.1f%%, from ₹%,.2f when scored".format(Locale.US, rest.movePercent, rest.price)
    is RestOfDay.WholeDay -> "The whole of that day %+.1f%%, which may include moves before the score: the price when scored cannot be compared with that day's prices".format(Locale.US, rest.movePercent)
    RestOfDay.Pending -> "Rest of that day not over yet"
    RestOfDay.NotInYet -> "Rest of that day: latest prices not in yet"
    RestOfDay.Missing -> "Rest of that day: its price is missing"
}

@Composable
private fun PastLine(text: String, color: Color = MaterialTheme.colorScheme.onSurface) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.padding(top = 2.dp))
}
