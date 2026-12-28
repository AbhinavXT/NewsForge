package com.abhinavxt.newsforge.ui.chart

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abhinavxt.newsforge.core.plan.ChartMark
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.ta.ChartDrawing
import com.abhinavxt.newsforge.core.ta.ChartEvent
import com.abhinavxt.newsforge.core.ta.ChartPoint
import com.abhinavxt.newsforge.core.ta.ChartStudies
import com.abhinavxt.newsforge.core.ta.ChartType
import com.abhinavxt.newsforge.core.ta.DrawingShape
import com.abhinavxt.newsforge.core.ta.Placement
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.ta.PriceNote
import com.abhinavxt.newsforge.core.ta.PriceNotes
import com.abhinavxt.newsforge.core.ta.Timeframe
import com.abhinavxt.newsforge.core.ta.SeriesStyle
import com.abhinavxt.newsforge.core.ta.StudyContext
import com.abhinavxt.newsforge.core.ta.StudyDef
import com.abhinavxt.newsforge.core.ta.StudyInstance
import com.abhinavxt.newsforge.core.ta.StudyResult
import com.abhinavxt.newsforge.core.ta.StudySeries
import com.abhinavxt.newsforge.core.ta.Tone
import com.abhinavxt.newsforge.core.ta.ValueFormat
import com.abhinavxt.newsforge.core.ta.ZoneAnalysis
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import com.abhinavxt.newsforge.data.PriceEvents
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** One study as drawn: its definition, inputs, output and colour shift. */
private class Drawn(
    val instance: StudyInstance,
    val def: StudyDef,
    val result: StudyResult,
    /** Second and later copies of a study (EMA 20, EMA 50) step along the palette. */
    val shift: Int,
) {
    val title = def.title(instance.params)
}

/** A value on the right-hand scale; only the last price is drawn solid, the rest tinted. */
private data class Tag(val y: Float, val label: String, val color: Color, val solid: Boolean = false)

/**
 * What the full-screen chart adds: it fills its space, takes a [type] and the reader's
 * lines, and lets the price scale be dragged. [onTap] gets the spot tapped and the line
 * there, if any.
 */
class FullChart(
    val type: ChartType,
    val drawings: List<ChartDrawing>,
    val selected: ChartDrawing?,
    /** The first point of a trend line still waiting for its second. */
    val pending: ChartPoint?,
    /** Open trades' prices. */
    val marks: List<ChartMark> = emptyList(),
    /** The selected line, dragged to somewhere new. */
    val onMove: (ChartDrawing) -> Unit = {},
    val onTap: (ChartPoint, ChartDrawing?) -> Unit,
)

/** [symbol]'s bonuses, splits and the like on [bars]; none while [listed] has not arrived or does not know. */
@Composable
internal fun priceNotes(
    listed: PriceEvents?,
    symbol: String,
    bars: List<Candle>,
    frame: Timeframe,
    /** The company's own ex-dates, where they reach further back than [listed]. */
    own: List<PriceEvent> = emptyList(),
): List<PriceNote> = remember(listed, symbol, bars, frame, own) {
    if (bars.isEmpty()) emptyList() else {
        // A week early, for an ex-date on a holiday just before the first bar's period.
        val from = PriceNotes.dayOf(bars.first()).minusDays(7)
        val found = listed?.between(symbol.trim().uppercase(), from, PriceNotes.dayOf(bars.last())).orEmpty()
        PriceNotes.place(bars, found + own.filter { it.exDate >= from }, frame)
    }
}

/** A pane's vertical extent on the canvas, in pixels. */
private data class Band(val top: Float, val bottom: Float) {
    val height get() = bottom - top
}

private val ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
private val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)
private val DAY_MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
private val DAY_MONTH_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM ''yy", Locale.ENGLISH)
private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

/** Studies left out of the price scale: they would squash the candles to fit. */
private val NO_AUTOSCALE = setOf("hl52", "pivots", "cpr", "pdohlc", "ichimoku")

/**
 * A trading-terminal chart: candles with overlays and volume, oscillator panes stacked
 * underneath on the same time axis, value tags on a right-hand scale, and a date axis.
 *
 * Studies are computed over all of [candles] and the view opens on the newest
 * [visibleBars]. Drag sideways to scroll back, pinch to zoom, long-press for a crosshair
 * that reads every pane at one bar; a tap clears it. Vertical drags pass through to the
 * screen's scroll.
 */
