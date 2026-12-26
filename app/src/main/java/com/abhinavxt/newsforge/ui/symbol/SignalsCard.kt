package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.ScanSide
import com.abhinavxt.newsforge.core.scan.SymbolSignals
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The scans this company passes today, its pivot levels, and where it trades against the
 * average price paid since its latest story.
 */
@Composable
fun SignalsCard(signals: SymbolSignals, modifier: Modifier = Modifier) {
    if (signals.isEmpty) return
    NfCard(modifier, contentPadding = PaddingValues(14.dp)) {
        if (signals.hits.isNotEmpty()) {
            Eyebrow("Scans passing today")
            Column(Modifier.padding(top = 6.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (hit in signals.hits.take(MAX_HITS)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val color = when (hit.rule.side) {
                            ScanSide.BULL -> QuoteUp
                            ScanSide.BEAR -> QuoteDown
                            ScanSide.NEUTRAL -> Chalk500
                        }
                        val arrow = when (hit.rule.side) {
                            ScanSide.BULL -> "▲ "
                            ScanSide.BEAR -> "▼ "
                            ScanSide.NEUTRAL -> ""
                        }
                        Pill(arrow + hit.rule.name, color)
                        val age = if (hit.rule.noStreak) null else if (hit.fresh) "new" else "day ${hit.streak}"
                        val note = listOfNotNull(age, EventGaps.UNCHECKED.takeIf { hit.bonusUnchecked }).joinToString(" · ")
                        if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.labelSmall, color = Chalk500)
                        signals.records[hit.rule.id]?.let { record ->
                            Text(
                                "· here before: ${record.signals}×, " +
                                    "${"%+.1f".format(Locale.US, record.averagePercent)}% avg after ${SymbolSignals.HORIZON}d",
                                style = MaterialTheme.typography.labelSmall,
                                color = Chalk500,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        signals.storyVwap?.let { vwap ->
            Eyebrow("Since the latest story")
            signals.storyTitle?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = Chalk500,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            KeyValue(
                if (signals.intradayVwap) "Anchored VWAP" else "Anchored VWAP (daily)",
                "%,.2f".format(Locale.US, vwap.value),
            )
            signals.last?.let { last ->
                val gap = (last - vwap.value) / vwap.value * 100.0
                val above = gap >= 0
                KeyValue(
                    "Price vs it",
                    (if (above) "▲ above " else "▼ below ") + "%.2f".format(Locale.US, kotlin.math.abs(gap)) + "%",
                    valueColor = if (above) QuoteUp else QuoteDown,
                )
                Text(
                    if (above) "Buyers since the news are ahead on average." else "Sellers since the news are ahead on average.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }
        }

        signals.pivots?.let { p ->
            val from = signals.pivotsFromMillis?.let {
                Instant.ofEpochMilli(it).atZone(MarketClock.ZONE).format(DAY)
            }
            Eyebrow(if (from != null) "Pivots from $from" else "Pivots")
            Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                KeyValue("Central range", "%,.2f to %,.2f".format(Locale.US, p.cpr.first, p.cpr.second))
                for ((label, value) in p.levels()) {
                    KeyValue(
                        label,
                        "%,.2f".format(Locale.US, value),
                        valueColor = when {
                            label.startsWith("R") -> QuoteDown
                            label.startsWith("S") -> QuoteUp
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
        }
    }
}

private const val MAX_HITS = 6
private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.US)
