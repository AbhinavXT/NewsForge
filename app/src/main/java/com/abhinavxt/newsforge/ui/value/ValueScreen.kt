package com.abhinavxt.newsforge.ui.value

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.market.DeliverySpike
import com.abhinavxt.newsforge.core.market.RelativeStrength
import com.abhinavxt.newsforge.core.research.Valuations
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One stock's price against its worth and against the Nifty. */
private data class ValueRow(val symbol: String, val rank: Double?, val lead: Double?, val margin: Double?, val rising: Boolean, val asked: Boolean) {
    val fits: Boolean get() = (margin ?: -1.0) >= 0 && rising && (lead ?: 0.0) > 0
}

private data class ValueState(val busy: String? = null, val rows: List<ValueRow> = emptyList(), val error: String? = null)

/** Stocks that are cheap for what they earn, rising, and beating the Nifty: value without catching a falling knife. */
@Composable
fun ValueScreen(app: AppContainer, onOpenSymbol: (String) -> Unit, onBack: () -> Unit) {
    var universe by rememberSaveable { mutableStateOf(ScanUniverse.NIFTY_50) }
    var all by rememberSaveable { mutableStateOf(false) }
    val state by produceState(ValueState("Finding the stocks…"), universe) {
        value = ValueState("Finding the stocks…")
        try {
            val series = app.backtestRepository.series(universe) { done, total -> value = value.copy(busy = "Reading prices: $done of $total") }
            val nifty = app.factsRepository.nifty()
            val leads = series.mapNotNull { (s, b) -> RelativeStrength.of(b, nifty)?.let { s to it.blend } }.toMap()
            val ranks = RelativeStrength.rank(leads)
            val rows = series.mapValues { (s, bars) ->
                val closes = bars.takeLast(200).map { it.close }
                ValueRow(s, ranks[s], leads[s], null, closes.size >= 100 && closes.last() > closes.average(), asked = false)
            }.toMutableMap()
            fun show(busy: String?) { value = ValueState(busy, rows.values.sortedByDescending { it.rank ?: -1.0 }) }
            // The strongest first, so the names that can still make the list are priced first.
            rows.values.sortedByDescending { it.rank ?: -1.0 }.forEachIndexed { i, row ->
                show("Reading accounts: $i of ${rows.size}")
                val f = try { app.researchRepository.fundamentals(row.symbol) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                rows[row.symbol] = row.copy(margin = f?.let(Valuations::of)?.marginPercent, asked = true)
            }
            show(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            value = ValueState(error = e.message ?: "Could not build the list.")
        }
    }
    val shown = if (all) state.rows else state.rows.filter { it.fits }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader("Cheap and rising", subtitle = "Below fair value, above its 200-day average, beating the Nifty", onBack = onBack) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item("universe") { ChipStrip { ScanUniverse.entries.forEach { NfChip(it.label, it == universe, { universe = it }) } } }
            item("filter") {
                ChipStrip {
                    NfChip("Fits all three", !all, { all = false }, count = state.rows.count { it.fits })
                    NfChip("Everything, by strength", all, { all = true }, count = state.rows.size)
                }
            }
            state.busy?.let { text ->
                item("busy") {
                    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
                        Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500)
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    }
                }
            }
            (state.error ?: "Nothing fits all three right now.".takeIf { state.busy == null && shown.isEmpty() })?.let { text -> item("empty") { Text(text, color = Chalk500, modifier = Modifier.padding(ScreenGutter)) } }
            items(shown, key = { it.symbol }) { r ->
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = { onOpenSymbol(r.symbol) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(r.symbol, style = NumStyle, fontWeight = FontWeight.Bold)
                            Text(
                                listOfNotNull(
                                    r.margin?.let { if (it >= 0) "%.0f%% below fair value".format(Locale.US, it) else "above fair value" } ?: if (r.asked) "no fair value" else null,
                                    r.lead?.let { "%+.0f points against the Nifty".format(Locale.US, it) },
                                    if (r.rising) null else "below its average",
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall, color = Chalk500,
                            )
                        }
                        r.rank?.let { Pill("Strength %.0f".format(Locale.US, it), if (it >= 70) QuoteUp else Chalk500, monospace = true) }
                    }
                }
            }
            item("note") {
                Text("Strength ranks each stock against the others in this list: 99 is the strongest. Fair value is a sum on past accounts and fits banks and loss-makers badly.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(ScreenGutter))
            }
        }
    }
}

/** Shares whose buyers took home far more than usual on the last session. */
@Composable
fun DeliveryScreen(app: AppContainer, onOpenSymbol: (String) -> Unit, onBack: () -> Unit) {
    val found by produceState<Pair<LocalDate?, List<DeliverySpike>>?>(null) {
        value = try { app.deliveryRepository.spikes() } catch (e: CancellationException) { throw e } catch (_: Exception) { null to emptyList() }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader("Delivery spikes", subtitle = found?.first?.format(DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH)) ?: "Shares taken home, not day-traded", onBack = onBack) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            val rows = found?.second
            when {
                rows == null -> item("busy") { Column(Modifier.padding(ScreenGutter)) { Text("Reading a month of NSE's daily files. The first time takes a little while.", style = MaterialTheme.typography.bodySmall, color = Chalk500); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp)) } }
                rows.isEmpty() -> item("empty") { Text(if (found?.first == null) "NSE's daily files could not be read. Try again later." else "Nothing stood out on the last session.", color = Chalk500, modifier = Modifier.padding(ScreenGutter)) }
                else -> items(rows, key = { it.symbol }) { s ->
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = { onOpenSymbol(s.symbol) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.symbol, style = NumStyle, fontWeight = FontWeight.Bold)
                                Text("%.1f times usual · %.0f%% delivered, usually %.0f%%".format(Locale.US, s.times, s.latest.percent, s.usualPercent), style = MaterialTheme.typography.labelSmall, color = Chalk500)
                                Text(s.read, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
                            }
                            Delta((s.latest.close / s.latest.previousClose - 1) * 100)
                        }
                    }
                }
            }
        }
    }
}