@Composable
fun StudyChart(
    candles: List<Candle>,
    visibleBars: Int,
    instances: List<StudyInstance>,
    intraday: Boolean,
    title: String,
    modifier: Modifier = Modifier,
    yearHigh: Double? = null,
    yearLow: Double? = null,
    storyTimes: List<Long> = emptyList(),
    /**
     * Another company's closes, one per bar of [candles], unscaled. Drawn scaled to start
     * at this chart's close on the first bar on screen, and the price scale widens to fit
     * it, so a stock that ran away from this one stays in view.
     */
    compare: List<Double?> = emptyList(),
    compareColor: Color = Color.Unspecified,
    compareLabel: String? = null,
    /** Order blocks analysed from `candles.drop(overlayStart)`. */
    zones: ZoneAnalysis? = null,
    overlayStart: Int = 0,
    priceHeight: Dp = 300.dp,
    paneHeight: Dp = 112.dp,
    /** Buys, sells and turns to mark on their bars. */
    events: List<ChartEvent> = emptyList(),
    /** Ex-dates that changed the price, marked on their bars and said in words over the price. */
    notes: List<PriceNote> = emptyList(),
    /** Set on the full-screen chart; [modifier] must then bound the height. */
    full: FullChart? = null,
    onStudyClick: (StudyInstance) -> Unit = {},
) {
    if (candles.size < 2) return

    val ctx = remember(candles, intraday, yearHigh, yearLow) { StudyContext(candles, intraday, yearHigh, yearLow) }
    val drawn = remember(ctx, instances) {
        val seen = HashMap<String, Int>()
        instances.mapNotNull { inst ->
            val def = ChartStudies.byId(inst.id) ?: return@mapNotNull null
            val result = runCatching { def.compute(ctx, inst.params) }.getOrNull() ?: return@mapNotNull null
            val n = seen.getOrDefault(inst.id, 0)
            seen[inst.id] = n + 1
            Drawn(inst, def, result, shift = n * 2)
        }
    }
    val overlays = drawn.filter { it.def.placement == Placement.OVERLAY }
    val foot = drawn.firstOrNull { it.def.placement == Placement.PRICE_FOOT }
    val allPanes = drawn.filter { it.def.placement == Placement.PANE }
    val maxOffset = drawn.flatMap { d -> d.result.series.map { it.offset } }.maxOrNull() ?: 0

    // Viewport: how many bars span the plot, and how far back from the newest it has
    // been scrolled. Keyed on the range, so a new range starts fresh; a bar arriving
    // keeps the view pinned to the right edge.
    var span by remember(visibleBars, intraday) { mutableFloatStateOf(visibleBars.coerceIn(MIN_BARS, max(MIN_BARS, candles.size)).toFloat()) }
    var back by remember(visibleBars, intraday) { mutableFloatStateOf(0f) }
    var cross by remember { mutableStateOf<Offset?>(null) }

    val density = LocalDensity.current
    val axisW = with(density) { 62.dp.toPx() }
    val dateH = with(density) { 24.dp.toPx() }
    // Full screen, the panes share the lower half and the price takes the rest; the ones
    // that would be too short to read (a phone on its side) are left out.
    var boxH by remember { mutableFloatStateOf(0f) }
    val panes = if (full == null) allPanes else allPanes.take(((boxH - dateH) / 2 / with(density) { 56.dp.toPx() }).toInt().coerceAtLeast(0))
    val paneH = with(density) { paneHeight.toPx() }.let { if (full == null || panes.isEmpty()) it else min(it, (boxH - dateH) / 2 / panes.size) }
    val priceH = if (full == null) with(density) { priceHeight.toPx() } else boxH - dateH - paneH * panes.size
    val totalH = priceH + paneH * panes.size + dateH

    val measurer = rememberTextMeasurer()
    val axisStyle = NumStyle.copy(fontSize = 10.sp, color = Chalk500)
    val tagStyle = NumStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold)
    val tagH = measurer.measure("0", tagStyle).size.height + 4f
    val palette = studyPalette()
    val up = QuoteUp
    val down = QuoteDown
    val grid = Hairline
    val text = MaterialTheme.colorScheme.onSurface
    val surface = MaterialTheme.colorScheme.surface
    fun tone(t: Int, shift: Int = 0): Color = when (t) {
        Tone.UP -> up
        Tone.DOWN -> down
        Tone.UP_FADED -> up.copy(alpha = 0.45f)
        Tone.DOWN_FADED -> down.copy(alpha = 0.45f)
        Tone.NEUTRAL -> Chalk500
        else -> palette[(t + shift).mod(palette.size)]
    }

    val rightPad = max(2f, span * 0.06f) + maxOffset
    val lastIdx = candles.lastIndex
    // The bar under the right edge of the plot, fractional.
    val end = lastIdx + rightPad - back
    val first = floor(end - span).toInt().coerceAtLeast(0)
    val last = ceil(end).toInt().coerceAtMost(lastIdx)

    // The bars as drawn. Studies, tags and the header keep the real prices.
    val shown = remember(candles, full?.type) { if (full?.type == ChartType.HEIKIN_ASHI) ChartBars.heikinAshi(candles) else candles }
    // The price scale as last drawn (top, bottom), and the one the reader dragged it to.
    val scale = remember { DoubleArray(2) }
    var manual by remember { mutableStateOf<Pair<Double, Double>?>(null) }

    var widthPx by remember { mutableFloatStateOf(1f) }
    val slot = (widthPx - axisW).coerceAtLeast(1f) / span
    fun xAt(i: Float): Float = (widthPx - axisW) - (end - i + 0.5f) * slot
    fun indexAt(x: Float): Int = (end - ((widthPx - axisW) - x) / slot + 0.5f).let { floor(it).toInt() }.coerceIn(0, lastIdx)

    fun yOf(v: Double): Float = ((scale[0] - v) / (scale[0] - scale[1]) * priceH).toFloat()
    /** Where a drawing's ends fall on screen, null when it is older than the bars; a level spans the plot. */
    fun ends(drawing: ChartDrawing): Pair<Offset, Offset>? {
        val d = drawing.from(candles.first().openTimeMillis) ?: return null
        val b = d.b ?: return Offset(0f, yOf(d.a.price)) to Offset(widthPx - axisW, yOf(d.a.price))
        fun spot(p: ChartPoint): Offset {
            val i = candles.binarySearchBy(p.atMillis) { it.openTimeMillis }
            return Offset(xAt((if (i >= 0) i else (-i - 2).coerceAtLeast(0)).toFloat()), yOf(p.price))
        }
        return spot(d.a) to spot(b)
    }
    val grab = with(density) { 20.dp.toPx() }
    /** The selected line while a finger is moving it; saved when the finger lifts. */
    var moving by remember { mutableStateOf<ChartDrawing?>(null) }
    val lines = full?.drawings.orEmpty().map { d -> moving?.takeIf { d == full?.selected } ?: d }
    fun barOf(p: ChartPoint): Int = candles.binarySearchBy(p.atMillis) { it.openTimeMillis }.let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
    /** What a drag from this spot would move: the selected line by one end, or all of it. */
    val grabbed by rememberUpdatedState { at: Offset ->
        full?.selected?.from(candles.first().openTimeMillis)?.let { d ->
            val (a, b) = ends(d) ?: return@let null
            when {
                d.b != null && (at - b).getDistance() <= grab -> { by: Offset -> d.copy(b = shifted(d.b, by, candles, barOf(d.b), slot, scale, priceH)) }
                d.b != null && (at - a).getDistance() <= grab -> { by: Offset -> d.copy(a = shifted(d.a, by, candles, barOf(d.a), slot, scale, priceH)) }
                distanceToLine(at, d, a, b, ::yOf, widthPx - axisW) <= grab -> { by: Offset ->
                    // Stopped at the first and last bar as one, so the line keeps its slope.
                    val bars = listOfNotNull(d.a, d.b).map { barOf(it) }
                    val x = by.x.coerceIn(-bars.min() * slot, (lastIdx - bars.max()) * slot)
                    d.copy(
                        a = shifted(d.a, Offset(x, by.y), candles, barOf(d.a), slot, scale, priceH),
                        b = d.b?.let { shifted(it, Offset(x, by.y), candles, barOf(it), slot, scale, priceH) },
                    )
                }
                else -> null
            }
        }
    }
    val onMoved by rememberUpdatedState { moving?.let { full?.onMove?.invoke(it) }; moving = null }
    val onTap by rememberUpdatedState { at: Offset ->
        when {
            full == null || at.y >= priceH -> cross = null
            at.x > widthPx - axisW -> manual = null
            else -> {
                cross = null
                val spot = ChartPoint(candles[indexAt(at.x)].openTimeMillis, scale[0] - at.y / priceH * (scale[0] - scale[1]))
                val near = full.drawings.mapNotNull { d -> ends(d)?.let { (a, b) -> d to distanceToLine(at, d, a, b, ::yOf, widthPx - axisW) } }.minByOrNull { it.second }
                full.onTap(spot, near?.takeIf { it.second <= grab }?.first)
            }
        }
    }

    val seen = notes.filter { it.index in first..last }
    var notesH by remember { mutableFloatStateOf(0f) }

    val focus = cross?.let { indexAt(it.x) } ?: last.coerceAtLeast(0)

    val bar = candles[focus]
    Column(modifier.fillMaxWidth()) {
        ChartHeader(
            title = title,
            bar = bar,
            prev = candles.getOrNull(focus - 1),
            studies = listOfNotNull(foot) + overlays,
            focus = focus,
            onStudyClick = onStudyClick,
            tone = { d, t -> tone(t, d.shift) },
        )
        Box(
            Modifier
                .fillMaxWidth()
                .then(
                    if (full == null) Modifier.height(with(density) { totalH.toDp() })
                    else Modifier.weight(1f).onSizeChanged { boxH = it.height.toFloat() },
                )
                .pointerInput(candles.size, panes.size, full != null, priceH) {
                    val slop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down0 = awaitFirstDown(requireUnconsumed = false)
                        var mode = 0 // 1 pan, 2 crosshair, 3 zoom, 4 price scale, 5 a drawn line
                        var tapped = false
                        val move = grabbed(down0.position)
                        // Until the finger moves, lifts or a second one lands; holding still past
                        // the long-press timeout is the crosshair.
                        val decided = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            var settled = false
                            while (!settled) {
                                val ev = awaitPointerEvent()
                                val c = ev.changes.first()
                                val d = c.position - down0.position
                                when {
                                    ev.changes.count { it.pressed } >= 2 -> { mode = 3; settled = true }
                                    !c.pressed -> { tapped = true; settled = true }
                                    d.getDistance() > slop -> {
                                        mode = when {
                                            full != null && down0.position.x > size.width - axisW -> 4
                                            move != null -> 5
                                            full != null || abs(d.x) > abs(d.y) -> 1
                                            else -> -1
                                        }
                                        // Claimed at once, or a page that swipes sideways would turn as well.
                                        if (mode != -1) c.consume()
                                        settled = true
                                    }
                                }
                            }
                            true
                        }
                        if (decided == null) {
                            mode = 2
                            cross = down0.position
                        }
                        if (tapped) { onTap(down0.position); return@awaitEachGesture }
                        if (mode == -1) return@awaitEachGesture
                        var lastDist = 0f
                        while (true) {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                val dist = (pressed[0].position - pressed[1].position).getDistance()
                                if (lastDist > 0f && dist > 0f) {
                                    span = (span * lastDist / dist).coerceIn(MIN_BARS.toFloat(), max(MIN_BARS, candles.size + 20).toFloat())
                                }
                                lastDist = dist
                                pressed.forEach { it.consume() }
                                continue
                            }
                            lastDist = 0f
                            val c = pressed.first()
                            when (mode) {
                                1, 3 -> {
                                    val dx = c.positionChange().x
                                    val w = (size.width - axisW).coerceAtLeast(1f)
                                    back = (back + dx / (w / span)).coerceIn(-span * 0.5f, max(0f, lastIdx - MIN_BARS / 2f))
                                    // A scale the reader set stays put, so it can be moved up and down too.
                                    manual?.let { (top, bottom) ->
                                        val dy = c.positionChange().y / priceH * (top - bottom)
                                        manual = top + dy to bottom + dy
                                    }
                                }
                                4 -> {
                                    val (top, bottom) = manual ?: (scale[0] to scale[1])
                                    val mid = (top + bottom) / 2
                                    val half = (top - bottom) / 2 * exp(c.positionChange().y / priceH * 2.0)
                                    manual = mid + half to mid - half
                                }
                                2 -> cross = c.position
                                5 -> moving = move?.invoke(c.position - down0.position)
                            }
                            c.consume()
                        }
                        if (mode == 5) onMoved()
                    }
                },
        ) {
            Canvas(Modifier.fillMaxWidth().height(with(density) { totalH.toDp() })) {
                widthPx = size.width
                if (priceH <= 0f) return@Canvas // Not measured yet.
                val plotW = size.width - axisW
                val priceBand = Band(0f, priceH)
                val paneBands = panes.indices.map { Band(priceH + it * paneH, priceH + (it + 1) * paneH) }
                val dateTop = priceH + paneH * panes.size

                // ---- price scale ----
                var hi = Double.NEGATIVE_INFINITY
                var lo = Double.POSITIVE_INFINITY
                for (i in first..last) { hi = max(hi, shown[i].high); lo = min(lo, shown[i].low) }
                // Overlays may widen the scale, but by at most half the candles' own range
                // each way: a band still settling from a volatile stretch would otherwise
                // squash the bars into a strip.
                val reach = (hi - lo) * 0.5
                val (capHi, capLo) = (hi + reach) to (lo - reach)
                for (d in overlays) {
                    if (d.instance.id in NO_AUTOSCALE) continue
                    for (s in d.result.series) for (i in first..last) {
                        val v = s.values.getOrNull(i - s.offset) ?: continue
                        hi = max(hi, min(v, capHi)); lo = min(lo, max(v, capLo))
                    }
                }
                full?.marks?.forEach { m -> if (m.price in capLo..capHi) { hi = max(hi, m.price); lo = min(lo, m.price) } }
                // The comparison, anchored to the first bar on screen it has a price for.
                var compareScale = 0.0
                if (compare.isNotEmpty()) {
                    for (i in first..last) {
                        val v = compare.getOrNull(i) ?: continue
                        if (v > 0 && candles[i].close > 0) { compareScale = candles[i].close / v; break }
                    }
                    if (compareScale > 0) for (i in first..last) {
                        val v = (compare.getOrNull(i) ?: continue) * compareScale
                        hi = max(hi, v); lo = min(lo, v)
                    }
                }
                if (!hi.isFinite() || !lo.isFinite()) return@Canvas
                val padV = ((hi - lo) * 0.08).takeIf { it > 0 } ?: (hi * 0.01)
                // Room under the candles for the volume bars, as terminals leave it.
                val footShare = if (foot != null) 0.2 else 0.0
                val pBottom = manual?.second ?: (lo - padV - (hi - lo + 2 * padV) * footShare / (1 - footShare))
                // Room over the candles for the words about an ex-date and its mark.
                val head = if (seen.isEmpty()) 0f else min(notesH + 16.dp.toPx(), priceBand.height * 0.4f)
                val pTop = manual?.first ?: (pBottom + (hi + padV - pBottom) * priceBand.height / (priceBand.height - head))
                scale[0] = pTop
                scale[1] = pBottom
                fun py(v: Double): Float = (priceBand.top + (pTop - v) / (pTop - pBottom) * priceBand.height).toFloat()

                // ---- grids ----
                val dateTicks = dateTicks(candles, first, last, intraday, slot, 52.dp.toPx(), ::xAt)
                for (band in listOf(priceBand) + paneBands) {
                    for ((i, _) in dateTicks) drawLine(grid, Offset(xAt(i.toFloat()), band.top), Offset(xAt(i.toFloat()), band.bottom), 1f)
                }
                val priceTicks = niceTicks(if (manual == null) pBottom.coerceAtLeast(lo - padV) else pBottom, pTop, 6)
                for (t in priceTicks) drawLine(grid, Offset(0f, py(t)), Offset(plotW, py(t)), 1f)
                for (b in paneBands) drawLine(grid.copy(alpha = 1f), Offset(0f, b.top), Offset(size.width, b.top), 1.5f)
                drawLine(grid, Offset(plotW, 0f), Offset(plotW, dateTop), 1f)
                drawLine(grid, Offset(0f, dateTop), Offset(size.width, dateTop), 1f)

                clipRect(0f, priceBand.top, plotW, priceBand.bottom) {
                    // Volume first, under everything.
                    foot?.let { f ->
                        val bars = f.result.series.first()
                        var vmax = 0.0
                        for (i in first..last) vmax = max(vmax, bars.values[i] ?: 0.0)
                        if (vmax > 0) {
                            val footH = priceBand.height * footShare.toFloat()
                            fun vy(v: Double) = (priceBand.bottom - v / vmax * footH).toFloat()
                            drawHistogram(bars, first, last, slot, ::xAt, { vy(it) }, vy(0.0)) { t -> tone(t) }
                            f.result.series.drop(1).forEach { s -> drawSeries(s, first, last, slot, ::xAt, { vy(it) }, tone(s.tone, f.shift)) }
                        }
                    }
                    zones?.let { z ->
                        drawZones(z, measurer, axisStyle.copy(fontSize = 9.sp), slot, plotW, priceBand.height, pTop, pBottom,
                            { i -> xAt((i + overlayStart).toFloat()) }, ::py)
                    }
                    for (d in overlays) {
                        d.result.fills.forEach { fill -> drawFill(d.result.series[fill.upper], d.result.series[fill.lower], first, last, ::xAt, ::py, tone(fill.toneAbove, d.shift), tone(fill.toneBelow, d.shift)) }
                    }
                    drawCandlesIn(shown, first, last, slot, ::xAt, ::py, up, down, full?.type ?: ChartType.CANDLES, palette[0])
                    for (d in overlays) for (s in d.result.series) drawSeries(s, first, last, slot, ::xAt, ::py, tone(s.tone, d.shift))
                    if (compareScale > 0) {
                        val path = Path()
                        var started = false
                        var endX = 0f
                        var endY = 0f
                        for (i in first..last) {
                            val v = (compare.getOrNull(i) ?: continue) * compareScale
                            val x = xAt(i.toFloat())
                            val y = py(v)
                            if (!started) path.moveTo(x, y) else path.lineTo(x, y)
                            started = true
                            endX = x
                            endY = y
                        }
                        if (started) {
                            drawPath(path, compareColor, style = Stroke(2.5f))
                            compareLabel?.let { label ->
                                val text = measurer.measure(label, axisStyle.copy(color = compareColor, fontSize = 10.sp))
                                val left = (endX - text.size.width - 4f).coerceAtLeast(0f)
                                val top = (endY - text.size.height - 4f).coerceIn(priceBand.top, priceBand.bottom - text.size.height)
                                drawText(text, topLeft = Offset(left, top))
                            }
                        }
                    }
                    full?.marks?.forEach { m ->
                        val color = markColor(m, up, down, palette[1])
                        drawLine(color, Offset(0f, py(m.price)), Offset(plotW, py(m.price)), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 8f)))
                        val label = measurer.measure(m.label, axisStyle.copy(color = color, fontWeight = FontWeight.Bold))
                        drawText(label, topLeft = Offset(4.dp.toPx(), py(m.price) - label.size.height))
                    }
                    lines.forEach { d ->
                        val (a, b) = ends(d) ?: return@forEach
                        val on = d == full?.selected || d == moving
                        val width = (if (on) 2.5f else 1.5f).dp.toPx()
                        if (d.shape == DrawingShape.BOX) {
                            val corner = Offset(min(a.x, b.x), min(a.y, b.y))
                            val box = Size(abs(b.x - a.x), abs(b.y - a.y))
                            drawRect(palette[0].copy(alpha = 0.10f), corner, box)
                            drawRect(palette[0], corner, box, style = Stroke(width))
                        } else if (d.shape == DrawingShape.FIB) {
                            val left = min(a.x, b.x)
                            drawLine(palette[0].copy(alpha = 0.5f), a, b, 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
                            for ((ratio, price) in d.fibLevels()) {
                                drawLine(palette[0], Offset(left, py(price)), Offset(plotW, py(price)), width / 1.5f)
                                val label = measurer.measure("$ratio  ${formatPrice(price)}", axisStyle.copy(fontSize = 9.sp, color = palette[0]))
                                drawText(label, topLeft = Offset(max(left, 0f) + 4f, py(price) - label.size.height))
                            }
                        } else {
                            val (from, to) = if (d.shape == DrawingShape.RAY) ray(a, b, plotW) else a to b
                            drawLine(palette[0], from, to, width)
                        }
                        if (on && d.b != null) for (p in listOf(a, b)) drawCircle(palette[0], 5.dp.toPx(), p)
                    }
                    full?.pending?.let { p -> ends(ChartDrawing(p, p))?.let { drawCircle(palette[0], 5.dp.toPx(), it.first) } }
                    for (e in events) {
                        val i = candles.binarySearchBy(e.atMillis) { it.openTimeMillis }
                        if (i !in first..last) continue
                        val color = if (e.up) up else down
                        val side = 5.dp.toPx()
                        val x = xAt(i.toFloat())
                        // The tip points at the bar, from below for a buy and from above for a sell.
                        val away = if (e.up) 1 else -1
                        val tip = py(if (e.up) shown[i].low else shown[i].high) + away * 4.dp.toPx()
                        drawPath(Path().apply { moveTo(x, tip); lineTo(x - side, tip + away * side * 1.6f); lineTo(x + side, tip + away * side * 1.6f); close() }, color)
                        val label = measurer.measure(e.label, axisStyle.copy(fontSize = 8.sp, color = color, fontWeight = FontWeight.Bold))
                        drawText(label, topLeft = Offset(x - label.size.width / 2f, tip + away * side * 1.6f - if (e.up) 0f else label.size.height.toFloat()))
                    }
                    for (note in seen) {
                        val x = xAt(note.index.toFloat())
                        val top = notesH + 2.dp.toPx()
                        drawLine(text.copy(alpha = 0.45f), Offset(x, top), Offset(x, priceBand.bottom), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f)))
                        val label = measurer.measure(note.mark, axisStyle.copy(fontSize = 9.sp, color = text, fontWeight = FontWeight.Bold))
                        // Left of the line when the newest bars leave no room to its right.
                        val left = if (x + 4f + label.size.width > plotW) x - 4f - label.size.width else x + 4f
                        drawText(label, topLeft = Offset(left, top))
                    }
                    // Last price rule.
                    val lastBar = candles[lastIdx]
                    val lastColor = if (lastBar.close >= lastBar.open) up else down
                    drawLine(lastColor.copy(alpha = 0.6f), Offset(0f, py(lastBar.close)), Offset(plotW, py(lastBar.close)), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 4f)))
                    // Story ticks along the foot of the price pane.
                    if (storyTimes.isNotEmpty()) {
                        val marked = HashSet<Int>()
                        for (at in storyTimes) {
                            val idx = candles.indexOfLast { it.openTimeMillis <= at }
                            if (idx in first..last) marked += idx
                        }
                        for (idx in marked) drawCircle(Accent, 2.5.dp.toPx(), Offset(xAt(idx.toFloat()), priceBand.bottom - 4.dp.toPx()))
                    }
                }

                // ---- panes ----
                panes.forEachIndexed { k, d ->
                    val band = paneBands[k]
                    val r = d.result
                    val (minV, maxV) = r.bounds ?: run {
                        var a = Double.POSITIVE_INFINITY
                        var b = Double.NEGATIVE_INFINITY
                        for (s in r.series) for (i in first..last) {
                            val v = s.values.getOrNull(i - s.offset) ?: continue
                            a = min(a, v); b = max(b, v)
                        }
                        for (l in r.levels) { a = min(a, l.value); b = max(b, l.value) }
                        if (!a.isFinite()) (0.0 to 1.0) else {
                            val pad = ((b - a) * 0.1).takeIf { it > 0 } ?: max(abs(a) * 0.1, 1.0)
                            (a - pad) to (b + pad)
                        }
                    }
                    val inner = Band(band.top + 18.dp.toPx(), band.bottom - 6.dp.toPx())
                    fun vy(v: Double): Float = (inner.top + (maxV - v) / (maxV - minV) * inner.height).toFloat()
                    clipRect(0f, band.top, plotW, band.bottom) {
                        r.band?.let { (a, b) ->
                            drawRect(palette[2].copy(alpha = 0.07f), Offset(0f, vy(b)), Size(plotW, vy(a) - vy(b)))
                        }
                        for (l in r.levels) {
                            drawLine(
                                Chalk500.copy(alpha = if (l.dashed) 0.6f else 0.35f), Offset(0f, vy(l.value)), Offset(plotW, vy(l.value)), 1f,
                                pathEffect = if (l.dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 6f)) else null,
                            )
                        }
                        r.fills.forEach { fill -> drawFill(r.series[fill.upper], r.series[fill.lower], first, last, ::xAt, { vy(it) }, tone(fill.toneAbove, d.shift), tone(fill.toneBelow, d.shift)) }
                        for (s in r.series) {
                            if (s.style == SeriesStyle.HISTOGRAM) {
                                drawHistogram(s, first, last, slot, ::xAt, { vy(it) }, vy(0.0.coerceIn(minV, maxV))) { t -> tone(t, d.shift) }
                            } else {
                                drawSeries(s, first, last, slot, ::xAt, { vy(it) }, tone(s.tone, d.shift))
                            }
                        }
                    }
                }

                // ---- value tags, then the axis labels they leave room for ----
                val tags = ArrayList<Tag>()
                val lastBar = candles[lastIdx]
                tags += Tag(py(lastBar.close), formatPrice(lastBar.close), if (lastBar.close >= lastBar.open) up else down, solid = true)
                for (d in overlays) for (s in d.result.series) {
                    if (s.quiet) continue
                    val v = lastDefined(s, last) ?: continue
                    val y = py(v)
                    if (y in priceBand.top..priceBand.bottom) tags += Tag(y, formatPrice(v), tone(s.tone, d.shift))
                }
                foot?.let { f ->
                    val v = f.result.series.first().values.getOrNull(last)
                    if (v != null) tags += Tag(priceBand.bottom - 8.dp.toPx(), formatVolume(v), tone(f.result.series.first().tones?.getOrNull(last) ?: Tone.UP).copy(alpha = 1f))
                }
                full?.marks?.forEach { m ->
                    if (py(m.price) in priceBand.top..priceBand.bottom) tags += Tag(py(m.price), formatPrice(m.price), markColor(m, up, down, palette[1]))
                }
                lines.forEach { d ->
                    if (d.b == null && py(d.a.price) in priceBand.top..priceBand.bottom) tags += Tag(py(d.a.price), formatPrice(d.a.price), palette[0])
                }
                val taken = drawTags(measurer, tagStyle, tags, plotW, size.width, priceBand)
                for (t in priceTicks) {
                    val y = py(t)
                    if (y in 8f..(priceBand.bottom - 8f) && taken.none { abs(it - y) < tagH } && cross.let { it == null || abs(it.y - y) >= tagH }) axisLabel(measurer, formatPrice(t), axisStyle, plotW, y)
                }
                panes.forEachIndexed { k, d ->
                    val band = paneBands[k]
                    val r = d.result
                    val (minV, maxV) = r.bounds ?: run {
                        var a = Double.POSITIVE_INFINITY; var b = Double.NEGATIVE_INFINITY
                        for (s in r.series) for (i in first..last) { val v = s.values.getOrNull(i - s.offset) ?: continue; a = min(a, v); b = max(b, v) }
                        for (l in r.levels) { a = min(a, l.value); b = max(b, l.value) }
                        if (!a.isFinite()) (0.0 to 1.0) else { val pad = ((b - a) * 0.1).takeIf { it > 0 } ?: max(abs(a) * 0.1, 1.0); (a - pad) to (b + pad) }
                    }
                    val inner = Band(band.top + 18.dp.toPx(), band.bottom - 6.dp.toPx())
                    val paneTags = r.series.mapNotNull { s ->
                        if (s.quiet) return@mapNotNull null
                        val v = lastDefined(s, last) ?: return@mapNotNull null
                        val color = if (s.style == SeriesStyle.HISTOGRAM) tone(s.tones?.getOrNull(last) ?: s.tone, d.shift).copy(alpha = 1f) else tone(s.tone, d.shift)
                        Tag((inner.top + (maxV - v) / (maxV - minV) * inner.height).toFloat(), formatValue(v, r.format), color)
                    }
                    val paneTaken = drawTags(measurer, tagStyle, paneTags, plotW, size.width, band)
                    // Axis labels: the levels for bounded studies, else a few round numbers.
                    val labels = if (r.levels.isNotEmpty()) r.levels.map { it.value } else niceTicks(minV, maxV, 3)
                    for (v in labels) {
                        val y = (inner.top + (maxV - v) / (maxV - minV) * inner.height).toFloat()
                        if (y < inner.top - 2 || y > inner.bottom + 2 || paneTaken.any { abs(it - y) < tagH }) continue
                        axisLabel(measurer, axisValue(v, r.format), axisStyle, plotW, y)
                    }
                }

                // ---- date axis ----
                for ((i, label) in dateTicks) {
                    val m = measurer.measure(label, axisStyle)
                    val x = (xAt(i.toFloat()) - m.size.width / 2f).coerceIn(0f, plotW - m.size.width)
                    drawText(m, topLeft = Offset(x, dateTop + (dateH - m.size.height) / 2f))
                }

                // ---- crosshair ----
                cross?.let { c ->
                    val x = xAt(focus.toFloat())
                    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 5f))
                    drawLine(text.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, dateTop), 1f, pathEffect = dash)
                    if (c.y < dateTop) drawLine(text.copy(alpha = 0.5f), Offset(0f, c.y), Offset(plotW, c.y), 1f, pathEffect = dash)
                    // The value at the finger, on whichever scale it is over.
                    val label = when {
                        c.y < priceBand.bottom -> formatPrice(pTop - (c.y - priceBand.top) / priceBand.height * (pTop - pBottom))
                        else -> null
                    }
                    if (label != null) drawTags(measurer, tagStyle, listOf(Tag(c.y, label, text, solid = true)), plotW, size.width, priceBand, onColor = surface)
                    val date = Instant.ofEpochMilli(candles[focus].openTimeMillis).atZone(ZONE)
                    val dl = measurer.measure(if (intraday) DAY_MONTH.format(date) + " " + TIME.format(date) else DAY_MONTH_YEAR.format(date), tagStyle.copy(color = surface))
                    val bx = (x - dl.size.width / 2f - 6f).coerceIn(0f, plotW - dl.size.width - 12f)
                    drawRect(text, Offset(bx, dateTop + 2f), Size(dl.size.width + 12f, dateH - 4f))
                    drawText(dl, topLeft = Offset(bx + 6f, dateTop + (dateH - dl.size.height) / 2f))
                }
            }

            if (seen.isNotEmpty()) {
                val today = LocalDate.now(ZONE)
                Column(Modifier.onSizeChanged { notesH = it.height.toFloat() }.padding(start = 6.dp, end = 66.dp)) {
                    seen.forEach { Text(it.text(today), style = MaterialTheme.typography.labelSmall, color = text) }
                }
            }

            // ---- pane legends, as tappable text at the top of each pane ----
            panes.forEachIndexed { k, d ->
                Box(Modifier.offset(y = with(density) { (priceH + k * paneH).toDp() } + 2.dp).padding(start = 6.dp, end = 66.dp)) {
                    LegendRow(d, focus, onStudyClick) { t -> tone(t, d.shift) }
                }
            }
            if (back > 2f) {
                Text(
                    "»",
                    style = MaterialTheme.typography.titleMedium,
                    color = surface,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-70).dp, y = with(density) { (priceH).toDp() } - 34.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Accent)
                        .clickable { back = 0f }
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/**
 * Above the plot, so nothing sits on the candles: the bar under the crosshair (or the
 * newest), then every price-pane study with its values, wrapped onto as few lines as fit.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChartHeader(
    title: String,
    bar: Candle,
    prev: Candle?,
    studies: List<Drawn>,
    focus: Int,
    onStudyClick: (StudyInstance) -> Unit,
    tone: (Drawn, Int) -> Color,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    Column(Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = Chalk500, maxLines = 1, modifier = Modifier.weight(1f))
            if (prev != null) {
                val change = bar.close - prev.close
                Text(
                    "%+.2f  %+.2f%%".format(Locale.US, change, change / prev.close * 100),
                    style = NumStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                    color = if (change >= 0) QuoteUp else QuoteDown,
                    maxLines = 1,
                )
            }
        }
        Text(
            buildAnnotatedString {
                listOf("O" to bar.open, "H" to bar.high, "L" to bar.low, "C" to bar.close).forEachIndexed { k, (label, v) ->
                    if (k > 0) append("   ")
                    withStyle(SpanStyle(color = Chalk500)) { append(label); append(' ') }
                    append(formatPrice(v))
                }
            },
            style = NumStyle.copy(fontSize = 11.sp),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 1.dp),
        )
        if (studies.isNotEmpty()) {
            FlowRow(
                Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                studies.forEach { d -> LegendRow(d, focus, onStudyClick, wash = false) { t -> tone(d, t) } }
            }
        }
    }
}

@Composable
private fun LegendRow(d: Drawn, focus: Int, onClick: (StudyInstance) -> Unit, wash: Boolean = true, color: (Int) -> Color) {
    Row(
        Modifier
            .clip(RoundedCornerShape(4.dp))
            // A wash behind the text, so a legend over a line stays readable.
            .background(if (wash) MaterialTheme.colorScheme.surface.copy(alpha = 0.72f) else Color.Transparent)
            .clickable { onClick(d.instance) }
            .padding(horizontal = 2.dp, vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The swatch ties the name to its line now that the values sit off the chart.
        // The first series with a value here: SuperTrend's swatch turns with its line.
        val first = d.result.series.firstOrNull { !it.quiet && it.values.getOrNull(focus - it.offset) != null }
            ?: d.result.series.firstOrNull { !it.quiet }
        if (first != null) {
            val t = if (first.style == SeriesStyle.HISTOGRAM) first.tones?.getOrNull(focus) ?: first.tone else first.tone
            Box(Modifier.size(width = 10.dp, height = 3.dp).clip(RoundedCornerShape(2.dp)).background(color(t).copy(alpha = 1f)))
        }
        Text(d.title, style = MaterialTheme.typography.labelSmall, color = Chalk500, maxLines = 1)
        d.result.series.filterNot { it.quiet }.forEach { s ->
            val v = s.values.getOrNull(focus - s.offset) ?: return@forEach
            val t = if (s.style == SeriesStyle.HISTOGRAM) s.tones?.getOrNull(focus) ?: s.tone else s.tone
            Text(formatValue(v, d.result.format), style = NumStyle.copy(fontSize = 10.sp), color = color(t).copy(alpha = 1f), maxLines = 1)
        }
    }
}

/** TradingView-like line colours, readable on both themes. */
@Composable
private fun studyPalette(): List<Color> {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    return if (dark) {
        listOf(Color(0xFF2962FF), Color(0xFFFF9800), Color(0xFF9575CD), Color(0xFF26C6DA), Color(0xFFEC407A), Color(0xFFBCAAA4), Color(0xFF66BB6A), Color(0xFFFFCA28))
    } else {
        listOf(Color(0xFF2962FF), Color(0xFFEF6C00), Color(0xFF7E57C2), Color(0xFF00838F), Color(0xFFD81B60), Color(0xFF6D4C41), Color(0xFF2E7D32), Color(0xFFF9A825))
    }
}

