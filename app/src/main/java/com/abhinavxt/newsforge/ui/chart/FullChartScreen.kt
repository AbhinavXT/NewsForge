package com.abhinavxt.newsforge.ui.chart

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.plan.ChartMark
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.ta.ChartDrawing
import com.abhinavxt.newsforge.core.ta.ChartEvents
import com.abhinavxt.newsforge.core.ta.ChartLayout
import com.abhinavxt.newsforge.core.ta.ChartPoint
import com.abhinavxt.newsforge.core.ta.ChartType
import com.abhinavxt.newsforge.core.ta.DrawingShape
import com.abhinavxt.newsforge.core.ta.StudyInstance
import com.abhinavxt.newsforge.core.ta.Timeframe
import com.abhinavxt.newsforge.data.ChartPreferences
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.symbol.SymbolViewModel
import com.abhinavxt.newsforge.ui.theme.Chalk500
import kotlinx.coroutines.delay

/** [shape] is what two taps draw; a tool without one needs a single tap. */
private enum class Tool(val label: String, val hint: String, val shape: DrawingShape?) {
    LEVEL("Horizontal line", "Tap a price to draw a line there", null),
    TREND("Trend line", "Tap two points to join them", DrawingShape.LINE),
    RAY("Ray", "Tap two points; the line runs on past the later one", DrawingShape.RAY),
    BOX("Rectangle", "Tap two opposite corners", DrawingShape.BOX),
    FIB("Fibonacci", "Tap where the move began, then where it ended", DrawingShape.FIB),
}

