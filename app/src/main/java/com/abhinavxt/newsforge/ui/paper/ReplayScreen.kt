package com.abhinavxt.newsforge.ui.paper

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.Replay
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.chart.PriceChart
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.PrimaryButton
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

/** Holds the deal across a rotation; a replay left behind is not worth keeping longer. */
class ReplayViewModel : ViewModel() {
    var replay by mutableStateOf<Replay?>(null)
    var hidden by mutableStateOf(true)
    var status by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)

    /** [typed] blank picks a stock at random and hides which, so memory of the chart is no help. */
    fun deal(app: AppContainer, typed: String) {
        if (loading) return
        loading = true
        status = null
        viewModelScope.launch {
            try {
                val names = typed.trim().uppercase().takeIf { it.isNotEmpty() }?.let(::listOf)
                    ?: app.marketDataRepository.members("NIFTY 50").filterNot { it.startsWith("NIFTY") }.shuffled().take(3)
                val next = names.firstNotNullOfOrNull { s -> Replay.deal(s, app.candleRepository.deepDailyBars(s)) { Random.nextInt(it) } }
                if (next == null) status = if (typed.isBlank()) "Could not get price history. Check the connection." else "Not enough price history for ${names.first()}." else {
                    replay = next
                    hidden = typed.isBlank()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Could not get price history. Check the connection."
            } finally {
                loading = false
            }
        }
    }
}

private const val CHART_BARS = 70
private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
private fun day(bar: Candle) = LocalDate.ofEpochDay(ScanDigest.dayOf(bar.openTimeMillis)).format(DAY)

/** Three months of some stock's past, one day at a time: practice without waiting for the market. */
@Composable
fun ReplayScreen(app: AppContainer, onBack: () -> Unit, model: ReplayViewModel = viewModel()) {
    var typed by rememberSaveable { mutableStateOf("") }
    var stop by rememberSaveable { mutableStateOf<Int?>(5) }
    val r = model.replay
    val reveal = r != null && (!model.hidden || r.done)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = if (reveal) r!!.symbol else if (r != null) "Mystery stock" else "Replay",
                subtitle = if (r == null) "Trade the past, one day at a time" else "Day ${r.at - r.start} of ${Replay.LENGTH}" + if (reveal) " · ${day(r.bars[r.at])}" else "",
                onBack = onBack,
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (model.loading) item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp)) }
            model.status?.let { s -> item(key = "status") { Text(s, color = QuoteDown, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) } }
            if (r != null) {
                item(key = "chart") {
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                        val view = remember(r.symbol, r.start, r.at) { r.shown.takeLast(CHART_BARS) }
                        PriceChart(view, storyTimes = emptyList(), height = 260.dp)
                    }
                }
                item(key = "stats") {
                    val s = remember(r) { r.stats() }
                    val p = r.position
                    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                        StatStrip(
                            listOf(
                                Stat("You", String.format(Locale.US, "%+.1f%%", s.returnPercent), color = if (s.returnPercent >= 0) QuoteUp else QuoteDown),
                                Stat("Just holding", String.format(Locale.US, "%+.1f%%", r.holdPercent), color = if (r.holdPercent >= 0) QuoteUp else QuoteDown),
                                Stat("Trades", "${r.trades.size}", "costs ${PaperBook.compact(s.charges)}"),
                            ),
                        )
                        Text(
                            when {
                                r.done -> "Finished: ${day(r.bars[r.start])} to ${day(r.bars[r.at])}. " +
                                    if (s.returnPercent > r.holdPercent) "You beat buying and holding." else "Buying and holding did better."
                                p == null -> "No position. Orders go in after the close and fill at the next open."
                                p.pending -> "${if (p.long) "Buy" else "Short"} order in for ${p.quantity} shares. Deal the next day to fill it."
                                else -> String.format(Locale.US, "%s %d shares from %,.2f%s · now %s", if (p.long) "Long" else "Short", p.quantity, p.entry, p.stop?.let { String.format(Locale.US, ", stop %,.2f", it) } ?: "", PaperBook.rupees(p.pnlAt(r.last)))
                            },
                            style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(vertical = 6.dp),
                        )
                    }
                }
                if (!r.done) {
                    item(key = "stop") {
                        ChipStrip {
                            listOf(null, 3, 5, 8).forEach { v -> NfChip(v?.let { "Stop $it%" } ?: "No stop", selected = stop == v, onClick = { stop = v }) }
                        }
                    }
                    item(key = "act") {
                        Row(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (r.position == null) {
                                TonalButton("Buy", { model.replay = r.enter(true, stop?.toDouble()) }, Modifier.weight(1f), contentColor = QuoteUp)
                                TonalButton("Short", { model.replay = r.enter(false, stop?.toDouble()) }, Modifier.weight(1f), contentColor = QuoteDown)
                            } else {
                                TonalButton(if (r.position?.pending == true) "Cancel order" else "Close position", { model.replay = r.exit() }, Modifier.weight(1f))
                            }
                        }
                    }
                    item(key = "next") {
                        Row(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrimaryButton("Next day", { model.replay = r.next() }, Modifier.weight(1f))
                            TonalButton("5 days", { model.replay = (1..5).fold(r) { x, _ -> x.next() } }, Modifier.weight(1f))
                        }
                    }
                }
            }
            if (r == null || r.done) {
                item(key = "new") {
                    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton("Deal a mystery stock", { model.deal(app, "") }, Modifier.fillMaxWidth(), enabled = !model.loading)
                        OutlinedTextField(
                            typed, { typed = it.uppercase().trim() }, label = { Text("Or a ticker you choose") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        )
                        TonalButton("Replay it", { model.deal(app, typed) }, Modifier.fillMaxWidth(), enabled = typed.isNotBlank() && !model.loading)
                        Text(
                            "You get 60 trading days from somewhere in the last two years. Name and dates stay hidden on a mystery stock until the end. Same slippage and charges as paper trading; shorts are held as a future would be.",
                            style = MaterialTheme.typography.labelSmall, color = Chalk500,
                        )
                    }
                }
            }
        }
    }
}