private const val MIN_BARS = 10

private fun markColor(m: ChartMark, up: Color, down: Color, entry: Color): Color = when (m.kind) {
    ChartMark.Kind.ENTRY -> entry
    ChartMark.Kind.STOP -> down
    ChartMark.Kind.TARGET -> up
}

/** [p], which sits on bar [bar], moved [by] pixels: whole bars sideways, any price up or down. */
private fun shifted(p: ChartPoint, by: Offset, candles: List<Candle>, bar: Int, slot: Float, scale: DoubleArray, priceH: Float) = ChartPoint(
    candles[(bar + (by.x / slot).roundToInt()).coerceIn(0, candles.lastIndex)].openTimeMillis,
    p.price - by.y / priceH * (scale[0] - scale[1]),
)

/** A ray through [a] and [b], from the earlier one to the [right] edge; straight up and down it is just the two points. */
private fun ray(a: Offset, b: Offset, right: Float): Pair<Offset, Offset> {
    val (from, to) = if (a.x <= b.x) a to b else b to a
    if (to.x - from.x < 1f || to.x >= right) return from to to
    return from to from + (to - from) * ((right - from.x) / (to.x - from.x))
}

/** How far [at] is from a drawing with ends [a] and [b]; a retracement counts by its nearest level, a box by its nearest side. */
private fun distanceToLine(at: Offset, d: ChartDrawing, a: Offset, b: Offset, y: (Double) -> Float, right: Float): Float = when (d.shape) {
    DrawingShape.LINE -> distanceToSegment(at, a, b)
    DrawingShape.RAY -> ray(a, b, right).let { (from, to) -> distanceToSegment(at, from, to) }
    DrawingShape.FIB -> d.fibLevels().minOf { (_, price) -> distanceToSegment(at, Offset(min(a.x, b.x), y(price)), Offset(right, y(price))) }
    DrawingShape.BOX -> {
        val corners = listOf(a, Offset(b.x, a.y), b, Offset(a.x, b.y))
        corners.indices.minOf { distanceToSegment(at, corners[it], corners[(it + 1) % 4]) }
    }
}

