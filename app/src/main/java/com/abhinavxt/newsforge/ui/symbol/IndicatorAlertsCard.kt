package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.ta.Timeframe
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.IndicatorAlertRepository
import com.abhinavxt.newsforge.core.scan.EventLookup
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.indicatorHolds
import com.abhinavxt.newsforge.data.newIndicatorAlert
import com.abhinavxt.newsforge.ui.components.GroupDivider
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.EyebrowStyle
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.util.RelativeTime
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class IndicatorAlertRow(val alert: IndicatorAlert, val holdsNow: Boolean?)

data class IndicatorAlertsState(
    val rows: List<IndicatorAlertRow> = emptyList(),
    /** "RSI 54.1 · MACD above signal …" for the bars now, shown above the list. */
    val context: String = "",
    /** Alerts on the average price since this stock's own recent low and high. */
    val anchored: List<Pair<String, String>> = emptyList(),
)

/** One stock's indicator alerts, with whether each formula holds on today's bars. */
class IndicatorAlertsViewModel(
    private val repo: IndicatorAlertRepository,
    private val candles: CandleRepository,
    private val symbol: String,
    quote: Flow<DeskPayload?> = flowOf(null),
    events: suspend () -> PriceEvents? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    /** The market's ex-dates, so that a bonus does not pass for a fall that already holds. */
    private val listed: Deferred<EventLookup?> = viewModelScope.async { runCatching { events() }.getOrNull()?.let { it::between } }
    private val bars = MutableStateFlow<List<Candle>>(emptyList())

    private val fiveMinute: StateFlow<List<Candle>> =
        candles.series(symbol, CandleInterval.FIVE_MINUTE, candles.keepMillis(CandleInterval.FIVE_MINUTE))
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch { bars.value = runCatching { candles.dailyBars(symbol, 300) }.getOrDefault(emptyList()) }
    }

    private val live: StateFlow<List<Candle>> = combine(bars, quote) { b, q -> IndicatorAlerts.withLive(b, q, clock()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val minute: StateFlow<List<Candle>> = candles.series(symbol, CandleInterval.MINUTE)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val state: StateFlow<IndicatorAlertsState> = combine(
        repo.alertsFor(symbol), live, fiveMinute, minute,
        // The list of ex-dates can be slow, and the rest is shown without it.
        combine(bars, flow { emit(null); emit(listed.await()) }, ::Pair),
    ) { alerts, series, five, one, (daily, known) ->
        IndicatorAlertsState(
            rows = alerts.map { IndicatorAlertRow(it, indicatorHolds(symbol, it.formula, it.frame, series, five, one, clock(), known)) },
            context = IndicatorAlerts.context(series),
            anchored = IndicatorAlerts.anchored(daily),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), IndicatorAlertsState())

    /** Adds an alert; its first state is today's, so it rings on the next change, not now. */
    fun add(label: String, formula: String, repeat: Boolean, frame: Timeframe) {
        // Runs to the end at once when the list of ex-dates has been read, as it nearly always has.
        viewModelScope.launch {
            val alert = newIndicatorAlert(symbol, label, formula, repeat, frame, live.value, fiveMinute.value, minute.value, clock(), listed.await())
                .getOrNull() ?: return@launch
            repo.add(alert)
            val intraday = frame != Timeframe.DAY
            // So the bars start arriving now, not at the next check.
            if (intraday || IndicatorAlerts.needsAgreement(alert.formula)) runCatching { candles.request(symbol, if (intraday) frame.source else CandleInterval.FIVE_MINUTE) }
        }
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
            events: suspend () -> PriceEvents?,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { IndicatorAlertsViewModel(repo, candles, symbol, quote, events) }
        }
    }
}

