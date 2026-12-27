package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.research.QuarterSegments
import com.abhinavxt.newsforge.core.research.SegmentTable
import com.abhinavxt.newsforge.core.research.Segments
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import java.time.format.DateTimeFormatter
import java.util.Locale

/** On a company's page: where its sales and profit come from. Nothing for a company with one business. */
internal fun LazyListScope.segmentItems(quarters: List<QuarterSegments>, onNeeded: suspend () -> Unit) {
    item(key = "segments-load") { LaunchedEffect(Unit) { onNeeded() } }
    val table = Segments.table(quarters) ?: return
    item(key = "segments-title") { SectionTitle("Sales and profit by business", trailing = { Pill(QUARTER.format(table.quarter), Chalk500) }) }
    item(key = "segments") { SegmentsCard(table) }
}

@Composable
private fun SegmentsCard(table: SegmentTable) {
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        Row(Modifier.fillMaxWidth()) {
            Text("₹ Cr", Modifier.weight(1.6f), style = NumStyle, color = Chalk500)
            for (label in listOf("Sales", "Profit")) Text(label, style = NumStyle, color = Chalk500, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
        table.lines.forEach { l ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(Modifier.weight(1.6f).padding(end = 8.dp)) {
                    Text(l.segment.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    if (l.share >= 0.5) Text("%.0f%% of sales".format(Locale.US, l.share), style = MaterialTheme.typography.labelSmall, color = Chalk500)
                }
                QuarterCell(l.segment.sales, l.salesYoY)
                QuarterCell(l.segment.profit, l.profitYoY)
            }
        }
        Text(
            (if (table.regrouped) "The company has regrouped its businesses since last year, so changes are not shown. " else if (table.otherPeriod) "The filings cover different periods this year and last, so changes are not shown. " else if (table.lines.any { it.salesYoY != null }) "The small figure is the change on the same quarter a year before. " else "") +
                "Profit is before interest and tax. Sales include what the businesses sell to each other. From the results filed with NSE.",
            style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

private val QUARTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
