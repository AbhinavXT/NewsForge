package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.TrendLine
import com.abhinavxt.newsforge.core.research.Trends
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** On a company's page: what is worth a look, then each line over the years. */
internal fun LazyListScope.trendItems(f: Fundamentals) {
    val trends = Trends.of(f)
    item(key = "trends-title") { SectionTitle("Over the years", Modifier.semantics(mergeDescendants = true) { heading() }) }
    item(key = "trends-warnings") { WarningsCard(trends) }
    trends.lines.forEach { line -> item(key = "trends-" + line.name) { LineCard(line) } }
    item(key = "trends-every-year") { EveryYear(trends) }
}

private val CARD = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)
private val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
private const val SHOWN = 4

@Composable
private fun WarningsCard(t: Trends) = NfCard(CARD) {
    Text("Worth a look", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
    if (t.years < Trends.MIN_YEARS) {
        Sentence("Only ${t.years} ${if (t.years == 1) "year" else "years"} of accounts known; the yearly checks need ${Trends.MIN_YEARS}.")
    }
    t.warnings.take(SHOWN).forEach { Sentence(it) }
    if (t.warnings.size > SHOWN) Sentence("${t.warnings.size - SHOWN} more of the checks found a warning; the figures are below.")
    if (t.warnings.isEmpty()) {
        Sentence(
            when (t.checksMade) {
                0 -> "No check could be made."
                1 -> "The one check that could be made found no warning."
                else -> "None of the ${t.checksMade} checks found a warning."
            },
        )
    }
    if (t.checksNotMade > 0) {
        Text(
            "${t.checksNotMade} could not be made: figures missing, or no profit to measure from.",
            style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun Sentence(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))

/** Label and value side by side; at large font sizes the value wraps under the label. */
@Composable
private fun Figure(label: String, value: String) = FlowRow(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp))
    Text(value, style = NumStyle)
}

@Composable
private fun LineCard(line: TrendLine) = NfCard(CARD) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(
            line.name + if (line.quarterly) ", by quarter" else "",
            style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() },
        )
        val first = line.first
        val last = line.last
        if (first == null || last == null) {
            Text("Not known.", style = MaterialTheme.typography.bodyMedium, color = Chalk500)
        } else {
            if (first != last) Figure(first.period.format(MONTH), line.format(first.value))
            Figure(last.period.format(MONTH), line.format(last.value))
            line.growth?.let { Figure("Growth a year", "%.1f%%".format(Locale.US, it)) }
            Bars(line)
            line.note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp)) }
        }
    }
}

/** One bar a period, a loss hanging below the line; a period that is not known leaves its place empty. */
@Composable
private fun Bars(line: TrendLine) {
    val values = line.points.mapNotNull { it.value }
    val biggest = values.maxOf { abs(it) }.takeIf { it > 0 } ?: return
    val height = 40
    // Only as much room under the line as the deepest bar needs.
    val below = values.any { it < 0 }
    val depth = (height * -minOf(values.min(), 0.0) / biggest).coerceAtLeast(2.0).dp
    // The figures above say the same to a screen reader.
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        line.points.forEach { point ->
            val v = point.value
            val size = if (v == null) 0.dp else (height * abs(v) / biggest).coerceAtLeast(2.0).dp
            Column(Modifier.weight(1f)) {
                Box(Modifier.fillMaxWidth().height(height.dp), contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
                    if (v != null && v >= 0) Box(Modifier.fillMaxWidth().height(size).background(MaterialTheme.colorScheme.primary))
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Chalk500))
                if (below) {
                    Box(Modifier.fillMaxWidth().height(depth)) {
                        if (v != null && v < 0) Box(Modifier.fillMaxWidth().height(size).background(QuoteDown))
                    }
                }
            }
        }
    }
    if (below) Text("Bars under the line are below zero.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
}

/** The same figures as a plain list, newest first. */
@Composable
private fun EveryYear(t: Trends) {
    var shown by rememberSaveable { mutableStateOf(false) }
    Column {
        TonalButton(if (shown) "Hide every year" else "Show every year", { shown = !shown }, CARD.fillMaxWidth())
        if (!shown) return@Column
        for (quarterly in listOf(false, true)) {
            val lines = t.lines.filter { it.quarterly == quarterly }
            val periods: List<YearMonth> = lines.flatMap { line -> line.points.map { it.period } }.distinct().sortedDescending()
            periods.forEach { period ->
                NfCard(CARD) {
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                        Text(
                            (if (quarterly) "Quarter to " else "Year to ") + period.format(MONTH),
                            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() },
                        )
                        lines.forEach { line -> Figure(line.name, line.format(line.points.firstOrNull { it.period == period }?.value)) }
                    }
                }
            }
        }
    }
}
