package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.research.Alignment as Checks
import com.abhinavxt.newsforge.core.research.BuyStrength
import com.abhinavxt.newsforge.core.research.Horizon
import com.abhinavxt.newsforge.core.research.PillarScore
import com.abhinavxt.newsforge.core.research.StrengthLayer
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScoreBar
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.PriceStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.util.Locale

/**
 * The buy-strength score: one number, the two layers it blends, the red flags that cut
 * it, the four-point alignment check and every pillar, each opening to its reasons.
 */
internal fun LazyListScope.buyStrengthItems(
    strengths: Map<Horizon, BuyStrength>,
    complete: Boolean,
    horizon: Horizon,
    onHorizon: (Horizon) -> Unit,
    onLearn: () -> Unit,
) {
    val s = strengths[horizon] ?: return
    item("bs-title") {
        SectionTitle("Buy strength", trailing = {
            Text(
                "How it works",
                style = MaterialTheme.typography.labelMedium,
                color = Accent,
                modifier = Modifier.clickable(onClick = onLearn).padding(4.dp),
            )
        })
    }
    item("bs-horizon") {
        SegmentedControl(
            options = Horizon.entries.map { it.label },
            selectedIndex = horizon.ordinal,
            onSelect = { onHorizon(Horizon.entries[it]) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
        )
    }
    item("bs-head") { HeadlineCard(s, complete) }
    s.alignment?.let { a -> item("bs-align") { AlignmentCard(a) } }
    item("bs-trade-title") { LayerTitle(StrengthLayer.TRADE, s.trade) }
    s.pillars.filter { it.pillar.layer == StrengthLayer.TRADE }.forEach { p ->
        item("bs-p-${p.pillar.name}") { PillarRow(p) }
    }
    item("bs-invest-title") { LayerTitle(StrengthLayer.INVEST, s.invest) }
    s.pillars.filter { it.pillar.layer == StrengthLayer.INVEST }.forEach { p ->
        item("bs-p-${p.pillar.name}") { PillarRow(p) }
    }
}

/**
 * The score in short, with the strongest point each way; opens the whole of it. Drawn before
 * [s] is known too: a list keeps its place when an empty first item grows, hiding it.
 */
@Composable
internal fun ScoreCard(s: BuyStrength?, onOpen: () -> Unit) {
    if (s == null) {
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp), onClick = onOpen) { Eyebrow("Buy strength · scoring…") }
        return
    }
    val judged = s.verdict != Verdict.UNKNOWN
    val color = if (judged) verdictColor(s.verdict) else Chalk500
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp), onClick = onOpen, rail = color) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow("Buy strength", Modifier.weight(1f))
            Text(if (judged) "${s.score} / 100 · ${s.verdict.label}" else s.verdict.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = color)
        }
        s.redFlags.firstOrNull()?.let { Text("⚑ ${it.label}", style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 4.dp)) }
        s.reasonsFor.firstOrNull()?.let { FactorLine(it, up = true) }
        s.reasonsAgainst.firstOrNull()?.let { FactorLine(it, up = false) }
        Text("Every point behind it", style = MaterialTheme.typography.labelMedium, color = Accent, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun HeadlineCard(s: BuyStrength, complete: Boolean) {
    val judged = s.verdict != Verdict.UNKNOWN
    val color = if (judged) verdictColor(s.verdict) else Chalk500
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp), rail = color) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Eyebrow("If you buy now · ${s.horizon.label}")
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (judged) "${s.score}" else "—", style = PriceStyle, color = color)
                    Text(
                        if (judged) "/ 100 · ${s.verdict.label}" else s.verdict.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = color,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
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
        val pros = s.reasonsFor.take(3)
        val cons = s.reasonsAgainst.take(3)
        if (pros.isNotEmpty() || cons.isNotEmpty()) {
            Text("Weighing most", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
            pros.forEach { FactorLine(it, up = true) }
            cons.forEach { FactorLine(it, up = false) }
        }
    }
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

@Composable
private fun AlignmentCard(a: Checks) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow("Alignment check", Modifier.weight(1f))
            Text("${a.passed} of ${a.known}", style = NumStyle, fontWeight = FontWeight.Bold)
        }
        a.checks.forEach { (label, ok) ->
            Row(
                Modifier.padding(top = 6.dp).semantics {
                    contentDescription = label + ": " + when (ok) {
                        true -> "yes"
                        false -> "no"
                        null -> "no data"
                    }
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    when (ok) {
                        true -> "✓"
                        false -> "✗"
                        null -> "–"
                    },
                    color = when (ok) {
                        true -> QuoteUp
                        false -> QuoteDown
                        null -> Chalk500
                    },
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(16.dp),
                )
                Text(label, style = MaterialTheme.typography.bodyMedium, color = if (ok == null) Chalk500 else MaterialTheme.colorScheme.onSurface)
            }
        }
        Text(
            "A move tends to carry when all four agree; against the sector or market it often fades.",
            style = MaterialTheme.typography.bodySmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun LayerTitle(layer: StrengthLayer, value: Int?) {
    SectionTitle(
        layer.label + " layer",
        trailing = { Text(value?.toString() ?: "—", style = NumStyle, fontWeight = FontWeight.Bold, color = Chalk500) },
    )
}

@Composable
private fun PillarRow(p: PillarScore) {
    var open by rememberSaveable(p.pillar.name) { mutableStateOf(false) }
    val score = p.score
    val color = score?.let { verdictColor(com.abhinavxt.newsforge.core.research.BuyStrengthScorer.verdict(it)) } ?: Chalk500
    NfCard(
        Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp),
        onClick = if (p.factors.isNotEmpty()) ({ open = !open }) else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.pillar.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(p.pillar.blurb, style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
            Column(Modifier.width(64.dp), horizontalAlignment = Alignment.End) {
                Text(score?.toString() ?: "—", style = NumStyle, fontWeight = FontWeight.Bold, color = color)
                ScoreBar((score ?: 0) / 100f, color, Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }
        if (score == null) {
            Text("No data for this yet.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
        } else if (open) {
            Column(Modifier.padding(top = 8.dp)) {
                p.factors.sortedByDescending { kotlin.math.abs(it.points * it.weight) }.forEach { f ->
                    FactorLine(f, up = if (f.points > 0.05) true else if (f.points < -0.05) false else null)
                }
            }
        } else {
            val top = p.factors.maxByOrNull { kotlin.math.abs(it.points * it.weight) }
            top?.let {
                Text(it.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/**
 * The score's own track record for this stock: how its kept scores have moved, and what
 * stocks scored like this one did next in the last backtest.
 */
internal fun LazyListScope.strengthRecordItems(
    s: BuyStrength?,
    history: List<com.abhinavxt.newsforge.core.research.ScoreMark>,
    tuning: com.abhinavxt.newsforge.data.StrengthTuning,
    onOpenBacktest: () -> Unit,
) {
    if (s == null || s.verdict == Verdict.UNKNOWN) return
    val bucket = tuning.near(s.score)
    item("bs-record") {
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
            Eyebrow("Track record")
            if (history.size >= 2) {
                val scores = history.takeLast(60).map { it.score }
                ScoreTrail(scores, Modifier.fillMaxWidth().padding(vertical = 8.dp))
                val first = scores.first()
                val last = scores.last()
                Text(
                    "Swing score %d → %d over the last %d kept readings (%s to %s).".format(
                        Locale.US, first, last, scores.size, history.takeLast(60).first().day, history.last().day,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                )
            }
            val calls = tuning.record[s.verdict]
            val confidence = tuning.confidence(s.verdict)
            if (calls != null && confidence != null) {
                Text(
                    "The app's own %s calls were right %d of %d times against the Nifty over five sessions. Allowing for luck, about %.0f%% likely to be right.".format(
                        Locale.US, s.verdict.label, calls.first, calls.first + calls.second, confidence * 100,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (bucket != null) {
                Text(
                    "In the %s backtest, scores of %d–%d went on to %s over %d sessions on average, rising %.0f%% of the time (%s against the whole list; %d cases).".format(
                        Locale.US,
                        tuning.calibrationUniverse ?: "last",
                        bucket.from, bucket.to,
                        bucket.mean?.let { "%+.2f%%".format(Locale.US, it) } ?: "—",
                        tuning.calibrationSessions,
                        (bucket.hitRate ?: 0.0) * 100,
                        bucket.excess?.let { "%+.2f points".format(Locale.US, it) } ?: "—",
                        bucket.count,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Text(
                    "Price evidence only: the backtest cannot replay news, positions or filings.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                )
            } else {
                Text(
                    "Run a backtest to see what stocks with scores like this went on to do.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Text(
                "Open the backtest",
                style = MaterialTheme.typography.labelMedium,
                color = Accent,
                modifier = Modifier.padding(top = 8.dp).clickable(onClick = onOpenBacktest),
            )
        }
    }
}

@Composable
private fun ScoreTrail(scores: List<Int>, modifier: Modifier = Modifier) {
    val line = Accent
    val grid = com.abhinavxt.newsforge.ui.theme.Hairline
    androidx.compose.foundation.Canvas(modifier.then(Modifier.padding(0.dp)).height(48.dp)) {
        val w = size.width
        val h = size.height
        fun y(v: Int) = h - v / 100f * h
        listOf(30, 50, 70).forEach { level ->
            drawLine(grid, androidx.compose.ui.geometry.Offset(0f, y(level)), androidx.compose.ui.geometry.Offset(w, y(level)), strokeWidth = 1f)
        }
        val path = androidx.compose.ui.graphics.Path()
        scores.forEachIndexed { i, v ->
            val x = if (scores.size == 1) w else i.toFloat() / (scores.size - 1) * w
            if (i == 0) path.moveTo(x, y(v)) else path.lineTo(x, y(v))
        }
        drawPath(path, line, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f))
    }
}
