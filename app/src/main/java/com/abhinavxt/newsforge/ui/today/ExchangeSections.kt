package com.abhinavxt.newsforge.ui.today

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.market.ActiveOption
import com.abhinavxt.newsforge.core.market.BulkDeal
import com.abhinavxt.newsforge.core.market.FuturesOi
import com.abhinavxt.newsforge.core.market.OiBuildUp
import com.abhinavxt.newsforge.core.market.ParticipantOi
import com.abhinavxt.newsforge.core.market.SnapshotList
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.util.Locale

/*
 * The Today screen's exchange-wide sections: whole-market breadth and indices, the
 * exchange's own ranked lists, futures open interest, who holds what in derivatives, and
 * the bulk and block deal files. Kept out of TodayScreen so that file stays about the
 * trader's own list.
 */

/** Whole-market breadth, the headline indices and turnover, in one card. */
internal fun LazyListScope.pulseItems(state: TodayUiState) {
    val pulse = state.pulse ?: return
    val stats = pulse.stats
    if (stats == null && pulse.indices.isEmpty()) return
    item(key = "pulse") {
        NfCard(
            modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Eyebrow("Whole exchange", Modifier.weight(1f))
                stats?.asOf?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500) }
            }
            stats?.let { s ->
                StatStrip(
                    // One number a cell, its counterpart as the caption: "1784 / 1623"
                    // does not fit a third of a phone's width.
                    listOfNotNull(
                        Stat(
                            "Advancing", s.advances.toString(), caption = "${s.declines} declining",
                            color = if (s.advances >= s.declines) QuoteUp else QuoteDown,
                        ),
                        if (s.yearHighs != null && s.yearLows != null) {
                            Stat(
                                "52w highs", s.yearHighs.toString(), caption = "${s.yearLows} lows",
                                color = if (s.yearHighs >= s.yearLows) QuoteUp else QuoteDown,
                            )
                        } else {
                            null
                        },
                        if (s.upperCircuits != null && s.lowerCircuits != null) {
                            Stat("Circuits", "${s.upperCircuits} ↑", caption = "${s.lowerCircuits} lower")
                        } else {
                            null
                        },
                    ),
                    Modifier.padding(top = 8.dp, bottom = 6.dp),
                )
            }
            for (index in pulse.indices.take(6)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(index.name, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    index.offYearHighPercent?.takeIf { it >= 0.5 }?.let {
                        Text(
                            "%.1f%% off high".format(Locale.US, it),
                            style = MaterialTheme.typography.labelSmall,
                            color = Chalk500,
                            modifier = Modifier.padding(end = 10.dp),
                        )
                    }
                    Text("%,.2f".format(Locale.US, index.last), style = NumStyle, modifier = Modifier.padding(end = 10.dp))
                    index.changePercent?.let { Delta(it) }
                }
            }
            val cash = pulse.turnover.firstOrNull { it.segment.equals("Equity", ignoreCase = true) }
            val fno = pulse.turnover.firstOrNull { it.segment.equals("Equity Derivatives", ignoreCase = true) }
            val lines = listOfNotNull(
                listOfNotNull(
                    cash?.let { "Cash ₹%,.0f cr".format(Locale.US, it.valueRupees / 1e7) },
                    fno?.let { "F&O ₹%,.0f cr".format(Locale.US, it.valueRupees / 1e7) },
                ).takeIf { it.isNotEmpty() }?.joinToString(" · ", prefix = "Turnover: "),
                stats?.marketCapLakhCrore?.let { "Market value ₹%,.1f lakh cr".format(Locale.US, it) },
                pulse.ipo?.let { "IPOs this year: ${it.tradingAboveIssue} above issue, ${it.tradingBelowIssue} below" },
            )
            for (line in lines) {
                Text(line, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** The exchange's ranked lists and the futures open-interest read. */
internal fun LazyListScope.exchangeItems(state: TodayUiState, onOpenSymbol: (String) -> Unit) {
    val pulse = state.pulse
    val lists = pulse?.movers.orEmpty()
    if (lists.isNotEmpty()) {
        item(key = "nse-movers-title") {
            SectionTitle(
                "Across the exchange",
                trailing = pulse?.moversStampedAt?.let { { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500) } },
            )
        }
        item(key = "nse-movers") {
            var tab by rememberSaveable { mutableStateOf(lists.keys.first().name) }
            val chosen = lists.keys.firstOrNull { it.name == tab } ?: lists.keys.first()
            Column {
                ChipStrip {
                    for (list in lists.keys) {
                        NfChip(
                            list.label,
                            selected = list == chosen,
                            onClick = { tab = list.name },
                            accent = when (list) {
                                SnapshotList.GAINERS -> QuoteUp
                                SnapshotList.LOSERS -> QuoteDown
                                else -> null
                            },
                        )
                    }
                }
                for (mover in lists[chosen].orEmpty().take(10)) {
                    ExchangeRow(
                        symbol = mover.symbol,
                        detail = listOfNotNull(
                            mover.valueRupees?.let { "₹%,.0f cr".format(Locale.US, it / 1e7) },
                            mover.corporateAction,
                        ).joinToString(" · ").ifEmpty { null },
                        change = mover.changePercent,
                        onClick = { onOpenSymbol(mover.symbol) },
                    )
                }
            }
        }
    }

    val day = state.derivatives ?: return
    if (day.futures.isEmpty()) return
    if (state.followedFutures.isNotEmpty()) {
        item(key = "fut-mine-title") { SectionTitle("Futures, your list", count = state.followedFutures.size) }
        item(key = "fut-mine-note") { NoteLine("Last session's open interest across all expiries, read with the price.") }
        items(state.followedFutures.take(12), key = { "fut-mine-${it.symbol}" }) { row ->
            FuturesRow(row) { onOpenSymbol(row.symbol) }
        }
    }
    item(key = "oi-title") {
        SectionTitle(
            "Open interest build-up",
            trailing = day.date?.let { { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500) } },
        )
    }
    item(key = "oi-lists") {
        var tab by rememberSaveable { mutableStateOf(OiBuildUp.LONG_BUILD_UP.name) }
        val chosen = OiBuildUp.valueOf(tab)
        Column {
            ChipStrip {
                for (kind in OiBuildUp.entries) {
                    NfChip(
                        kind.label,
                        selected = kind == chosen,
                        onClick = { tab = kind.name },
                        accent = if (kind.bullish) QuoteUp else QuoteDown,
                    )
                }
            }
            NoteLine(chosen.meaning)
            val rows = day.buildUps(chosen)
            if (rows.isEmpty()) NoteLine("No stock futures fit this last session.")
            for (row in rows) FuturesRow(row) { onOpenSymbol(row.symbol) }
        }
    }
    positioningItems(state)
}

