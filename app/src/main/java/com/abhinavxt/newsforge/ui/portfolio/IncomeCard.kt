package com.abhinavxt.newsforge.ui.portfolio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.portfolio.HoldingIncome
import com.abhinavxt.newsforge.data.PortfolioIncome
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)

private fun day(d: LocalDate) = DAY.format(d)
private fun money(v: Double) = "₹" + String.format(Locale.US, "%,.0f", v)
private fun perShare(v: Double) = "₹" + String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
private fun percent(v: Double) = String.format(Locale.US, "%.1f%%", v * 100)
private fun atLeast(floor: Boolean) = if (floor) "at least " else ""

/** Dividends on what is held: what was received, what a year may bring and what is announced. */
@Composable
fun IncomeCard(i: PortfolioIncome, value: Double, fromTradebook: Boolean, onOpenSymbol: (String) -> Unit) {
    val s = i.summary
    // A holding with no figure, or only part of one, makes the total a floor.
    val floor = s.partial.isNotEmpty() || s.notKnown.isNotEmpty()
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        StatStrip(
            listOfNotNull(
                if (fromTradebook) Stat("This year", money(s.receivedThisFy ?: 0.0), caption = "${atLeast(i.receivedFloor)}received, FY") else null,
                Stat(
                    "Next 12 months",
                    s.expected12m?.let(::money) ?: "Not known",
                    // The cell has room for one of the two.
                    caption = s.expected12m?.let { e ->
                        if (floor) "at least" else if (value > 0) percent(e / value) + " of value" else "expected"
                    },
                ),
                Stat(
                    "Yield on cost",
                    s.yieldOnCost?.let(::percent) ?: "Not known",
                    caption = s.yieldOnCost?.let {
                        val left = if (s.yieldLeftOut > 0) "${s.yieldLeftOut} left out" else null
                        listOfNotNull("at least".takeIf { s.yieldFloor }, left).joinToString(" · ").ifEmpty { null }
                    },
                ),
            ),
        )
        if (fromTradebook && i.received.isNotEmpty()) {
            StatStrip(
                listOfNotNull(
                    Stat("Received", money(i.received.sumOf { it.rupees }), caption = "${atLeast(i.receivedFloor)}so far"),
                    i.xirr?.let { Stat("With XIRR", String.format(Locale.US, "%+.1f%%", it * 100), color = if (it >= 0) QuoteUp else QuoteDown) },
                ),
                Modifier.padding(top = 6.dp),
            )
        }
        if (i.collecting) {
            Small("Dividend history is still being collected, so some figures are missing or only partial.")
        }
        // Rows with neither a figure nor a date have nothing to say beyond "not known".
        for (row in s.rows.filter { it.trailingPerShare != null || it.next != null || it.nextUnpriced != null }) {
            HorizontalDivider(color = Hairline, modifier = Modifier.padding(top = 8.dp))
            Holding(row, i, onOpenSymbol)
        }
        if (s.notKnown.isNotEmpty()) Small("Income not known: ${s.notKnown.joinToString()}.")
        if (i.received.isNotEmpty()) {
            Small("Latest received")
            for (d in i.received.take(5)) Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                Text(
                    "${d.payout.symbol} · ${atLeast(d.payout.partial)}${perShare(d.payout.perShare)} a share · ${day(d.payout.exDate)}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                Text(money(d.rupees), style = NumStyle)
            }
        }
        Small(
            "Before tax, dated by ex-date. The next 12 months assume each company repeats last year's payouts." +
                (if (i.xirr != null) " The Nifty figure above has no dividends in it, so compare it with the plain XIRR." else ""),
        )
    }
}

@Composable
private fun Holding(row: HoldingIncome, i: PortfolioIncome, onOpenSymbol: (String) -> Unit) {
    val s = i.summary
    Column(Modifier.fillMaxWidth()
            .clickable(onClickLabel = "Open ${row.symbol}", role = Role.Button) { onOpenSymbol(row.symbol) }
            .padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(row.symbol, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(row.expected12m?.let { "${atLeast(row.floor)}${money(it)} a year" } ?: "Income not known", style = NumStyle)
        }
        val announced = s.announced.filter { it.payout.symbol == row.symbol }
        val unpriced = s.announcedUnpriced.filter { it.first == row.symbol }
        val next = row.next
        val unstated = row.nextUnpriced
        val lines = buildList {
            if (unstated != null) add("Next: ex ${day(unstated)} · amount not stated")
            if (next != null) {
                val rupees = announced.firstOrNull { it.payout == next }?.rupees
                val after = when {
                    row.nextFactor == null -> ""
                    row.nextAfterBonus -> " after the bonus"
                    else -> " after the split"
                }
                add(
                    "${if (unstated == null) "Next: " else "Then: "}ex ${day(next.exDate)} · ${atLeast(next.partial)}${perShare(next.perShare)} a share" +
                        (next.recordDate?.let { " (record ${day(it)})" }.orEmpty()) +
                        (rupees?.let { " · ${atLeast(next.partial)}${money(it)}$after" }.orEmpty()),
                )
            }
            val more = announced.size + unpriced.size - size
            if (more > 0) add("$more more announced")
            if (size == 0) add("No ex-date announced")
        }
        lines.forEach { Small(it, top = 2) }
        val yields = listOfNotNull(
            row.yieldOnCost?.let { "${atLeast(row.floor)}${percent(it)} on cost" },
            row.yieldOnPrice?.let { "${atLeast(row.floor)}${percent(it)} at today's price" },
        )
        if (yields.isNotEmpty()) Small("Yield " + yields.joinToString(" · "), top = 2)
        if (row.demergedLastYear) Small("After the demerger, last year's payouts may not repeat.", top = 2)
    }
}

@Composable
private fun Small(text: String, top: Int = 8) =
    Text(text, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = top.dp))