private fun distanceToSegment(p: Offset, a: Offset, b: Offset): Float {
    val ab = b - a
    val len = ab.getDistanceSquared()
    val t = if (len == 0f) 0f else (((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) / len).coerceIn(0f, 1f)
    return (p - (a + ab * t)).getDistance()
}

private fun lastDefined(s: StudySeries, last: Int): Double? {
    for (i in (last - s.offset) downTo max(0, last - s.offset - 3)) s.values.getOrNull(i)?.let { return it }
    return null
}

private fun DrawScope.drawCandlesIn(
    candles: List<Candle>, first: Int, last: Int, slot: Float,
    x: (Float) -> Float, y: (Double) -> Float, up: Color, down: Color,
    type: ChartType, lineColor: Color,
) {
    if (last < first) return
    val asLine = type == ChartType.LINE || type == ChartType.AREA || type == ChartType.STEP || type == ChartType.BASELINE
    if (slot < 2.5f || asLine) {
        val path = Path()
        for (i in first..last) {
            val px = x(i.toFloat()); val py = y(candles[i].close)
            if (i > first && type == ChartType.STEP) path.lineTo(px, y(candles[i - 1].close))
            if (i == first) path.moveTo(px, py) else path.lineTo(px, py)
        }
        if (type == ChartType.BASELINE) {
            // Green above the first close on screen, red below it.
            val base = y(candles[first].close)
            drawLine(lineColor.copy(alpha = 0.5f), Offset(0f, base), Offset(size.width, base), 1f)
            val fill = Path().apply { addPath(path); lineTo(x(last.toFloat()), base); lineTo(x(first.toFloat()), base); close() }
            for ((color, top, bottom) in listOf(Triple(up, 0f, base), Triple(down, base, size.height))) {
                clipRect(0f, top.coerceIn(0f, size.height), size.width, bottom.coerceIn(0f, size.height)) {
                    drawPath(fill, color.copy(alpha = 0.12f))
                    drawPath(path, color, style = Stroke(1.5.dp.toPx()))
                }
            }
            return
        }
        val color = if (asLine) lineColor else if (candles[last].close >= candles[first].close) up else down
        drawPath(path, color, style = Stroke(if (asLine) 1.5.dp.toPx() else 1.5f))
        if (type == ChartType.AREA) {
            path.lineTo(x(last.toFloat()), size.height)
            path.lineTo(x(first.toFloat()), size.height)
            path.close()
            drawPath(path, lineColor.copy(alpha = 0.12f))
        }
        return
    }
    val body = (slot * 0.7f).coerceAtLeast(1f)
    for (i in first..last) {
        val c = candles[i]
        val color = if (c.close >= c.open) up else down
        val cx = x(i.toFloat())
        val wick = max(1f, slot * 0.1f)
        val top = min(y(c.open), y(c.close))
        if (type == ChartType.BARS || type == ChartType.HLC) {
            drawLine(color, Offset(cx, y(c.high)), Offset(cx, y(c.low)), wick)
            if (type == ChartType.BARS) drawLine(color, Offset(cx - body / 2f, y(c.open)), Offset(cx, y(c.open)), wick)
            drawLine(color, Offset(cx, y(c.close)), Offset(cx + body / 2f, y(c.close)), wick)
            continue
        }
        if (type == ChartType.HOLLOW && c.close >= c.open) {
            val bottom = max(y(c.open), y(c.close))
            drawLine(color, Offset(cx, y(c.high)), Offset(cx, top), wick)
            drawLine(color, Offset(cx, bottom), Offset(cx, y(c.low)), wick)
            drawRect(color, Offset(cx - body / 2f, top), Size(body, (bottom - top).coerceAtLeast(1f)), style = Stroke(wick))
            continue
        }
        drawLine(color, Offset(cx, y(c.high)), Offset(cx, y(c.low)), wick)
        drawRect(color, Offset(cx - body / 2f, top), Size(body, abs(y(c.close) - y(c.open)).coerceAtLeast(1f)))
    }
}

private fun DrawScope.drawSeries(
    s: StudySeries, first: Int, last: Int, slot: Float,
    x: (Float) -> Float, y: (Double) -> Float, color: Color,
) {
    val from = (first - 1).coerceAtLeast(0)
    val to = last + s.offset
    when (s.style) {
        SeriesStyle.DOTS -> for (i in from..to) {
            val v = s.values.getOrNull(i - s.offset) ?: continue
            drawCircle(color, max(1.5f, min(slot * 0.25f, s.width * 1.6f)), Offset(x(i.toFloat()), y(v)))
        }
        SeriesStyle.HISTOGRAM -> Unit
        else -> {
            val path = Path()
            var open = false
            var prevY = 0f
            for (i in from..to) {
                val v = s.values.getOrNull(i - s.offset)
                if (v == null) {
                    if (s.style != SeriesStyle.CONNECT_GAPS) open = false
                    continue
                }
                val px = x(i.toFloat()); val py = y(v)
                if (!open) {
                    path.moveTo(px, py); open = true
                } else if (s.style == SeriesStyle.STEP) {
                    path.lineTo(px, prevY); path.lineTo(px, py)
                } else {
                    path.lineTo(px, py)
                }
                prevY = py
            }
            drawPath(path, color, style = Stroke(s.width.dp.toPx() * 0.75f))
        }
    }
}

private fun DrawScope.drawHistogram(
    s: StudySeries, first: Int, last: Int, slot: Float,
    x: (Float) -> Float, y: (Double) -> Float, zero: Float, tone: (Int) -> Color,
) {
    val w = (slot * 0.7f).coerceAtLeast(1f)
    for (i in first..last) {
        val v = s.values.getOrNull(i) ?: continue
        val top = min(y(v), zero)
        drawRect(tone(s.tones?.getOrNull(i) ?: s.tone), Offset(x(i.toFloat()) - w / 2f, top), Size(w, abs(y(v) - zero).coerceAtLeast(1f)))
    }
}

/** Shade between two series bar by bar, coloured by which is on top. */
private fun DrawScope.drawFill(
    a: StudySeries, b: StudySeries, first: Int, last: Int,
    x: (Float) -> Float, y: (Double) -> Float, above: Color, below: Color,
) {
    val from = (first - 1).coerceAtLeast(0)
    for (i in from until last + max(a.offset, b.offset)) {
        val a0 = a.values.getOrNull(i - a.offset); val a1 = a.values.getOrNull(i + 1 - a.offset)
        val b0 = b.values.getOrNull(i - b.offset); val b1 = b.values.getOrNull(i + 1 - b.offset)
        if (a0 == null || a1 == null || b0 == null || b1 == null) continue
        val x0 = x(i.toFloat()); val x1 = x((i + 1).toFloat())
        val path = Path().apply {
            moveTo(x0, y(a0)); lineTo(x1, y(a1)); lineTo(x1, y(b1)); lineTo(x0, y(b0)); close()
        }
        drawPath(path, (if (a0 + a1 >= b0 + b1) above else below).copy(alpha = 0.06f))
    }
}

private fun DrawScope.axisLabel(measurer: TextMeasurer, text: String, style: TextStyle, plotW: Float, y: Float) {
    val m = measurer.measure(text, style)
    drawText(m, topLeft = Offset(plotW + 6f, y - m.size.height / 2f))
}

/**
 * Value tags on the right scale, nudged apart so none hides another. A solid tag is a
 * filled chip; the rest are tinted, so the last price stands out of a stack of studies.
 * Returns where each tag landed, so axis labels can step out of their way.
 */
private fun DrawScope.drawTags(
    measurer: TextMeasurer, style: TextStyle, tags: List<Tag>,
    plotW: Float, width: Float, band: Band, onColor: Color? = null,
): List<Float> {
    if (tags.isEmpty()) return emptyList()
    val h = measurer.measure("0", style).size.height + 4f
    val placed = tags.sortedBy { it.y }.map { it.y.coerceIn(band.top + h / 2, band.bottom - h / 2) to it }.toMutableList()
    for (k in 1 until placed.size) {
        if (placed[k].first - placed[k - 1].first < h) placed[k] = (placed[k - 1].first + h) to placed[k].second
    }
    val overflow = (placed.lastOrNull()?.first ?: 0f) + h / 2 - band.bottom
    if (overflow > 0) for (k in placed.indices) placed[k] = (placed[k].first - overflow) to placed[k].second
    for ((y, tag) in placed) {
        val fg = when {
            !tag.solid -> tag.color
            onColor != null -> onColor
            tag.color.luminance() > 0.55f -> Color.Black
            else -> Color.White
        }
        val m = measurer.measure(tag.label, style.copy(color = fg))
        val w = min(width - plotW - 2f, m.size.width + 10f)
        val radius = androidx.compose.ui.geometry.CornerRadius(4f, 4f)
        if (tag.solid) {
            drawRoundRect(tag.color, Offset(plotW + 1f, y - h / 2), Size(w, h), radius)
        } else {
            drawRoundRect(tag.color.copy(alpha = 0.13f), Offset(plotW + 1f, y - h / 2), Size(w, h), radius)
        }
        drawText(m, topLeft = Offset(plotW + 6f, y - m.size.height / 2f))
    }
    return placed.map { it.first }
}

/** Level labels on an oscillator's scale: 70, not 70.00. */
private fun axisValue(v: Double, format: ValueFormat): String =
    if (format == ValueFormat.NUMBER && v == Math.rint(v) && abs(v) < 1e6) "%.0f".format(Locale.US, v) else formatValue(v, format)

/** Round numbers between [lo] and [hi], about [count] of them. */
internal fun niceTicks(lo: Double, hi: Double, count: Int): List<Double> {
    if (!(hi > lo)) return emptyList()
    val raw = (hi - lo) / count
    val mag = 10.0.pow(floor(log10(raw)))
    val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * mag }.first { it >= raw }
    val start = ceil(lo / step) * step
    return generateSequence(start) { it + step }.takeWhile { it <= hi }.toList()
}

