package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.plan.JournalEntry
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.data.MarketExtrasRepository
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.insiders.SastCard
import com.abhinavxt.newsforge.ui.insiders.TradeCard
import com.abhinavxt.newsforge.ui.research.StockReport
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** Tools that need a whole screen, already set to this stock. */
@Composable
internal fun ToolChips(tools: List<Pair<String, () -> Unit>>) = ChipStrip {
    tools.forEach { (label, open) -> NfChip(label, selected = false, onClick = open) }
}

/** The reader's own trades in this stock, real and on paper. */
internal fun LazyListScope.yourTradeItems(journal: List<JournalEntry>, paper: List<PaperTrade>, last: Double?, onOpenJournal: () -> Unit) {
    if (journal.isNotEmpty()) {
        item(key = "mine-title") { SectionTitle("Your trades", count = journal.size) }
        items(journal, key = { "mine-${it.id}" }) { com.abhinavxt.newsforge.ui.today.TradeCard(it, last, { onOpenJournal() }) {} }
    }
    if (paper.isNotEmpty()) {
        item(key = "paper-title") { SectionTitle("Paper trades", count = paper.size) }
        item(key = "paper") {
            NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                paper.forEach { t ->
                    val now = t.exit ?: last
                    val profit = now?.takeIf { !t.pending }?.let { (if (t.long) it - t.entry else t.entry - it) * t.quantity }
                    KeyValue(
                        "${if (t.long) "Bought" else "Sold"} ${t.quantity} at %,.2f".format(Locale.US, t.entry),
                        when {
                            t.pending -> if (t.open) "waiting to fill" else "not filled"
                            profit == null -> "open"
                            else -> "₹%+,.0f".format(Locale.US, profit) + if (t.exit == null) " so far" else ""
                        },
                        valueColor = if (profit == null) Chalk500 else if (profit >= 0) QuoteUp else QuoteDown,
                    )
                }
            }
        }
    }
}

/** Who is buying, selling and pledging the company, which of the reader's funds hold it, and what it has paid out. */
internal fun LazyListScope.ownerItems(report: StockReport?, funds: List<Pair<String, Double>>, extras: MarketExtrasRepository, symbol: String, onOpenLink: (String) -> Unit) {
    if (funds.isNotEmpty()) {
        item(key = "funds-title") { SectionTitle("Your funds that hold it", count = funds.size) }
        item(key = "funds") {
            NfCard(Modifier.padding(horizontal = ScreenGutter)) { funds.forEach { (fund, percent) -> KeyValue(fund, "%.1f%%".format(Locale.US, percent)) } }
        }
    }
    report?.fundamentals?.let { f ->
        item(key = "held-title") { SectionTitle("Who owns it") }
        item(key = "held") {
            NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                listOf("Promoters" to f.promoterHolding, "Foreign institutions" to f.fiiHolding, "Domestic institutions" to f.diiHolding)
                    .forEach { (label, v) -> v?.let { KeyValue(label, "%.1f%%".format(Locale.US, it)) } }
                report.pledge?.let { p ->
                    val pledged = p.pledgedPercent ?: 0.0
                    KeyValue("Promoters' shares pledged", "%.1f%%".format(Locale.US, pledged), valueColor = if (pledged >= 25) QuoteDown else if (pledged > 0) CatPolicy else QuoteUp)
                }
            }
        }
    }
    report?.fundamentals?.let { holdingHistoryItems(it) }
    item(key = "insiders-title") { SectionTitle("Insider trades, 90 days", count = report?.insiderTrades?.size) }
    if (report == null || !report.strengthComplete) {
        item(key = "insiders-wait") { Note("Reading the filings…") }
    } else {
        if (report.insiderTrades.isEmpty()) item(key = "insiders-none") { Note("NSE listed none, or did not answer.") }
        // No keys: one filing can list the same person and share count twice.
        items(report.insiderTrades) { TradeCard(it, {}, onOpenLink) }
        if (report.sast.isNotEmpty()) {
            item(key = "sast-title") { SectionTitle("Big holders, 30 days", count = report.sast.size) }
            items(report.sast) { SastCard(it, {}, onOpenLink) }
        }
    }
    item(key = "payouts") { Payouts(symbol, extras) }
}

@Composable
private fun Payouts(symbol: String, extras: MarketExtrasRepository) {
    val today = LocalDate.now()
    val read by produceState<Result<ShareEvents?>?>(null, symbol) { value = Result.success(extras.shareEvents(symbol, today.minusYears(5))) }
    val events = read?.getOrNull()
    val rows = events?.let { e ->
        e.payouts.map {
            it.exDate to (if (it.partial) "at least " else "") + "₹%s a share".format(Locale.US, "%.2f".format(Locale.US, it.perShare).trimEnd('0').trimEnd('.'))
        } +
            // A date with a priced dividend says what it lacks through that one's "at least".
            e.unpriced.filter { day -> e.payouts.none { it.exDate == day } }.map { it to "dividend, amount not stated" } +
            e.factors.map { (day, factor) -> day to "split or bonus: 1 share became %s".format(Locale.US, "%.2f".format(Locale.US, factor).trimEnd('0').trimEnd('.')) }
    }.orEmpty().sortedByDescending { it.first }
    Column {
        SectionTitle("Dividends, splits and bonuses", count = rows.size.takeIf { it > 0 })
        when {
            read == null -> Note("Asking NSE…")
            events == null -> Note("NSE did not answer.")
            rows.isEmpty() -> Note("None in five years.")
            else -> NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                rows.forEach { (day, what) -> KeyValue(DAY.format(day) + if (day.isAfter(today)) " (ahead)" else "", what) }
            }
        }
    }
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp))