@Composable
fun IndicatorAlertsCard(
    state: IndicatorAlertsState,
    nowMillis: Long,
    onAdd: (label: String, formula: String, repeat: Boolean, frame: Timeframe) -> Unit,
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
                "Get a notification when RSI, MACD, a moving average, volume or any formula you write crosses, " +
                    "on the live price or on 1-minute to hourly bars. For example: rsi(14) < 30 and price < 699",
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
                    Text(if (a.frame == Timeframe.DAY) a.formula else "${a.formula} · ${a.frame.label} bars", style = NumStyle, color = Chalk500)
                    val status = buildString {
                        append(if (a.armed) "Armed" else "Fired, waiting to be re-armed")
                        a.lastFiredMillis?.let { append(" · last fired ").append(RelativeTime.ago(it, nowMillis)) }
                        when (row.holdsNow) {
                            true -> append(" · true now")
                            false -> append(" · false now")
                            null -> append(" · not known yet")
                        }
                    }
                    Text(
                        status,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (a.armed) MaterialTheme.colorScheme.primary else Chalk500,
                    )
                    IndicatorAlerts.skippedNote(a)?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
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
            anchored = state.anchored,
            onDismiss = { adding = false },
            onAdd = { label, formula, repeat, frame ->
                adding = false
                onAdd(label, formula, repeat, frame)
            },
        )
    }
}

@Composable
private fun AddIndicatorAlertDialog(anchored: List<Pair<String, String>>, onDismiss: () -> Unit, onAdd: (String, String, Boolean, Timeframe) -> Unit) {
    var label by rememberSaveable { mutableStateOf("") }
    var formula by rememberSaveable { mutableStateOf("") }
    var repeat by rememberSaveable { mutableStateOf(true) }
    var frame by rememberSaveable { mutableStateOf(Timeframe.DAY) }
    val parsed = remember(formula) { if (formula.isBlank()) null else Formula.parse(formula) }
    val problem = (parsed as? Formula.Parsed.Ok)?.let { IndicatorAlerts.problem(it.query, frame) }
    // "20-day high" is a 20-bar high on hourly bars.
    fun named(name: String, on: Timeframe) = if (on == Timeframe.DAY) name.replace("-bar ", "-day ") else name.replace("-day ", "-bar ")
    val buttons: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("Cancel") }
            TextButton(onClick = { onAdd(label, formula, repeat, frame) }, enabled = parsed is Formula.Parsed.Ok && problem == null) { Text("Add") }
        }
    }
    // Not an AlertDialog: that stays under the keyboard, and its fixed title and buttons leave no room in landscape.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.safeDrawingPadding().padding(vertical = 8.dp)) {
            // Too short to pin the buttons: they scroll with the rest, right under the field's message.
            val short = maxHeight < 360.dp
            Surface(
                modifier = Modifier.widthIn(max = 560.dp).heightIn(max = 640.dp),
                shape = AlertDialogDefaults.shape,
                color = AlertDialogDefaults.containerColor,
            ) {
                Column(Modifier.padding(horizontal = 24.dp, vertical = if (short) 8.dp else 16.dp)) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("New indicator alert", style = MaterialTheme.typography.headlineSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (choice in IndicatorAlerts.FRAMES) {
                                NfChip(if (choice == Timeframe.DAY) "Daily" else choice.label, selected = frame == choice, onClick = {
                                    frame = choice
                                    label = named(label, choice)
                                })
                            }
                        }
                        if (frame != Timeframe.DAY) {
                            Text(
                                "Checked when each ${frame.label} bar finishes. Without a Zerodha login, bars collect from today on, and volume, MFI and volume-average alerts cannot work." +
                                    if (frame == Timeframe.M1) " One-minute bars reach the phone a minute or two late." else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = Chalk500,
                            )
                        }
                        OutlinedTextField(
                            value = formula,
                            onValueChange = { formula = it.take(300) },
                            label = { Text("Write a condition") },
                            placeholder = { Text("rsi(14) < 30 and price < 699") },
                            isError = parsed is Formula.Parsed.Error || problem != null,
                            supportingText = {
                                Text(
                                    when (parsed) {
                                        is Formula.Parsed.Error -> parsed.message
                                        is Formula.Parsed.Ok -> problem ?: "Rings when this turns true"
                                        null -> "Chain conditions with and, or, not. Same words as Scans: price, rsi, macd, sma, ema, volratio…"
                                    },
                                )
                            },
                            textStyle = NumStyle,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (short) buttons()
                        Text("Or pick one", style = MaterialTheme.typography.labelMedium, color = Chalk500)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            for ((name, text) in IndicatorAlerts.PRESETS + anchored) {
                                NfChip(named(name, frame), selected = formula == text, onClick = {
                                    formula = text
                                    label = named(name, frame)
                                })
                            }
                        }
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
                    if (!short) buttons()
                }
            }
        }
    }
}