/** Who holds what in index derivatives, and the day's busiest option contracts. */
private fun LazyListScope.positioningItems(state: TodayUiState) {
    val day = state.derivatives
    val fii = day?.participant("FII")
    val client = day?.participant("Client")
    val active = state.pulse?.activeOptions
    if (fii == null && active == null) return
    item(key = "pos-title") { SectionTitle("Derivatives positioning") }
    item(key = "pos-card") {
        NfCard(
            modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            if (fii != null) {
                Eyebrow("Index futures, long share" + (day.date?.let { " · $it" }.orEmpty()))
                StatStrip(
                    listOfNotNull(
                        participantStat("FII", fii),
                        client?.let { participantStat("Clients", it) },
                        day.participant("Pro")?.let { participantStat("Pro", it) },
                    ),
                    Modifier.padding(top = 8.dp, bottom = 4.dp),
                )
                Text(
                    "FII net index futures %,d contracts · net index options %,d".format(
                        Locale.US, fii.indexFuturesNet, fii.indexOptionsNet,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                )
                NoteLine(
                    "Below 50 % means more short than long. Foreign funds and clients usually sit on opposite sides, so read the two together.",
                    padded = false,
                )
            }
            if (active != null) {
                Eyebrow(
                    "Busiest options" + (active.asOf?.let { " · $it" }.orEmpty()),
                    Modifier.padding(top = if (fii != null) 10.dp else 0.dp),
                )
                for ((label, list) in listOf("Calls" to active.calls, "Puts" to active.puts, "By OI" to active.byOpenInterest)) {
                    if (list.isEmpty()) continue
                    Text(label, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
                    for (option in list.take(3)) OptionLine(option)
                }
            }
        }
    }
}

/** Bulk and block deals from the exchange's daily files: who bought and sold, by name. */
internal fun LazyListScope.dealItems(state: TodayUiState, onOpenSymbol: (String) -> Unit) {
    val deals = state.derivatives?.bulkDeals.orEmpty()
    if (deals.isEmpty()) return
    val mine = state.followedDeals
    val shown = (mine + deals.filter { it !in mine }).take(12)
    item(key = "bulk-title") {
        SectionTitle(
            "Bulk & block deals",
            count = deals.size,
            trailing = deals.first().date.takeIf { it.isNotEmpty() }?.let { { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500) } },
        )
    }
    item(key = "bulk-note") {
        NoteLine(
            if (mine.isNotEmpty()) "${mine.size} in your list, shown first. Then the largest by value." else "Largest by value. Over 0.5 % of a company's shares in a day is a bulk deal.",
        )
    }
    // No key: a client can report the same quantity twice, and a repeated key crashes the list.
    items(shown) { deal ->
        DealRow(deal) { onOpenSymbol(deal.symbol) }
    }
}

private fun participantStat(label: String, row: ParticipantOi): Stat? {
    val long = row.indexFuturesLongPercent ?: return null
    return Stat(
        label, "%.0f%%".format(Locale.US, long),
        color = when {
            long >= 60 -> QuoteUp
            long <= 30 -> QuoteDown
            else -> null
        },
    )
}

@Composable
private fun OptionLine(option: ActiveOption) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            option.contract,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text("%,.2f".format(Locale.US, option.lastPrice), style = NumStyle, modifier = Modifier.padding(end = 10.dp))
        option.changePercent?.let { Delta(it) }
    }
}

