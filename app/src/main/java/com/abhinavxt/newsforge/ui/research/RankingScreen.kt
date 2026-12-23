package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.research.Horizon
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.ui.components.ChangePill
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScoreBar
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.util.Locale

@Composable
fun RankingScreen(
    state: RankingUiState,
    onSetUniverse: (ScanUniverse) -> Unit,
    onSetHorizon: (Horizon) -> Unit,
    onSetByStrength: (Boolean) -> Unit = {},
    onRerun: () -> Unit,
    onOpenResearch: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = "Rankings",
            subtitle = "${state.universe.label} · ${state.horizon.label}",
            onBack = onBack,
            actions = {
                IconCircleButton(R.drawable.ic_research, "Research a stock", onOpenSearch)
                IconCircleButton(R.drawable.ic_refresh, "Rank again", onRerun)
            },
        )
        SegmentedControl(
            options = Horizon.entries.map { it.label },
            selectedIndex = state.horizon.ordinal,
            onSelect = { onSetHorizon(Horizon.entries[it]) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
        )
        ChipStrip {
            NfChip("Buy strength", selected = state.byStrength, onClick = { onSetByStrength(true) })
            NfChip("Rule score", selected = !state.byStrength, onClick = { onSetByStrength(false) })
        }
        ChipStrip {
            ScanUniverse.entries.forEach { u ->
                NfChip(u.label, selected = u == state.universe, onClick = { onSetUniverse(u) })
            }
        }
        if (state.running) {
            Column(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                LinearProgressIndicator(
                    progress = { if (state.total > 0) state.done / state.total.toFloat() else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Scored ${state.done} of ${state.total}" +
                        if (state.horizon == Horizon.LONG_TERM) " · fetching fundamentals slowly to be polite to Screener.in" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            state.note?.let { note ->
                item("note") {
                    Text(note, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(ScreenGutter))
                }
            }
            item("blurb") {
                Text(
                    if (state.byStrength) {
                        "Buy strength: every signal the app reads, blended for ${state.horizon.label.lowercase()} " +
                            "and marked down for red flags. Rankings use only the fundamentals and filings already " +
                            "loaded, so a stock's full report, which reads them all, can score differently."
                    } else {
                        state.horizon.blurb + "."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                    modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
                )
            }
            val picks = state.picks
            if (picks.isNotEmpty()) {
                item("picks-title") { SectionTitle("Top picks", count = picks.size, accent = QuoteUp) }
                item("picks") {
                    NfCard(Modifier.padding(horizontal = ScreenGutter), accent = QuoteUp) {
                        Eyebrow("Where the most evidence lines up")
                        picks.forEach { row ->
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenResearch(row.symbol) }
                                    .padding(vertical = 8.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(row.symbol, style = NumStyle, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                    Text("${row.value}", style = NumStyle, fontWeight = FontWeight.Bold, color = verdictColor(row.verdict))
                                }
                                row.reasonsFor.take(2).forEach {
                                    Text("▲ " + it.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                row.reasonsAgainst.firstOrNull()?.let {
                                    Text("▼ " + it.note, style = MaterialTheme.typography.bodySmall, color = Chalk500)
                                }
                                row.redFlags.firstOrNull()?.let {
                                    Text("⚑ " + it.label + ": " + it.detail, style = MaterialTheme.typography.bodySmall, color = com.abhinavxt.newsforge.ui.theme.QuoteDown)
                                }
                            }
                        }
                    }
                }
            } else if (!state.running && state.rows.isNotEmpty()) {
                item("no-picks") {
                    Text(
                        "Nothing scores favourable on this horizon right now. Waiting is a position too.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp),
                    )
                }
            }
            if (state.rows.isNotEmpty()) {
                item("all-title") { SectionTitle("All ranked", count = state.rows.size) }
                itemsIndexed(state.rows, key = { _, row -> row.symbol }) { i, row -> RankLine(i + 1, row, onOpenResearch) }
            }
            if (state.failed > 0 && !state.running) {
                item("failed") {
                    Text(
                        "${state.failed} could not be scored: NSE sent no prices for them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Chalk500,
                        modifier = Modifier.padding(ScreenGutter),
                    )
                }
            }
            item("disclaimer") {
                Text(
                    "Rankings apply fixed rules to public data. They are a shortlist to research, not advice.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                    modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun RankLine(rank: Int, row: RankRow, onOpen: (String) -> Unit) {
    val judged = row.verdict != Verdict.UNKNOWN
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onOpen(row.symbol) }
            .semantics {
                contentDescription = "Rank $rank, ${row.symbol}, " +
                    if (judged) "score ${row.value}, ${row.verdict.label}" else "not enough data"
            }
            .padding(horizontal = ScreenGutter + 2.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("%2d".format(Locale.US, rank), style = NumStyle, color = Chalk500)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.symbol, style = NumStyle, fontWeight = FontWeight.Bold)
                row.changePercent?.let { ChangePill(it) }
            }
            Text(
                row.redFlags.firstOrNull()?.let { "⚑ " + it.label } ?: (row.reasonsFor.firstOrNull() ?: row.reasonsAgainst.firstOrNull())?.note ?: row.verdict.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(Modifier.width(72.dp), horizontalAlignment = Alignment.End) {
            Text(
                if (judged) "${row.value}" else "—",
                style = NumStyle,
                fontWeight = FontWeight.Bold,
                color = verdictColor(row.verdict),
            )
            ScoreBar(if (judged) row.value / 100f else 0f, if (judged) verdictColor(row.verdict) else Accent, Modifier.fillMaxWidth().padding(top = 4.dp))
            Text(row.verdict.label, style = MaterialTheme.typography.labelSmall, color = Chalk500, maxLines = 1)
        }
    }
}
