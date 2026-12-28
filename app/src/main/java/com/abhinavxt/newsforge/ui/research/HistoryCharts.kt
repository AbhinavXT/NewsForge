package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Periods
import com.abhinavxt.newsforge.core.research.RatioSeries
import com.abhinavxt.newsforge.core.research.ValueHistory
import com.abhinavxt.newsforge.core.research.ValueRatios
import com.abhinavxt.newsforge.data.LongBars
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Chalk500
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class History(val label: String) { SALES("Sales and margin"), BOOK("Price to book"), CAP("Market cap to sales"), DELIVERY("Delivery %") }

private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)
private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** The company's figures over time. [history] is the long history the tab has already asked for; null while it is read. */
@Composable
internal fun HistoryCharts(symbol: String, f: Fundamentals, history: LongBars?, app: AppContainer) {
    var chosen by rememberSaveable { mutableStateOf(History.SALES) }
    SectionTitle("Over the years", Modifier.semantics(mergeDescendants = true) { heading() })
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            History.entries.forEach { Chip(it.label, chosen == it) { chosen = it } }
        }
        when (chosen) {
            History.SALES -> SalesAndMargin(f)
            History.DELIVERY -> Delivery(symbol, app)
            History.BOOK, History.CAP -> Ratio(symbol, f, history, chosen == History.BOOK, app)
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) =
    FilterChip(selected, onClick, { Text(label) }, Modifier.heightIn(min = 48.dp))

@Composable
private fun Small(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(vertical = 4.dp))

/** A chart under what it shows in words, read out as one stop. */
@Composable
private fun Spoken(summary: String, chart: @Composable () -> Unit) = Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
    Text(summary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 6.dp))
    chart()
}

@Composable
private fun SalesAndMargin(f: Fundamentals) {
    var quarterly by rememberSaveable { mutableStateOf(false) }
    val points = remember(f, quarterly) { ValueHistory.sales(f, quarterly).asReversed() }
    val quarterNoun = remember(f) { Periods.noun(f.quarters) }
    val noun = if (quarterly) quarterNoun else "year"
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("By year", !quarterly) { quarterly = false }
        Chip(if (quarterNoun == "half year") "By half year" else "By quarter", quarterly) { quarterly = true }
    }
    if (points.isEmpty()) return Small("Not on the saved page.")
    val margin = if (f.isLender) "Net margin" else "Operating margin"
    val top = points.maxOf { it.sales ?: 0.0 }
    Small("₹ crore and per cent, newest first, $noun by $noun, from the saved Screener.in page. The bar is the size of the sales.")
    points.forEach { p ->
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) {}) {
            Text(p.period + (p.months?.let { " ($it months)" } ?: ""), style = MaterialTheme.typography.titleSmall)
            Text(
                (if (f.isLender) "Revenue " else "Sales ") + (p.sales?.let { "₹%,.0f crore".format(Locale.US, it) } ?: "not known") +
                    ". $margin " + (p.marginPercent?.let { "%.1f%%".format(Locale.US, it) } ?: "not known") + ".",
                style = MaterialTheme.typography.bodyMedium,
            )
            val share = p.sales?.takeIf { top > 0 && it > 0 }?.let { (it / top).toFloat() }
            if (share != null) Box(Modifier.fillMaxWidth(share).height(6.dp).background(MaterialTheme.colorScheme.primary))
        }
    }
}

@Composable
private fun Ratio(symbol: String, f: Fundamentals, history: LongBars?, book: Boolean, app: AppContainer) {
    if (!book && f.isLender) return Small("Not worked out for a bank or other lender: its sales are interest.")
    val today = remember { LocalDate.now() }
    val from = remember(today) { today.minusYears(5) }
    // The same request as the list of dividends, splits and bonuses, so its answer is shared.
    val events by produceState<Result<ShareEvents?>?>(null, symbol) {
        value = try {
            Result.success(app.marketExtrasRepository.shareEvents(symbol, from))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.success(null)
        }
    }
    val asked = events
    if (history == null) return Small("Reading the price history…")
    if (asked == null) return Small("Asking NSE for bonuses…")
    val ratios: ValueRatios = remember(f, history, asked) { ValueHistory.ratios(f, history.bars, asked.getOrNull(), from, today, history.source) }
    RatioChart(if (book) "Price to book" else "Market cap to sales", if (book) ratios.priceToBook else ratios.capToSales)
    ratios.note?.let { Small(it) }
}