/** One stock's chart on the whole screen: bar size, chart type, indicators and lines. */
@Composable
fun FullChartScreen(symbol: String, model: SymbolViewModel, settings: ChartPreferences, marks: List<ChartMark>, onBack: () -> Unit) {
    var frame by remember { mutableStateOf(settings.timeframe) }
    var type by remember { mutableStateOf(settings.chartType) }
    var drawings by remember(symbol) { mutableStateOf(settings.drawings(symbol)) }
    var tool by remember { mutableStateOf<Tool?>(null) }
    var pending by remember { mutableStateOf<ChartPoint?>(null) }
    var selected by remember { mutableStateOf<ChartDrawing?>(null) }
    var picking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<StudyInstance?>(null) }
    var signals by remember { mutableStateOf(settings.signals) }
    var arranging by remember { mutableStateOf(false) }
    val layouts by settings.layouts.collectAsStateWithLifecycle()
    fun save(list: List<ChartDrawing>) {
        drawings = list
        settings.saveDrawings(symbol, list)
    }

    val stored by remember(frame.source) { model.allBars(frame.source) }.collectAsStateWithLifecycle(emptyList())
    val chart by model.chartState.collectAsStateWithLifecycle()
    val quote = model.uiState.collectAsStateWithLifecycle().value.quote
    val studies by settings.studies.collectAsStateWithLifecycle()
    val alerts by model.priceAlerts.collectAsStateWithLifecycle()
    val favourites by settings.favourites.collectAsStateWithLifecycle()
    val listed by model.priceEvents.collectAsStateWithLifecycle()
    val intraday = frame.source.isIntraday
    val bars = remember(stored, frame, quote) {
        val last = quote?.ltp
        val at = quote?.timestampMillis
        val live = if (intraday || last == null || at == null) stored else {
            ChartBars.withSession(
                stored,
                Candle(
                    openTimeMillis = at,
                    open = quote.dayOpen ?: last,
                    high = maxOf(quote.dayHigh ?: last, last),
                    low = minOf(quote.dayLow ?: last, last),
                    close = last,
                    volume = quote.volume?.toDouble() ?: 0.0,
                ),
            )
        }
        ChartBars.resample(live, frame)
    }

    val events = remember(bars, signals) { if (signals) ChartEvents.of(bars, intraday) else emptyList() }

    val owner = LocalLifecycleOwner.current
    LaunchedEffect(frame.source) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                model.loadBars(frame.source)
                if (MarketClock.phase(System.currentTimeMillis()) != MarketPhase.OPEN) break
                delay(5 * 60_000L)
            }
        }
    }

    val activity = LocalActivity.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    DisposableEffect(activity) {
        onDispose {
            // Turning the phone rebuilds the activity too; only leaving the chart lets go.
            if (activity?.isChangingConfigurations == false) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconCircleButton(R.drawable.ic_arrow_back, "Back", onBack, size = 36.dp)
            ChipStrip {
                Choice(frame.label, Timeframe.entries, frame, { it.label }) { frame = it; settings.timeframe = it }
                Choice(type.label, ChartType.entries, type, { it.label }) { type = it; settings.chartType = it }
                NfChip("ƒx Indicators", selected = false, onClick = { picking = true }, count = studies.size)
                when (val drawing = tool) {
                    null -> Choice("Draw", Tool.entries, null, { it.label }) { tool = it; selected = null }
                    else -> NfChip("Cancel ${drawing.label.lowercase()}", selected = true, onClick = { tool = null; pending = null })
                }
                selected?.let { line ->
                    val last = bars.lastOrNull()?.close
                    if (line.b == null && last != null) {
                        // To the paisa, as the alert shows it.
                        val price = Math.round(line.a.price * 100) / 100.0
                        val set = alerts.any { it.triggeredAt == null && it.rule.kind.isPrice && it.rule.threshold == price }
                        NfChip(if (set) "Alert set" else "Alert at ${formatPrice(price)}", selected = set, onClick = {
                            if (!set) model.addPriceAlert(if (price > last) PriceAlertKind.ABOVE else PriceAlertKind.BELOW, price)
                        })
                    }
                    NfChip("Delete line", selected = true, onClick = { save(drawings - line); selected = null })
                }
                NfChip("Signals", selected = signals, onClick = { signals = !signals; settings.signals = signals })
                NfChip("Layouts", selected = false, onClick = { arranging = true }, count = layouts.size.takeIf { it > 0 })
                NfChip("Rotate", selected = landscape, onClick = {
                    activity?.requestedOrientation = if (landscape) {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                })
            }
        }
        val hint = tool?.hint ?: if (selected != null) "Drag the line or either end to move it" else if (signals) "ST: Supertrend turned. EMA: the 20-bar average crossed the 50." else null
        hint?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(horizontal = 16.dp)) }

        if (bars.size < 2) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (chart.awaiting) "Loading ${frame.label} bars…" else "Not enough ${frame.label} bars yet. Try a different bar size.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Chalk500,
                )
            }
        } else {
            // A new bar size starts from the newest bars, on its own scale.
            key(frame) {
                StudyChart(
                    candles = bars,
                    visibleBars = if (landscape) 120 else 60,
                    instances = studies,
                    intraday = intraday,
                    title = "$symbol · ${frame.label} · NSE",
                    modifier = Modifier.weight(1f).padding(start = 6.dp, top = 4.dp),
                    yearHigh = chart.yearRange?.high,
                    yearLow = chart.yearRange?.low,
                    events = events,
                    notes = priceNotes(listed, symbol, bars, frame),
                    full = FullChart(
                        type, drawings, selected, pending, marks,
                        onMove = { moved ->
                            save(drawings.map { if (it == selected) moved else it })
                            selected = moved
                        },
                    ) { spot, hit ->
                        val first = pending
                        val shape = tool?.shape
                        when {
                            tool == null -> selected = hit
                            shape == null -> { save(drawings + ChartDrawing(spot)); tool = null }
                            first == null -> pending = spot
                            else -> {
                                save(drawings + ChartDrawing(first, spot, shape))
                                pending = null
                                tool = null
                            }
                        }
                    },
                    onStudyClick = { editing = it },
                )
            }
        }
    }

    if (picking) {
        IndicatorSheet(
            active = studies,
            favourites = favourites,
            onAdd = settings::add,
            onRemove = settings::remove,
            onEdit = { editing = it },
            onToggleFavourite = settings::toggleFavourite,
            onReset = settings::reset,
            onDismiss = { picking = false },
        )
    }
    if (arranging) {
        LayoutsDialog(
            layouts,
            onPick = { settings.apply(it); frame = it.frame; type = it.type; arranging = false },
            onSave = { settings.saveLayout(it); arranging = false },
            onDelete = settings::deleteLayout,
            onDismiss = { arranging = false },
        )
    }
    editing?.let { inst ->
        StudyEditor(
            instance = inst,
            onSave = { params -> settings.update(inst.key, params); editing = null },
            onRemove = { settings.remove(inst.key); editing = null },
            onDismiss = { editing = null },
        )
    }
}

/** Saved set-ups: tap one to use it, or keep the chart as it is now under a name. */
@Composable
private fun LayoutsDialog(layouts: List<ChartLayout>, onPick: (ChartLayout) -> Unit, onSave: (String) -> Unit, onDelete: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Layouts") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                layouts.forEach { layout ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onPick(layout) }, modifier = Modifier.weight(1f)) {
                            Text("${layout.name} · ${layout.frame.label}, ${layout.studies.size} indicators", modifier = Modifier.fillMaxWidth())
                        }
                        IconCircleButton(R.drawable.ic_close, "Delete ${layout.name}", { onDelete(layout.name) }, size = 36.dp)
                    }
                }
                OutlinedTextField(name, { name = it.take(30) }, label = { Text("Save this chart as") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Keeps the bar size, chart type and indicators. Lines stay with their stock.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name.trim()) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** A chip that opens a menu of [options]. */
@Composable
private fun <T> Choice(label: String, options: List<T>, current: T?, name: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        NfChip("$label ▾", selected = false, onClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(name(option)) },
                    trailingIcon = if (option == current) ({ Text("✓") }) else null,
                    onClick = { open = false; onPick(option) },
                )
            }
        }
    }
}
