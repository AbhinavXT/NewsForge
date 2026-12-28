package com.abhinavxt.newsforge.ui.research

import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.market.DeliveryHistory
import com.abhinavxt.newsforge.core.market.RelativeStrength
import com.abhinavxt.newsforge.core.market.Strength
import com.abhinavxt.newsforge.core.quote.BarSource
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.PeRange
import com.abhinavxt.newsforge.core.research.Valuations
import com.abhinavxt.newsforge.core.ta.Confluence
import com.abhinavxt.newsforge.data.LongBars
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.util.Locale

private data class Trends(val strength: Strength? = null, val frames: Confluence? = null, val delivery: List<DeliveryDay> = emptyList())

private suspend fun <T> quietly(block: suspend () -> T): T? = try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

/** What the company is worth, how sound it is, and whether the price, the Nifty and delivery agree. */
@Composable
fun StockInsights(symbol: String, f: Fundamentals?, app: AppContainer) {
    val trends by produceState(Trends(), symbol) {
        val candles = app.candleRepository
        val daily = quietly { candles.dailyBars(symbol) }.orEmpty()
        value = Trends(
            strength = quietly { RelativeStrength.of(daily, app.factsRepository.nifty()) },
            frames = quietly { Confluence.of(candles.series(symbol, CandleInterval.FIVE_MINUTE, candles.keepMillis(CandleInterval.FIVE_MINUTE)).first(), daily) },
        )
        value = value.copy(delivery = quietly { app.deliveryRepository.history(symbol) }.orEmpty())
    }
    // Several years of prices, so they are asked for only when there are accounts to set beside them. Null while they are read.
    val history by produceState<LongBars?>(null, symbol, f) {
        value = if (f == null) null else quietly { app.strategyRepository.longHistory(symbol) } ?: LongBars(emptyList(), BarSource.UNKNOWN)
    }
    val bars = history?.bars
    val pe = remember(f, bars) { f?.let { accounts -> bars?.let { Valuations.peRange(accounts, Valuations.monthEnds(it)) } } }
    Column {
        TrendCard(trends)
        if (f != null) {
            ValuationCard(f)
            ForecastCard(f, pe, app.forecastRepository)
            pe?.let { PeHistoryCard(it) }
            QualityCard(f)
            HistoryCharts(symbol, f, history, app)
        }
    }
}