/** Month starts (the year in January) on daily bars, sessions and hours intraday, thinned to fit. */
private fun dateTicks(
    candles: List<Candle>, first: Int, last: Int, intraday: Boolean,
    slot: Float, minGap: Float, x: (Float) -> Float,
): List<Pair<Int, String>> {
    val majors = ArrayList<Pair<Int, String>>()
    val minors = ArrayList<Pair<Int, String>>()
    val weeks = ArrayList<Pair<Int, String>>()
    for (i in max(1, first)..last) {
        val d = Instant.ofEpochMilli(candles[i].openTimeMillis).atZone(ZONE)
        val p = Instant.ofEpochMilli(candles[i - 1].openTimeMillis).atZone(ZONE)
        if (intraday) {
            if (d.toLocalDate() != p.toLocalDate()) majors += i to DAY_MONTH.format(d)
            else if (d.hour != p.hour) minors += i to TIME.format(d.withMinute(0))
        } else {
            if (d.year != p.year) majors += i to d.year.toString()
            else if (d.monthValue != p.monthValue) majors += i to MONTH.format(d)
            else if (d.dayOfMonth >= 15 && p.dayOfMonth < 15) minors += i to d.dayOfMonth.toString()
            // A new week, for short ranges where months alone leave the axis bare.
            else if (d.dayOfWeek < p.dayOfWeek) weeks += i to d.dayOfMonth.toString()
        }
    }
    val kept = ArrayList<Pair<Int, String>>()
    for (t in majors + minors + weeks) {
        if (kept.none { abs(x(it.first.toFloat()) - x(t.first.toFloat())) < minGap }) kept += t
    }
    return kept.sortedBy { it.first }
}

internal fun formatValue(v: Double, format: ValueFormat): String = when (format) {
    ValueFormat.PRICE -> formatPrice(v)
    ValueFormat.VOLUME -> (if (v < 0) "−" else "") + formatVolume(abs(v))
    ValueFormat.PERCENT -> "%.2f%%".format(Locale.US, v)
    ValueFormat.NUMBER -> when {
        abs(v) >= 1000 -> "%,.0f".format(Locale.US, v)
        abs(v) >= 1 -> "%.2f".format(Locale.US, v)
        else -> "%.3f".format(Locale.US, v)
    }
}
