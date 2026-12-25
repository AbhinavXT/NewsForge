package com.abhinavxt.newsforge.ui.today

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.plan.EquityPoint
import com.abhinavxt.newsforge.core.plan.JournalReport
import com.abhinavxt.newsforge.core.plan.Mistake
import com.abhinavxt.newsforge.core.plan.SetupComparison
import com.abhinavxt.newsforge.core.plan.SliceStats
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.util.Locale

/** Tick what went wrong; nothing ticked means nothing did. */
@Composable
internal fun MistakeChips(picked: Set<Mistake>, onChange: (Set<Mistake>) -> Unit) {
    Eyebrow("What went wrong?", Modifier.padding(top = 6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Mistake.entries.forEach { m -> NfChip(m.label, selected = m in picked, onClick = { onChange(if (m in picked) picked - m else picked + m) }) }
    }
}

/** The journal's numbers: the curve, the edge per trade, where it comes from. */
internal fun LazyListScope.journalReportItems(report: JournalReport, comparisons: List<SetupComparison>, ignored: List<com.abhinavxt.newsforge.core.plan.SliceStats> = emptyList()) {
    item(key = "report-title") { SectionTitle("Your record", count = report.closed) }
    item(key = "report-strip") {
        StatStrip(
            listOf(
                Stat("Win rate", "%.0f%%".format(Locale.US, report.winRate * 100), "${report.wins}W · ${report.losses}L"),
                Stat(
                    "Expectancy",
                    "%+.2fR".format(Locale.US, report.expectancyR),
                    "per trade",
                    if (report.expectancyR >= 0) QuoteUp else QuoteDown,
                ),
                Stat(
                    "Net",
                    rupees(report.totalRupees),
                    report.profitFactor?.let { "PF %.2f".format(Locale.US, it) } ?: "no losses yet",
                    if (report.totalRupees >= 0) QuoteUp else QuoteDown,
                ),
            ),
            Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
        )
    }
    if (report.curve.size >= 2) {
        item(key = "report-curve") {
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), contentPadding = PaddingValues(12.dp)) {
                Eyebrow("Equity curve, rupees after each closed trade")
                EquityCurve(report.curve, Modifier.padding(top = 8.dp))
            }
        }
    }
    item(key = "report-detail") {
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
            report.averageWinR?.let { KeyValue("Average win", "%+.2fR".format(Locale.US, it), valueColor = QuoteUp) }
            report.averageLossR?.let { KeyValue("Average loss", "%+.2fR".format(Locale.US, it), valueColor = QuoteDown) }
            KeyValue("Max drawdown", rupees(-report.maxDrawdownRupees), valueColor = QuoteDown)
            KeyValue("Longest streaks", "${report.longestWinStreak} wins · ${report.longestLossStreak} losses")
            if (report.currentStreak != 0) {
                KeyValue(
                    "Now",
                    if (report.currentStreak > 0) "${report.currentStreak} wins running" else "${-report.currentStreak} losses running",
                    valueColor = if (report.currentStreak > 0) QuoteUp else QuoteDown,
                )
            }
            report.averageHoldHours?.let {
                KeyValue("Average hold", if (it < 24) "%.1f hours".format(Locale.US, it) else "%.1f days".format(Locale.US, it / 24))
            }
        }
    }
    if (report.bySide.size > 1 || report.byWeekday.size > 1) {
        item(key = "report-slices") {
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                Eyebrow("By direction")
                report.bySide.forEach { SliceRow(it) }
                if (report.byWeekday.size > 1) {
                    Eyebrow("By weekday entered", Modifier.padding(top = 10.dp))
                    report.byWeekday.forEach { SliceRow(it) }
                }
            }
        }
    }
    if (ignored.isNotEmpty()) {
        item(key = "report-ignored") {
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                Eyebrow("What ignoring each warning cost you")
                ignored.forEach { SliceRow(it) }
            }
        }
    }
    if (report.byMistake.isNotEmpty()) {
        item(key = "report-mistakes") {
            NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                Eyebrow("What each mistake cost you")
                report.byMistake.forEach { SliceRow(it) }
                Text(
                    "A trade with two mistakes counts under both.",
                    style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
    if (comparisons.isNotEmpty()) {
        item(key = "cmp-title") { SectionTitle("You against the paper record", count = comparisons.size) }
        item(key = "cmp-note") {
            Text(
                "Setups named after a scan, set beside how that scan's announced signals went. Paper winning while you lose points at execution: late entries, moved stops.",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 2.dp),
            )
        }
        comparisons.forEach { c ->
            item(key = "cmp-${c.setup}") {
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                    Text(c.setup, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    KeyValue(
                        "You, ${c.trades} trades",
                        "%.0f%% wins · %+.2fR".format(Locale.US, c.yourWinRate * 100, c.yourAverageR),
                        valueColor = if (c.yourAverageR >= 0) QuoteUp else QuoteDown,
                    )
                    KeyValue(
                        "Paper, ${c.paperSignals} signals at ${c.horizon}d",
                        "%.0f%% right · %+.2f%%".format(Locale.US, c.paperHitRate * 100, c.paperAveragePercent),
                        valueColor = if (c.paperAveragePercent >= 0) QuoteUp else QuoteDown,
                    )
                    val gap = c.yourWinRate - c.paperHitRate
                    if (kotlin.math.abs(gap) >= 0.15) {
                        Text(
                            if (gap < 0) "You win %.0f points less often than the signals do.".format(Locale.US, -gap * 100)
                            else "You beat the raw signals by %.0f points: your filter is adding something.".format(Locale.US, gap * 100),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (gap < 0) QuoteDown else QuoteUp,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SliceRow(s: SliceStats) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(s.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            "${s.trades} · %.0f%% · %+.2fR".format(Locale.US, s.winRate * 100, s.averageR),
            style = NumStyle,
            color = if (s.averageR >= 0) QuoteUp else QuoteDown,
        )
    }
}

@Composable
private fun EquityCurve(points: List<EquityPoint>, modifier: Modifier = Modifier) {
    val values = listOf(0.0) + points.map { it.rupees }
    val min = values.min()
    val max = values.max()
    val range = (max - min).takeIf { it > 0 } ?: 1.0
    val line = if (values.last() >= 0) QuoteUp else QuoteDown
    val axis = Chalk500
    val accent = Accent
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            fun x(i: Int) = i * size.width / (values.size - 1)
            fun y(v: Double) = ((max - v) / range * size.height).toFloat()
            drawLine(axis.copy(alpha = 0.5f), Offset(0f, y(0.0)), Offset(size.width, y(0.0)), strokeWidth = 1f)
            val path = Path().apply {
                values.forEachIndexed { i, v -> if (i == 0) moveTo(x(i), y(v)) else lineTo(x(i), y(v)) }
            }
            drawPath(path, line, style = Stroke(width = 3f))
            // The deepest point is the one a reader should see first.
            val low = values.indexOf(min)
            drawCircle(accent, radius = 4f, center = Offset(x(low), y(min)))
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text("High ${rupees(max)}", style = NumStyle, color = Chalk500, modifier = Modifier.weight(1f))
            Text("Low ${rupees(min)}", style = NumStyle, color = Chalk500)
        }
    }
}

private fun rupees(v: Double): String = (if (v < 0) "−₹" else "₹") + "%,.0f".format(Locale.US, kotlin.math.abs(v))