@Composable
private fun TrendCard(t: Trends) {
    if (t.strength == null && t.frames == null && t.delivery.isEmpty()) return
    SectionTitle("Is everything agreeing?")
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        t.frames?.let { c ->
            KeyValue("Timeframes", "${c.verdict} (%+.0f)".format(Locale.US, c.percent), valueColor = tone(c.percent, 35.0))
            c.frames.forEach { fr ->
                KeyValue("  ${fr.frame.label}", (if (fr.score > 0.15) "up" else if (fr.score < -0.15) "down" else "flat") + (fr.adx?.let { if (it < 20) ", no real trend" else "" } ?: ""), valueColor = tone(fr.score, 0.15))
            }
            if (c.frames.size == 1) Text("Shorter timeframes need a few days of five-minute prices, which the phone collects for stocks you follow.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
        t.strength?.let { s ->
            listOf("3 months" to s.threeMonths, "6 months" to s.sixMonths, "A year" to s.year).forEach { (label, v) ->
                v?.let { KeyValue("Against the Nifty, $label".replace(", A", ", a"), "%+.1f points".format(Locale.US, it), valueColor = tone(it, 0.0)) }
            }
        }
        t.delivery.takeIf { it.isNotEmpty() }?.let { days ->
            val last = days.last()
            KeyValue("Taken home on ${last.day.dayOfMonth}/${last.day.monthValue}", "%.0f%% of shares traded".format(Locale.US, last.percent))
            DeliveryHistory.spike("", days)?.let { s ->
                KeyValue("Usual", "%.0f%%".format(Locale.US, s.usualPercent))
                Text(
                    "%.1f times the usual number of shares taken home.".format(Locale.US, s.times) + if (s.times >= DeliveryHistory.SPIKE) " ${s.read}" else "",
                    style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun ValuationCard(f: Fundamentals) {
    var growthText by rememberSaveable(f.symbol) { mutableStateOf("") }
    var requiredText by rememberSaveable(f.symbol) { mutableStateOf("") }
    // Past these the sums stop meaning anything: a return must beat the 5% growth assumed for ever after.
    val growth = growthText.toDoubleOrNull()?.takeIf { it in 0.0..40.0 }
    val required = requiredText.toDoubleOrNull()?.takeIf { it in 8.0..30.0 }
    val v = remember(f, growth, required) { Valuations.of(f, growth?.div(100), required?.div(100)) } ?: return
    var guesses by rememberSaveable { mutableStateOf(false) }
    fun rs(x: Double) = "₹%,.0f".format(Locale.US, x)
    SectionTitle("What is it worth?")
    Column(Modifier.padding(horizontal = ScreenGutter), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StatStrip(
            listOfNotNull(
                Stat("Fair value", rs(v.fair), caption = v.verdict, color = tone(v.marginPercent, 0.0)),
                v.bear?.let { Stat("Bad case", rs(it)) },
                v.bull?.let { Stat("Good case", rs(it)) },
            ),
        )
        NfCard {
            KeyValue("Price now", rs(v.price))
            v.models.forEach { (name, x) -> KeyValue(name, rs(x)) }
            v.impliedGrowth?.let { g ->
                KeyValue("Growth the price needs, 10 years", "%.0f%% a year".format(Locale.US, g * 100), valueColor = if (g > v.growth + 0.03) QuoteDown else if (g < v.growth) QuoteUp else MaterialTheme.colorScheme.onSurface)
                Text(v.growthNote, style = MaterialTheme.typography.bodySmall)
            }
            KeyValue("Return asked for", "%.1f%% a year".format(Locale.US, v.required * 100))
            TextButton(onClick = { guesses = !guesses }) { Text(if (guesses) "Hide other guesses" else "Try other guesses") }
            if (guesses) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PercentField("Growth % a year", growthText, growthText.isNotBlank() && growth == null, "0 to 40", Modifier.weight(1f)) { growthText = it }
                    PercentField("Return you want %", requiredText, requiredText.isNotBlank() && required == null, "8 to 30", Modifier.weight(1f)) { requiredText = it }
                }
                Row(Modifier.fillMaxWidth()) {
                    Cell("")
                    v.grid.requireds.forEach { Cell("%.1f%%".format(Locale.US, it * 100), head = true) }
                }
                v.grid.growths.forEachIndexed { i, g ->
                    Row(Modifier.fillMaxWidth()) {
                        Cell("%.0f%%".format(Locale.US, g * 100), head = true)
                        v.grid.fair[i].forEach { x -> Cell(x?.let(::rs) ?: "–", good = x?.let { it >= v.price }) }
                    }
                }
                Text("Down: growth a year. Across: the return you ask for. Green is above today's price.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
            }
            Text("A sum on past accounts, not a forecast. Loss-makers, banks and fast growers fit it badly.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun PeHistoryCard(p: PeRange) {
    fun x(v: Double) = "%.1f".format(Locale.US, v)
    val line = MaterialTheme.colorScheme.primary
    SectionTitle("Cheap or dear for itself?")
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        KeyValue("P/E now", "${x(p.now)}, ${p.read}", valueColor = tone(p.median * 100 / p.now - 100, 15.0))
        KeyValue("Usual (middle of ${p.years} years)", x(p.median))
        KeyValue("Lowest and highest", "${x(p.low)} to ${x(p.high)}")
        Text("It was cheaper than today in ${p.cheaperPercent}% of those months.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(vertical = 6.dp))
        val top = maxOf(p.high, p.now)
        val bottom = minOf(p.low, p.now)
        if (p.history.size > 1 && top > bottom) {
            Canvas(Modifier.fillMaxWidth().height(96.dp).semantics { contentDescription = "P/E from ${p.history.first().first} to ${p.history.last().first}, between ${x(p.low)} and ${x(p.high)}" }) {
                fun y(v: Double) = ((top - v) / (top - bottom) * size.height).toFloat()
                val path = Path()
                p.history.forEachIndexed { i, (_, v) -> (size.width * i / (p.history.size - 1)).let { if (i == 0) path.moveTo(it, y(v)) else path.lineTo(it, y(v)) } }
                drawLine(Chalk500, Offset(0f, y(p.median)), Offset(size.width, y(p.median)), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)))
                drawPath(path, line, style = Stroke(2.dp.toPx()))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (at in listOf(p.history.first().first, p.history.last().first)) Text("${at.monthValue}/${at.year}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
        }
        Text("Dashed line: the usual P/E. Profit between year-ends is estimated on a straight line. Cheap for itself can also mean the business has got worse.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun PercentField(label: String, value: String, bad: Boolean, range: String, modifier: Modifier, onChange: (String) -> Unit) = OutlinedTextField(
    value, { text -> onChange(text.filter { it.isDigit() || it == '.' }.take(5)) }, modifier, label = { Text(label, maxLines = 1) }, isError = bad, singleLine = true,
    supportingText = { Text(if (bad) "Between $range" else "Empty uses ours") },
    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
)

@Composable
private fun androidx.compose.foundation.layout.RowScope.Cell(text: String, head: Boolean = false, good: Boolean? = null) = Text(
    text, Modifier.weight(1f).padding(vertical = 3.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall,
    fontWeight = if (head) FontWeight.Bold else null, color = when (good) { true -> QuoteUp; false -> QuoteDown; null -> Chalk500 },
)

@Composable
private fun QualityCard(f: Fundamentals) {
    val q = remember(f) { Valuations.quality(f) } ?: return
    SectionTitle("Is the business sound?")
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        KeyValue("Health checks passed", "${q.fScore} of ${q.fChecked}", valueColor = if (q.fScore * 3 >= q.fChecked * 2) QuoteUp else if (q.fScore * 2 < q.fChecked) QuoteDown else MaterialTheme.colorScheme.onSurface)
        q.roicPercent?.let { KeyValue("Earned on all money in it", "%.1f%%".format(Locale.US, it)) }
        q.altmanZ?.let { KeyValue("Risk of going bust (Altman Z)", "%.1f".format(Locale.US, it) + (q.zone?.let { z -> ", $z" } ?: "")) }
        Text("The checks: profit, cash, rising profit, cash above profit, less debt, better use of assets, steady margins.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun tone(v: Double, flat: Double) = if (v > flat) QuoteUp else if (v < -flat) QuoteDown else MaterialTheme.colorScheme.onSurface
