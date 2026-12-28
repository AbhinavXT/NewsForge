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
import com.abhinavxt.newsforge.core.research.FiveSessions
import com.abhinavxt.newsforge.core.research.NextSession
import com.abhinavxt.newsforge.core.research.PastCall
import com.abhinavxt.newsforge.core.research.PredictionReview
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val PAST_SHOWN = 3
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
        LaunchedEffect(report.symbol, report.scoreHistory) { onLoad() }
        SectionTitle("Past calls")
    }
    item("past-about") {
        PastNote(
            when {
                past == null || (calls.isEmpty() && report.loading) -> "Reading past scores…"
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
    items(shown, key = { "past:" + it.mark.day }) { PastCallCard(it) }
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
        Text("$day · ${c.mark.verdict.label} ${c.mark.score}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        PastLine(
            when (val n = c.next) {
                is NextSession.Moved -> "Next session %+.1f%%".format(Locale.US, n.movePercent) +
                    (n.gapPercent?.let { " (opened %+.1f%%)".format(Locale.US, it) }.orEmpty())
                NextSession.Pending -> "Next session not over yet"
                NextSession.NoPrices -> "Next session: no daily prices"
            },
        )
        when (val five = c.five) {
            is FiveSessions.Judged -> {
                val call = five.call
                PastLine(
                    "Five sessions %+.1f%%, %+.1f pts against the Nifty".format(Locale.US, call.movePercent, call.excessPercent),
                )
                // No call, so nothing for later news to explain.
                if (c.mark.verdict == Verdict.NEUTRAL) {
                    PastLine("No call made", Chalk500)
                } else {
                    PastLine(
                        call.why,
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
                PastLine("Not judged: Nifty closes missing", Chalk500)
            }
            FiveSessions.NoPrices -> PastLine("Five sessions: no daily prices", Chalk500)
        }
    }
}

@Composable
private fun PastLine(text: String, color: Color = MaterialTheme.colorScheme.onSurface) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.padding(top = 2.dp))
}