@Composable
private fun FuturesRow(row: FuturesOi, onClick: () -> Unit) {
    val kind = row.buildUp
    ExchangeRow(
        symbol = row.symbol,
        detail = listOfNotNull(
            row.oiChangePercent?.let { "OI %+.1f%%".format(Locale.US, it) },
            kind?.label,
        ).joinToString(" · ").ifEmpty { null },
        detailColor = when (kind?.bullish) {
            true -> QuoteUp
            false -> QuoteDown
            null -> Chalk500
        },
        change = row.priceChangePercent,
        onClick = onClick,
    )
}

@Composable
private fun DealRow(deal: BulkDeal, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ScreenGutter, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                deal.symbol + if (deal.block) " · block" else "",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                deal.client,
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                if (deal.buy) "BUY" else "SELL",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (deal.buy) QuoteUp else QuoteDown,
            )
            Text("₹%,.1f cr @ %,.2f".format(Locale.US, deal.valueRupees / 1e7, deal.price), style = NumStyle)
        }
    }
}

@Composable
private fun ExchangeRow(
    symbol: String,
    detail: String?,
    change: Double?,
    onClick: () -> Unit,
    detailColor: Color = Chalk500,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ScreenGutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        detail?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = detailColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp, end = 10.dp).weight(1.4f, fill = false),
            )
        }
        change?.let { Delta(it) }
    }
}

@Composable
private fun NoteLine(text: String, padded: Boolean = true) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = Chalk500,
        modifier = if (padded) Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp) else Modifier.padding(top = 4.dp),
    )
}
