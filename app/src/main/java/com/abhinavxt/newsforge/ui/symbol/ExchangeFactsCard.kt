package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.market.BulkDeal
import com.abhinavxt.newsforge.core.market.DerivativesDay
import com.abhinavxt.newsforge.core.market.FuturesOi
import com.abhinavxt.newsforge.core.market.SymbolMeta
import com.abhinavxt.newsforge.core.market.TradeFlags
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.util.Locale

/** What the exchange's listing and end-of-day files say about one stock. */
data class SymbolExchangeFacts(
    val meta: SymbolMeta?,
    val futures: FuturesOi?,
    /** Open interest as a share of the market-wide limit, per cent. */
    val limitUse: Double?,
    val deals: List<BulkDeal>,
    val sessionDate: String?,
) {
    val isEmpty: Boolean get() = meta == null && futures == null && limitUse == null && deals.isEmpty()

    companion object {
        fun of(symbol: String, meta: SymbolMeta?, day: DerivativesDay, flags: TradeFlags): SymbolExchangeFacts? {
            val key = symbol.trim().uppercase(Locale.US)
            return SymbolExchangeFacts(
                meta = meta,
                futures = day.futures[key],
                limitUse = flags.limitUse[key],
                deals = day.bulkDeals.filter { it.symbol == key },
                sessionDate = day.date,
            ).takeUnless { it.isEmpty }
        }
    }
}

@Composable
fun ExchangeFactsCard(facts: SymbolExchangeFacts, modifier: Modifier = Modifier) {
    NfCard(
        modifier = modifier.padding(horizontal = ScreenGutter, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        Eyebrow("Exchange files")
        facts.meta?.let { meta ->
            FlowRow(
                Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Pill(if (meta.inFno) "In F&O" else "Cash only", Chalk500)
                if (meta.lendable) Pill("Lendable (SLB)", Chalk500)
                if (meta.etf) Pill("ETF", Chalk500)
                if (meta.suspended) Pill("Suspended", QuoteDown, dot = true)
                if (meta.delisted) Pill("Delisted", QuoteDown, dot = true)
            }
            meta.isin?.let {
                Text("ISIN $it", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
            }
        }
        facts.futures?.let { f ->
            Text(
                "Futures" + (facts.sessionDate?.let { ", $it" }.orEmpty()),
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 10.dp),
            )
            val kind = f.buildUp
            Text(
                kind?.label ?: "No clear build-up",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = when (kind?.bullish) {
                    true -> QuoteUp
                    false -> QuoteDown
                    null -> MaterialTheme.colorScheme.onSurface
                },
            )
            Text(
                listOfNotNull(
                    f.priceChangePercent?.let { "Price %+.2f%%".format(Locale.US, it) },
                    f.oiChangePercent?.let { "OI %+.1f%%".format(Locale.US, it) },
                    "%,d shares open".format(Locale.US, f.openInterest),
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            kind?.let { Text(it.meaning, style = MaterialTheme.typography.labelSmall, color = Chalk500) }
        }
        facts.limitUse?.let { used ->
            Text(
                "Open interest at %.0f%% of its market-wide limit%s".format(
                    Locale.US, used, if (used >= 95) ": in the ban" else if (used >= 80) ": close to the 95 % ban" else "",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (used >= 80) QuoteDown else Chalk500,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (facts.deals.isNotEmpty()) {
            Text("Bulk & block deals", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 10.dp))
            for (deal in facts.deals.take(6)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (deal.buy) "BUY" else "SELL",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (deal.buy) QuoteUp else QuoteDown,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Text(
                        deal.client,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "₹%,.1f cr @ %,.2f".format(Locale.US, deal.valueRupees / 1e7, deal.price),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}