@Composable
private fun RatioChart(name: String, series: RatioSeries) {
    val known = series.points.filter { it.value != null }
    if (known.isEmpty()) return Small("Not known. ${series.notKnown.orEmpty()}")
    fun x(v: Double) = "%.2f".format(Locale.US, v)
    val latest = known.last()
    val sorted = known.map { it.value!! }.sorted()
    val middle = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
    val low = known.minBy { it.value!! }
    val high = known.maxBy { it.value!! }
    val summary = "$name was ${x(latest.value!!)} on ${DAY.format(latest.day)}, on the accounts of ${latest.accounts}. " +
        "Over ${known.size} month ends from ${MONTH.format(known.first().day)} to ${MONTH.format(latest.day)}: " +
        "lowest ${x(sorted.first())} in ${MONTH.format(low.day)}, highest ${x(sorted.last())} in ${MONTH.format(high.day)}, middle ${x(middle)}."
    val line = MaterialTheme.colorScheme.primary
    val top = sorted.last()
    val bottom = sorted.first()
    Spoken(summary) {
        if (series.points.size > 1 && top > bottom) Canvas(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(96.dp)) {
            fun at(i: Int, v: Double) = Offset(size.width * i / (series.points.size - 1), ((top - v) / (top - bottom) * size.height).toFloat())
            drawLine(Chalk500, Offset(0f, at(0, middle).y), Offset(size.width, at(0, middle).y), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)))
            series.points.forEachIndexed { i, p ->
                val v = p.value ?: return@forEachIndexed
                drawCircle(line, 1.5.dp.toPx(), at(i, v))
                series.points.getOrNull(i + 1)?.value?.let { drawLine(line, at(i, v), at(i + 1, it), 2.dp.toPx()) }
            }
        }
    }
    Small("Dashed line: the middle figure. Each month uses the accounts of the last year out by then, taken as ${ValueHistory.DAYS_TO_PUBLISH} days after it ends, and today's count of shares allowing for bonuses.")
}

@Composable
private fun Delivery(symbol: String, app: AppContainer) {
    val written by app.deliveryRepository.written.collectAsStateWithLifecycle()
    // Only what is already on the phone; a failure to read it is the same as holding none.
    val days by produceState<List<DeliveryDay>?>(null, symbol, written) {
        value = try {
            app.deliveryRepository.held().days.values.mapNotNull { it[symbol.trim().uppercase()] }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
    val held = days ?: return Small("Reading…")
    if (held.isEmpty()) return Small("Not known: no session's delivery figures are held for this stock.")
    val average = ValueHistory.averageDelivery(held) ?: return
    val last = held.last()
    val count = "${held.size} session${if (held.size == 1) "" else "s"} held"
    val summary = "$count, ${DAY.format(held.first().day)} to ${DAY.format(last.day)}. " +
        "On average %.1f%% of the shares traded were taken home; %.1f%% on ${DAY.format(last.day)}; ".format(Locale.US, average, last.percent) +
        "lowest %.1f%%, highest %.1f%%.".format(Locale.US, held.minOf { it.percent }, held.maxOf { it.percent })
    val bar = MaterialTheme.colorScheme.primary
    val mean = MaterialTheme.colorScheme.onSurface
    Spoken(summary) {
        Canvas(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(96.dp)) {
        // From 0 to 100, so a bar's height is the share itself.
        val slot = size.width / held.size
        held.forEachIndexed { i, d ->
            val tall = (d.percent / 100).toFloat().coerceIn(0f, 1f) * size.height
            drawRect(bar, Offset(slot * i + slot * 0.15f, size.height - tall), Size(slot * 0.7f, tall))
        }
        val y = size.height - (average / 100).toFloat() * size.height
        drawLine(mean, Offset(0f, y), Offset(size.width, y), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)))
        }
    }
    Small("Full height is 100%. Dashed line: the average.")
}
