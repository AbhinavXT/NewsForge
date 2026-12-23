package com.abhinavxt.newsforge.ui.compare

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CompareSeries
import com.abhinavxt.newsforge.core.quote.MultiComparison
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Dot
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.CatDeal
import com.abhinavxt.newsforge.ui.theme.CatGlobal
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.CatViews
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

enum class CompareRange(val label: String, val sessions: Int) {
    M1("1M", 21), M3("3M", 63), M6("6M", 126), Y1("1Y", 250),
}

data class CompareUiState(
    val symbols: List<String>,
    val range: CompareRange = CompareRange.M3,
    val loading: Boolean = true,
    /** Every symbol's daily bars, as held; the range is cut at draw time. */
    val bars: Map<String, List<Candle>> = emptyMap(),
    val failed: Set<String> = emptySet(),
) {
    val series: List<CompareSeries>
        get() = MultiComparison.rebase(symbols.mapNotNull { s -> bars[s]?.let { s to it } }, range.sessions)
            // Colour by place in the reader's list, not among those that loaded.
            .map { it.copy(order = symbols.indexOf(it.symbol)) }
}

class CompareViewModel(
    initial: List<String>,
    private val candles: CandleRepository,
    private val market: MarketDataRepository,
) : ViewModel() {

    private val state = MutableStateFlow(CompareUiState(symbols = initial.ifEmpty { listOf(BENCHMARK) }.take(MAX)))
    val uiState: StateFlow<CompareUiState> = state.asStateFlow()

    init {
        state.value.symbols.forEach(::load)
    }

    fun add(symbol: String) {
        val clean = symbol.trim().uppercase(Locale.US)
        if (clean.isEmpty() || clean in state.value.symbols || state.value.symbols.size >= MAX) return
        state.update { it.copy(symbols = it.symbols + clean, failed = it.failed - clean) }
        load(clean)
    }

    fun remove(symbol: String) = state.update { it.copy(symbols = it.symbols - symbol) }

    fun setRange(range: CompareRange) = state.update { it.copy(range = range) }

    private fun load(symbol: String) {
        viewModelScope.launch {
            state.update { it.copy(loading = true) }
            val bars = try {
                candles.dailyBars(symbol, CompareRange.Y1.sessions).ifEmpty {
                    market.history(symbol, CompareRange.Y1.sessions).orEmpty()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            state.update {
                it.copy(
                    loading = false,
                    bars = if (!bars.isNullOrEmpty()) it.bars + (symbol to bars) else it.bars,
                    failed = if (bars.isNullOrEmpty()) it.failed + symbol else it.failed - symbol,
                )
            }
        }
    }

    companion object {
        const val MAX = 5
        /**
         * The Nifty, through the ETF that tracks it: NSE's history call serves equities,
         * and an index fund's closes are the index's to within its tracking error.
         */
        const val BENCHMARK = "NIFTYBEES"

        fun factory(symbols: List<String>, candles: CandleRepository, market: MarketDataRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { CompareViewModel(symbols, candles, market) } }
    }
}

/** Up to five stocks, rebased to 100 at the start of the range, on one chart. */
@Composable
fun CompareScreen(
    state: CompareUiState,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    onSetRange: (CompareRange) -> Unit,
    onOpenSymbol: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val series = state.series
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                ScreenHeader(title = "Compare", subtitle = "Rebased to 100 at the start of the range", onBack = onBack)
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "ranges") {
                ChipStrip {
                    for (r in CompareRange.entries) NfChip(r.label, selected = state.range == r, onClick = { onSetRange(r) })
                }
            }
            item(key = "chart") {
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp), contentPadding = PaddingValues(12.dp)) {
                    if (series.isEmpty()) {
                        Text("Add a stock below to start.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
                    } else {
                        CompareChart(series)
                    }
                }
            }
            item(key = "add") {
                if (state.symbols.size < CompareViewModel.MAX) {
                    Row(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it.uppercase(Locale.US).filter { c -> c.isLetterOrDigit() || c == '&' || c == '-' || c == ' ' } },
                            singleLine = true,
                            label = { Text("Add an NSE symbol") },
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { onAdd(text); text = "" }),
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onAdd(text); text = "" }) { Text("Add") }
                    }
                }
            }
            item(key = "table-title") { SectionTitle("Over ${state.range.label}", count = series.size) }
            items(series.sortedByDescending { it.changePercent }, key = { it.symbol }) { s ->
                val colour = colourFor(s.order)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Dot(colour, size = 10.dp)
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        TextButton(onClick = { onOpenSymbol(s.symbol) }) {
                            Text(s.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            "Worst fall %.1f%% · daily swing %.1f%%".format(Locale.US, s.maxDrawdownPercent, s.volatilityPercent),
                            style = MaterialTheme.typography.labelSmall,
                            color = Chalk500,
                        )
                    }
                    Text(
                        "%+.1f%%".format(Locale.US, s.changePercent),
                        style = NumStyle,
                        color = if (s.changePercent >= 0) QuoteUp else QuoteDown,
                    )
                    TextButton(onClick = { onRemove(s.symbol) }) { Text("✕") }
                }
            }
            if (state.failed.isNotEmpty()) {
                item(key = "failed") {
                    Text(
                        "No history for " + state.failed.joinToString(", ") + ". Check the symbol, or try again once the exchange answers.",
                        style = MaterialTheme.typography.labelSmall,
                        color = QuoteDown,
                        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CompareChart(series: List<CompareSeries>) {
    val all = series.flatMap { it.points }
    val min = minOf(all.minOrNull() ?: 100.0, 100.0)
    val max = maxOf(all.maxOrNull() ?: 100.0, 100.0)
    val range = (max - min).takeIf { it > 0 } ?: 1.0
    val axis = Chalk500
    val colours = series.map { colourFor(it.order) }
    Column {
        Canvas(Modifier.fillMaxWidth().height(220.dp)) {
            fun y(v: Double) = ((max - v) / range * size.height).toFloat()
            drawLine(axis.copy(alpha = 0.6f), Offset(0f, y(100.0)), Offset(size.width, y(100.0)), strokeWidth = 1f)
            series.forEachIndexed { k, s ->
                if (s.points.size < 2) return@forEachIndexed
                val step = size.width / (s.points.size - 1)
                val path = Path().apply {
                    s.points.forEachIndexed { i, v -> if (i == 0) moveTo(0f, y(v)) else lineTo(i * step, y(v)) }
                }
                drawPath(path, colours[k], style = Stroke(width = 3f))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text("High %.0f".format(Locale.US, max), style = NumStyle, color = Chalk500, modifier = Modifier.weight(1f))
            Text("Low %.0f".format(Locale.US, min), style = NumStyle, color = Chalk500)
        }
    }
}

private fun colourFor(index: Int): Color = when (index) {
    0 -> Accent
    1 -> CatPolicy
    2 -> CatDeal
    3 -> CatGlobal
    else -> CatViews
}
