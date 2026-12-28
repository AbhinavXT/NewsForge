package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.research.Forecasts
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.ResultsCards
import com.abhinavxt.newsforge.core.research.ResultsRow
import com.abhinavxt.newsforge.data.ForecastRepository
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Mono
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp

/**
 * The quarter just filed beside the same one a year before, and beside the reader's forecast if they made one.
 * Draws nothing once the filing is no longer fresh.
 */
@Composable
fun ResultsDayCard(
    held: HeldResults,
    symbol: String,
    fundamentals: Fundamentals?,
    forecasts: ForecastRepository,
    onOpenFiling: (String) -> Unit,
    onOpenDocuments: () -> Unit,
) {
    // Read each time, so figures typed on the Company tab show on coming back.
    val draft = forecasts.get(symbol)
    val card = remember(held, fundamentals, draft) {
        val forecast = fundamentals?.let { Forecasts.of(it, null, draft) }
        ResultsCards.of(held.quarters, held.events, forecast, System.currentTimeMillis())
    } ?: return

    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        Eyebrow("${card.quarter} results", Modifier.semantics { heading() })
        Text("${card.basis} · ${card.filed}", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
        Text("Amounts in crore; EPS is rupees a share.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        // Each row is read out whole, so the column names are not read on their own.
        Row(Modifier.fillMaxWidth().padding(top = 8.dp).clearAndSetSemantics {}) {
            Cell("", Modifier.weight(LABEL_WEIGHT), TextAlign.Start)
            Cell("This quarter", Modifier.weight(1f))
            if (card.yearAgo) {
                Cell("Year ago", Modifier.weight(1f))
                Cell("Change", Modifier.weight(1f))
            }
        }
        card.rows.forEach { Figures(it, card.yearAgo) }
        if (!card.yearAgo) Text("Year-ago not available.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
        card.notes.forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp)) }
        if (card.forecast.isNotEmpty()) {
            Eyebrow("Against your forecast", Modifier.padding(top = 12.dp).semantics { heading() })
            card.forecast.forEach {
                Text(
                    "${it.label}: ${it.text}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        val url = card.url
        if (url != null) TextButton(onClick = { onOpenFiling(url) }) { Text("Open the filing at NSE") }
        else TextButton(onClick = onOpenDocuments) { Text("Open filings") }
    }
}

private const val LABEL_WEIGHT = 1.1f

@Composable
private fun Figures(row: ResultsRow, yearAgo: Boolean) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).clearAndSetSemantics { contentDescription = row.spoken }) {
        Cell(row.label, Modifier.weight(LABEL_WEIGHT), TextAlign.Start, MaterialTheme.colorScheme.onSurface)
        Cell(row.now, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, mono = true)
        if (yearAgo) {
            Cell(row.then, Modifier.weight(1f), mono = true)
            val color = when (row.up) {
                true -> QuoteUp
                false -> QuoteDown
                null -> Chalk500
            }
            Cell(row.change, Modifier.weight(1f), color = color)
        }
    }
}

@Composable
private fun Cell(
    text: String,
    modifier: Modifier,
    align: TextAlign = TextAlign.End,
    color: androidx.compose.ui.graphics.Color = Chalk500,
    mono: Boolean = false,
) {
    Text(
        text,
        modifier.padding(start = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        fontFamily = if (mono) Mono else null,
        textAlign = align,
        color = color,
    )
}
