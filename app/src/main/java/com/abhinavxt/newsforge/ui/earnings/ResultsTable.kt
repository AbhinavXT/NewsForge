package com.abhinavxt.newsforge.ui.earnings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.calendar.ReportedResult
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.ExcelButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import java.util.Locale

private data class ResultRow(val symbol: String, val quarter: String, val sales: Double?, val profit: Double?, val move: Double?)

private const val MAX_ROWS = 40

/** Everyone who just reported, side by side, fastest profit growth first. Fills in as each company's page is read. */
@Composable
fun ResultsTable(reported: List<ReportedResult>, research: ResearchRepository, onOpenSymbol: (String) -> Unit) {
    val rows by produceState(emptyList<ResultRow>(), reported.map { it.symbol }) {
        val found = ArrayList<ResultRow>()
        for (r in reported.take(MAX_ROWS)) {
            val f = try { research.fundamentals(r.symbol) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: continue
            val quarter = f.quarters.lastOrNull()?.period ?: continue
            found += ResultRow(r.symbol, quarter, f.salesYoY, f.profitYoY, r.movePercent)
            value = found.sortedByDescending { it.profit ?: Double.NEGATIVE_INFINITY }
        }
    }
    if (rows.isEmpty()) return
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow("Against the same quarter last year", Modifier.weight(1f))
            ExcelButton("latest-results", "Results") { listOf(listOf("Symbol", "Quarter", "Sales growth %", "Profit growth %", "Price today %")) + rows.map { listOf(it.symbol, it.quarter, it.sales, it.profit, it.move) } }
        }
        Row(Modifier.fillMaxWidth()) {
            Text("", Modifier.weight(1.6f))
            listOf("Sales", "Profit", "Price").forEach { Text(it, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = Chalk500, textAlign = TextAlign.End) }
        }
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth().clickable { onOpenSymbol(r.symbol) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.layout.Column(Modifier.weight(1.6f)) {
                    Text(r.symbol, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(r.quarter, style = MaterialTheme.typography.labelSmall, color = Chalk500)
                }
                Change(r.sales); Change(r.profit); Change(r.move, 1)
            }
        }
        Text("From Screener.in, which can take a day to add a new quarter: check the quarter under each name.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun RowScope.Change(v: Double?, digits: Int = 0) = Text(
    v?.let { "%+,.${digits}f%%".format(Locale.US, it) } ?: "–", Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall,
    color = if (v == null) Chalk500 else if (v >= 0) QuoteUp else QuoteDown,
)
