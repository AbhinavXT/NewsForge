package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.research.BuyStrength
import com.abhinavxt.newsforge.core.research.Factor
import com.abhinavxt.newsforge.core.research.StockVerdict
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.data.StrengthTuning
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScoreBar
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.PriceStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import java.util.Locale

/** The first card of the Score tab: the band, why, what would move it and how such bands did. */
@Composable
internal fun VerdictCard(s: BuyStrength, complete: Boolean, tuning: StrengthTuning, scoredAtMillis: Long?) {
    val judged = s.verdict != Verdict.UNKNOWN
    val color = if (judged) verdictColor(s.verdict) else Chalk500
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp), rail = color) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Eyebrow("If you buy now · ${s.horizon.label}")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (judged) "${s.score}" else "—", style = PriceStyle, color = color, modifier = Modifier.alignByBaseline())
                    Text(
                        if (judged) "/ 100 · ${s.verdict.label}" else s.verdict.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = color,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
                val date = scoredAtMillis?.let { "Scored ${StockVerdict.date(it)}" } ?: "Scoring…"
                Text(
                    listOfNotNull(date, StockVerdict.partsKnown(s)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                )
            }
            Column(Modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.End) {
                LayerNumber("Trade", s.trade)
                LayerNumber("Invest", s.invest)
            }
        }
        ScoreBar(if (judged) s.score / 100f else 0f, color, Modifier.fillMaxWidth().padding(vertical = 10.dp))
        val share = com.abhinavxt.newsforge.core.research.BuyStrengthScorer.tradeShare(s.horizon)
        Text(
            "%.0f%% trade, %.0f%% invest. %.0f%% of the evidence had data%s.".format(
                Locale.US, share * 100, (1 - share) * 100, s.coverage * 100,
                if (complete) "" else "; insider filings still loading",
            ),
            style = MaterialTheme.typography.bodySmall,
            color = Chalk500,
        )
        if (s.redFlags.isNotEmpty()) {
            Text(
                "Red flags took it from ${s.rawScore} to ${s.score}:",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = QuoteDown,
                modifier = Modifier.padding(top = 10.dp),
            )
            s.redFlags.forEach { f ->
                Text(
                    "⚑ ${f.label}: ${f.detail}" + (f.cap?.let { " (capped at $it)" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = QuoteDown,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Reasons("For", s.reasonsFor.take(3), up = true)
        Reasons("Against", s.reasonsAgainst.take(3), up = false)
        val changes = StockVerdict.changeLines(s, System.currentTimeMillis())
        if (changes.isNotEmpty()) {
            Heading("What would change this")
            changes.forEach { Line(it) }
        }
        Heading("How such scores did")
        StockVerdict.record(s.verdict, s.horizon, tuning.record, tuning.recordDays).forEach { Line(it) }
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 12.dp).semantics { heading() },
    )
}

@Composable
private fun Line(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun LayerNumber(label: String, value: Int?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Chalk500)
        Text(
            value?.toString() ?: "—",
            style = NumStyle,
            fontWeight = FontWeight.Bold,
            color = value?.let { verdictColor(com.abhinavxt.newsforge.core.research.BuyStrengthScorer.verdict(it)) } ?: Chalk500,
        )
    }
}

/** One side's reasons; the heading and each row's spoken text say which side, not colour alone. */
@Composable
private fun Reasons(side: String, factors: List<Factor>, up: Boolean) {
    Heading(side)
    if (factors.isEmpty()) Line("Nothing known weighs ${side.lowercase(Locale.US)} it.")
    factors.forEach { f ->
        Box(Modifier.clearAndSetSemantics { contentDescription = "$side. ${f.label}: ${f.note}" }) {
            FactorLine(f, up)
        }
    }
}
