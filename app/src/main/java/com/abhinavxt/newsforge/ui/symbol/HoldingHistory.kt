package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.HoldingHistories
import com.abhinavxt.newsforge.core.research.HoldingHistory
import com.abhinavxt.newsforge.core.research.HoldingRow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import java.util.Locale
import kotlin.math.abs

/** Each holder group's share quarter by quarter, from the saved Screener.in page. */
internal fun LazyListScope.holdingHistoryItems(f: Fundamentals) {
    val history = HoldingHistories.of(f) ?: return
    item(key = "holding-history-title") {
        SectionTitle("Shareholding by quarter", Modifier.semantics(mergeDescendants = true) { heading() })
    }
    item(key = "holding-history") {
        NfCard(Modifier.padding(horizontal = ScreenGutter)) { HoldingTable(history) }
    }
    item(key = "holding-history-lines") {
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
            history.rows.forEach { GroupLine(history.periods, it) }
        }
    }
}

private fun percent(v: Double) = "%.2f%%".format(Locale.US, v)
private fun count(v: Long) = "%,d".format(Locale.US, v)

@Composable
private fun HoldingTable(history: HoldingHistory) {
    val scale = LocalDensity.current.fontScale
    val sideways = rememberScrollState()
    Column(Modifier.fillMaxWidth()) {
        ShareholderCount(history)
        Text(
            "Per cent of shares, newest first; swipe for earlier quarters. From Screener.in.",
            style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(vertical = 4.dp),
        )
        // Each row says its own quarters, so the headings are not a stop of their own.
        Column(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
            TableLine(null, history.periods, scale, sideways)
        }
        HorizontalDivider()
        history.rows.forEach { row -> SpokenLine(row.label, history.periods, row.values.map { it?.let(::percent) }, scale, sideways) }
        SpokenLine("No. of shareholders", history.periods, history.shareholders.map { it?.let(::count) }, scale, sideways)
    }
}

@Composable
private fun ShareholderCount(history: HoldingHistory) {
    val newest = history.periods.first()
    val now = history.shareholders.first()
    val change = history.shareholderChange
    val said = when {
        now == null -> "not known"
        change == null -> "${count(now)} in $newest. No count for the same month a year before."
        else -> "${count(now)} in $newest, " + when {
            change.change > 0 -> "up ${count(change.change)}"
            change.change < 0 -> "down ${count(abs(change.change))}"
            else -> "unchanged"
        } + (change.percent?.takeIf { change.change != 0L }?.let { " (%.1f%%)".format(Locale.US, abs(it)) } ?: "") +
            " since ${change.from}."
    }
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text("Shareholders", style = MaterialTheme.typography.titleSmall)
        Text(said, style = MaterialTheme.typography.bodyMedium)
    }
}

/** One row of the table, read out whole as one stop. */
@Composable
private fun SpokenLine(label: String, periods: List<String>, cells: List<String?>, scale: Float, sideways: ScrollState) {
    val spoken = label + ". " + periods.indices.joinToString("; ") { "${periods[it]}: ${cells[it] ?: "not known"}" }
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken }) {
        TableLine(label, cells.map { it ?: "—" }, scale, sideways)
        HorizontalDivider()
    }
}

/** The label, which stays put, and one cell a quarter, which scroll together with every other line. */
@Composable
private fun TableLine(label: String?, cells: List<String>, scale: Float, sideways: ScrollState) {
    val name: @Composable (Modifier) -> Unit = { Text(label.orEmpty(), style = MaterialTheme.typography.bodySmall, modifier = it) }
    val figures: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier.horizontalScroll(sideways)) {
            cells.forEach {
                Text(it, style = NumStyle, maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.width(84.dp * scale.coerceAtLeast(1f)).padding(start = 8.dp))
            }
        }
    }
    val height = Modifier.fillMaxWidth().heightIn(min = if (label == null) 32.dp else 48.dp).padding(vertical = 4.dp)
    if (scale > 1.3f) {
        Column(height, verticalArrangement = Arrangement.Center) {
            if (label != null) name(Modifier)
            figures(Modifier.fillMaxWidth())
        }
    } else {
        Row(height, verticalAlignment = Alignment.CenterVertically) {
            name(Modifier.width(96.dp))
            figures(Modifier.weight(1f))
        }
    }
}

/**
 * One group's share over the quarters, oldest at the left, on its own scale: the ends of the
 * scale and of the line are written out. A quarter that is not known leaves a gap.
 */
@Composable
private fun GroupLine(periods: List<String>, row: HoldingRow) {
    val oldestFirst = remember(row) { row.values.reversed() }
    val known = oldestFirst.filterNotNull()
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) {}) {
        Text(row.label, style = MaterialTheme.typography.titleSmall)
        if (known.isEmpty()) {
            Text("Not known.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            return@Column
        }
        val first = oldestFirst.indexOfFirst { it != null }
        val last = oldestFirst.indexOfLast { it != null }
        val times = periods.reversed()
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (first != last) Text("${times[first]}: ${percent(oldestFirst[first]!!)}", style = NumStyle, modifier = Modifier.padding(end = 12.dp))
            Text("${times[last]}: ${percent(oldestFirst[last]!!)}", style = NumStyle)
        }
        if (known.size < 2) return@Column
        val low = known.min()
        val high = known.max()
        // At least 5 points of height, centred, so a move of a few tenths does not look like a collapse.
        val mid = (low + high) / 2
        val top = maxOf(high, mid + MIN_SPAN / 2)
        val bottom = minOf(low, mid - MIN_SPAN / 2)
        val color = MaterialTheme.colorScheme.primary
        Canvas(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(36.dp)) {
            val inset = 3.dp.toPx()
            fun at(i: Int, v: Double) = Offset(
                inset + (size.width - 2 * inset) * i / (oldestFirst.size - 1),
                inset + (size.height - 2 * inset) * ((top - v) / (top - bottom)).toFloat(),
            )
            oldestFirst.forEachIndexed { i, v ->
                if (v == null) return@forEachIndexed
                drawCircle(color, 2.dp.toPx(), at(i, v))
                oldestFirst.getOrNull(i + 1)?.let { drawLine(color, at(i, v), at(i + 1, it), 2.dp.toPx()) }
            }
        }
        Text("Between ${percent(low)} and ${percent(high)}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
    }
}

/** The least height of a group's line, in percentage points. */
private const val MIN_SPAN = 5.0
