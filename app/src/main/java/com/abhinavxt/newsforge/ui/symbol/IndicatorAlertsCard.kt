package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.IndicatorAlertRepository
import com.abhinavxt.newsforge.ui.components.GroupDivider
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.EyebrowStyle
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.util.RelativeTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class IndicatorAlertRow(val alert: IndicatorAlert, val holdsNow: Boolean?)

data class IndicatorAlertsState(
    val rows: List<IndicatorAlertRow> = emptyList(),
    /** "RSI 54.1 · MACD above signal …" for the bars now, shown above the list. */
    val context: String = "",
)

/** One stock's indicator alerts, with whether each formula holds on today's bars. */
class IndicatorAlertsViewModel(
    private val repo: IndicatorAlertRepository,
    private val candles: CandleRepository,
    private val symbol: String,
    quote: Flow<DeskPayload?> = flowOf(null),
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val bars = MutableStateFlow<List<Candle>>(emptyList())

    init {
        viewModelScope.launch { bars.value = runCatching { candles.dailyBars(symbol, 300) }.getOrDefault(emptyList()) }
    }

    private val live: StateFlow<List<Candle>> = combine(bars, quote) { b, q -> IndicatorAlerts.withLive(b, q, clock()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val state: StateFlow<IndicatorAlertsState> = combine(repo.alertsFor(symbol), live) { alerts, series ->
        IndicatorAlertsState(
            rows = alerts.map { IndicatorAlertRow(it, IndicatorAlerts.holds(it.formula, series)) },
            context = IndicatorAlerts.context(series),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), IndicatorAlertsState())

    /** Adds an alert; its first state is today's, so it rings on the next change, not now. */
    fun add(label: String, formula: String, repeat: Boolean) {
        val parsed = Formula.parse(formula) as? Formula.Parsed.Ok ?: return
        val canonical = Formula.format(parsed.query)
        repo.add(
            IndicatorAlert(
                id = "ind-${clock()}",
                symbol = symbol,
                label = label.trim().ifBlank { canonical }.take(60),
                formula = canonical,
                repeat = repeat,
                lastHeld = IndicatorAlerts.holds(canonical, live.value) ?: false,
            ),
        )
    }

    fun remove(id: String) = repo.remove(id)
    fun rearm(id: String) = repo.rearm(id)
    fun setRepeat(id: String, repeat: Boolean) = repo.setRepeat(id, repeat)

    companion object {
        fun factory(
            repo: IndicatorAlertRepository,
            candles: CandleRepository,
            symbol: String,
            quote: Flow<DeskPayload?>,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { IndicatorAlertsViewModel(repo, candles, symbol, quote) }
        }
    }
}

@Composable
fun IndicatorAlertsCard(
    state: IndicatorAlertsState,
    nowMillis: Long,
    onAdd: (label: String, formula: String, repeat: Boolean) -> Unit,
    onRemove: (String) -> Unit,
    onRearm: (String) -> Unit,
    onSetRepeat: (String, Boolean) -> Unit,
) {
    var adding by rememberSaveable { mutableStateOf(false) }
    NfCard(
        modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("INDICATOR ALERTS", style = EyebrowStyle, color = Chalk500, modifier = Modifier.weight(1f))
            TextButton(onClick = { adding = true }) { Text("Add") }
        }
        if (state.context.isNotEmpty()) {
            Text(
                "Now: ${state.context}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
        if (state.rows.isEmpty()) {
            Text(
                "Get a notification when RSI, MACD, a moving average, volume or any formula you write crosses — " +
                    "checked against the live price through the session.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        state.rows.forEachIndexed { index, row ->
            val a = row.alert
            if (index > 0) GroupDivider()
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(a.label, style = MaterialTheme.typography.bodyMedium)
                    Text(a.formula, style = NumStyle, color = Chalk500)
                    val status = buildString {
                        append(if (a.armed) "Armed" else "Fired, waiting to be re-armed")
                        a.lastFiredMillis?.let { append(" · last fired ").append(RelativeTime.ago(it, nowMillis)) }
                        when (row.holdsNow) {
                            true -> append(" · true now")
                            false -> append(" · false now")
                            null -> append(" · not enough history yet")
                        }
                    }
                    Text(
                        status,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (a.armed) MaterialTheme.colorScheme.primary else Chalk500,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Repeat", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                        Switch(
                            checked = a.repeat,
                            onCheckedChange = { onSetRepeat(a.id, it) },
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
                if (!a.armed) TextButton(onClick = { onRearm(a.id) }) { Text("Re-arm") }
                IconCircleButton(
                    icon = R.drawable.ic_close,
                    contentDescription = "Remove alert",
                    onClick = { onRemove(a.id) },
                    container = Color.Transparent,
                    tint = Chalk500,
                    size = 36.dp,
                )
            }
        }
    }
    if (adding) {
        AddIndicatorAlertDialog(
            onDismiss = { adding = false },
            onAdd = { label, formula, repeat ->
                adding = false
                onAdd(label, formula, repeat)
            },
        )
    }
}

@Composable
private fun AddIndicatorAlertDialog(onDismiss: () -> Unit, onAdd: (String, String, Boolean) -> Unit) {
    var label by rememberSaveable { mutableStateOf("") }
    var formula by rememberSaveable { mutableStateOf("") }
    var repeat by rememberSaveable { mutableStateOf(true) }
    val parsed = remember(formula) { if (formula.isBlank()) null else Formula.parse(formula) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New indicator alert") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((name, text) in IndicatorAlerts.PRESETS) {
                        NfChip(name, selected = formula == text, onClick = {
                            formula = text
                            label = name
                        })
                    }
                }
                OutlinedTextField(
                    value = formula,
                    onValueChange = { formula = it.take(300) },
                    label = { Text("Or write a formula") },
                    placeholder = { Text("rsi(14) crosses above 50 and volratio(20) > 1.5") },
                    isError = parsed is Formula.Parsed.Error,
                    supportingText = {
                        Text(
                            when (parsed) {
                                is Formula.Parsed.Error -> parsed.message
                                is Formula.Parsed.Ok -> if (parsed.query.facts.isEmpty()) "Rings when this turns true" else "Company facts work in scans, not in price alerts"
                                null -> "Same language as Scans: rsi, macd, signal, sma, ema, volratio, high, low, bbupper…"
                            },
                        )
                    },
                    textStyle = NumStyle,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(60) },
                    label = { Text("Name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Repeat", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (repeat) "Rings each time it turns true again" else "Rings once, then waits to be re-armed",
                            style = MaterialTheme.typography.labelSmall,
                            color = Chalk500,
                        )
                    }
                    Switch(checked = repeat, onCheckedChange = { repeat = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(label, formula, repeat) }, enabled = parsed is Formula.Parsed.Ok && parsed.query.facts.isEmpty()) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
