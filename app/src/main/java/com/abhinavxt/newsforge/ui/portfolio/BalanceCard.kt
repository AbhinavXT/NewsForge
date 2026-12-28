package com.abhinavxt.newsforge.ui.portfolio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.portfolio.Balance
import com.abhinavxt.newsforge.core.portfolio.BalanceLimits
import com.abhinavxt.newsforge.core.portfolio.Breach
import com.abhinavxt.newsforge.core.portfolio.BreachKind
import com.abhinavxt.newsforge.core.portfolio.Portfolio
import com.abhinavxt.newsforge.core.tag.Sector
import com.abhinavxt.newsforge.data.IndexWeights
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.NfBottomSheet
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val AS_OF = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
private const val STOCKS_SHOWN = 10

private fun share(v: Double) = String.format(Locale.US, "%.1f%%", v * 100)
private fun limit(v: Double) = String.format(Locale.US, "%.0f%%", v * 100)

/** What [BalanceCard] shows. [index] is null while [indexLoading], or when there are no weights to show. */
data class BalanceView(
    val balance: Balance,
    val index: IndexWeights?,
    val limits: BalanceLimits,
    val atCost: List<String>,
    val indexLoading: Boolean,
)

/**
 * The balance of the [held] (shares, cost a share) at [prices]. Kept by the screen, not the list
 * item, so scrolling the card off does not read it all again. Null until sectors and limits are in.
 */
@Composable
fun rememberBalance(app: AppContainer, held: Map<String, Pair<Double, Double?>>, prices: Map<String, Double>, reload: Int): BalanceView? {
    val limits by app.balancePreferences.limits.collectAsStateWithLifecycle(initialValue = null)
    var index by remember { mutableStateOf<IndexWeights?>(null) }
    var loaded by remember { mutableStateOf<Pair<IndexWeights?, Map<String, Sector>>?>(null) }
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(reload) {
        asked = false
        index = app.indexWeightsRepository.nifty50()
        asked = true
    }
    LaunchedEffect(held.keys, index) {
        val read = index
        loaded = read to app.holdingSectors.of(held.keys + read?.weights?.keys.orEmpty())
    }
    val (read, sectors) = loaded ?: return null
    val set = limits ?: return null
    // Weights just read are still loading until the sectors of their stocks are in.
    val loading = read == null && (!asked || index != null)
    return remember(held, prices, read, sectors, set, loading) {
        val weighed = Balance.weighed(held, prices)
        BalanceView(Balance.of(weighed.values, sectors::get, read?.weights.orEmpty(), set), read, set, weighed.atCost, loading)
    }
}

/** How spread out the holdings are: by stock, by sector and against the Nifty 50. */
@Composable
fun BalanceCard(view: BalanceView, onLimits: (BalanceLimits) -> Unit, onOpenSymbol: (String) -> Unit) {
    val (b, index, limits, atCost, indexLoading) = view
    var editing by rememberSaveable { mutableStateOf(false) }
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        if (b.stocks.isEmpty()) {
            Note("No holding has a price or a cost, so there is nothing to weigh.", top = 0)
        } else {
            val top3Over = b.breaches.any { it.kind == BreachKind.TOP3 }
            // Three or fewer are the top three, so there is nothing to check.
            val top3Checked = b.stocks.size > 3
            val largest = b.stocks.first()
            val largestOver = b.breaches.any { it.kind == BreachKind.STOCK && it.name == largest.name }
            StatStrip(
                listOfNotNull(
                    Stat(
                        "Weighed",
                        b.stocks.size.toString(),
                        caption = listOfNotNull(
                            atCost.size.takeIf { it > 0 }?.let { "$it at cost" },
                            b.unpriced.size.takeIf { it > 0 }?.let { "$it left out" },
                        ).joinToString(" · ").ifEmpty { null },
                    ),
                    Stat("Largest", largest.name, caption = share(largest.share) + if (largestOver) " · over" else "", color = if (largestOver) CatPolicy else null),
                    b.top3Share?.let {
                        val caption = when {
                            !top3Checked -> "not checked"
                            top3Over -> "over limit"
                            else -> null
                        }
                        Stat("Top three", share(it), caption = caption, color = if (top3Over) CatPolicy else null)
                    },
                    Portfolio.effectivePositions(b.stocks)?.let { Stat("Behaves like", String.format(Locale.US, "%.1f equal", it), caption = "positions") },
                    Stat(
                        "Nifty 50 overlap",
                        b.overlap?.let(::share) ?: if (indexLoading) "Loading…" else "Not known",
                        caption = b.overlap?.let { index?.let { i -> "read ${AS_OF.format(i.asOf)}" } },
                    ),
                ),
            )
            if (index == null) {
                Note(if (indexLoading) "Reading the Nifty 50's weights…" else "Nifty 50 weights are not known yet. Pull down to try again later.")
            }
        }
        if (atCost.isNotEmpty()) Note("No price yet, valued at cost: ${atCost.joinToString()}.")
        if (b.unpriced.isNotEmpty()) Note("Left out, no price or cost: ${b.unpriced.joinToString()}.")

        if (b.stocks.isNotEmpty()) {
            if (b.breaches.isEmpty()) {
                val top3 = if (b.stocks.size > 3) ", ${limit(limits.top3)} top three" else ""
                Note("Nothing is over your limits: ${limit(limits.stock)} a stock, ${limit(limits.sector)} a sector$top3.")
            } else {
                for (breach in b.breaches) {
                    Text(flag(breach), style = MaterialTheme.typography.bodySmall, color = CatPolicy, modifier = Modifier.padding(top = 6.dp))
                }
            }

            if (b.stocks.size <= 3) Note("The top-three check needs more than three holdings.")

            Heading("Stocks")
            for (w in b.stocks.take(STOCKS_SHOWN)) {
                val over = b.breaches.any { it.kind == BreachKind.STOCK && it.name == w.name }
                Column(
                    Modifier.fillMaxWidth().clickable(onClickLabel = "Open ${w.name}", role = Role.Button) { onOpenSymbol(w.name) }.heightIn(min = 36.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    WeightBar(w.name, w.share, limits.stock, over, "${w.name}, ${share(w.share)}" + if (over) ", over your limit" else "")
                }
            }
            if (b.stocks.size > STOCKS_SHOWN) Note("${b.stocks.size - STOCKS_SHOWN} smaller holdings not shown.", top = 2)

            Heading("Sectors")
            if (index != null) Note("Thin bars are the Nifty 50.", top = 2)
            val (mine, notHeld) = b.sectors.partition { it.mine > 0 }
            for (s in mine) {
                val name = s.name
                val over = b.breaches.any { it.kind == BreachKind.SECTOR && it.name == s.name }
                val nifty = s.nifty?.let { "Nifty 50 ${share(it)}" }
                WeightBar(
                    name, s.mine, limits.sector.takeIf { s.name != Balance.NOT_CLASSIFIED }, over,
                    "$name, ${share(s.mine)} of your holdings" + (nifty?.let { ", $it" } ?: "") + if (over) ", over your limit" else "",
                    index = s.nifty,
                )
            }
            val missing = notHeld.filter { (it.nifty ?: 0.0) >= 0.0005 }
            if (missing.isNotEmpty()) Note("In the Nifty 50 but not held: ${missing.joinToString { "${it.name} ${share(it.nifty!!)}" }}.")
            Note(
                (if (index != null) "Overlap is the weight held in common with it, stock by stock. " else "") +
                    "The upright mark is your limit.",
            )
        }
        TextButton(onClick = { editing = true }) { Text("Change limits") }
    }
    if (editing) LimitsSheet(limits, onLimits) { editing = false }
}

private fun flag(b: Breach) = when (b.kind) {
    BreachKind.STOCK -> "Over limit: ${b.name} is ${share(b.share)} of your holdings (limit ${limit(b.limit)} a stock)."
    BreachKind.SECTOR -> "Over limit: ${b.name} is ${share(b.share)} of your holdings (limit ${limit(b.limit)} a sector)."
    BreachKind.TOP3 -> "Over limit: your three largest, ${b.name}, are ${share(b.share)} together (limit ${limit(b.limit)})."
}

/** A share as a bar, with the limit marked on it and the index's share under it. Read as [said]. */
@Composable
private fun WeightBar(name: String, mine: Double, mark: Double?, over: Boolean, said: String, index: Double? = null) {
    val fill = if (over) CatPolicy else Accent
    val track = Hairline
    val faint = Chalk500
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clearAndSetSemantics { contentDescription = said },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.bodySmall, maxLines = 2, modifier = Modifier.width(104.dp).padding(end = 6.dp))
        Column(Modifier.weight(1f)) {
            Bar(mine, fill, track, 8, mark, faint)
            if (index != null) Bar(index, faint, Color.Transparent, 3, null, faint)
        }
        Column(Modifier.width(56.dp).padding(start = 6.dp), horizontalAlignment = Alignment.End) {
            Text(share(mine), style = NumStyle, color = if (over) CatPolicy else Color.Unspecified)
            if (index != null) Text(share(index), style = MaterialTheme.typography.labelSmall, color = faint)
        }
    }
}

@Composable
private fun Bar(value: Double, fill: Color, track: Color, height: Int, mark: Double?, markColor: Color) {
    Canvas(Modifier.fillMaxWidth().padding(vertical = 1.dp).height(height.dp)) {
        drawRect(track, size = size)
        drawRect(fill, size = Size((value.coerceIn(0.0, 1.0) * size.width).toFloat(), size.height))
        if (mark != null) {
            val w = 2.dp.toPx()
            drawRect(markColor, topLeft = Offset((mark * size.width).toFloat().coerceAtMost(size.width - w), -w), size = Size(w, size.height + 2 * w))
        }
    }
}

@Composable
private fun Heading(text: String) = Text(
    text, style = MaterialTheme.typography.labelMedium, color = Chalk500,
    modifier = Modifier.padding(top = 10.dp).semantics { heading() },
)

@Composable
private fun Note(text: String, top: Int = 8) =
    Text(text, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = top.dp))

@Composable
private fun LimitsSheet(limits: BalanceLimits, onLimits: (BalanceLimits) -> Unit, onDismiss: () -> Unit) {
    NfBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = ScreenGutter, end = ScreenGutter, bottom = 24.dp)) {
            Text("Limits", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Note("The most you want in one place. Anything above is flagged.", top = 4)
            LimitSlider("One stock", limits.stock) { onLimits(limits.copy(stock = it)) }
            LimitSlider("One sector", limits.sector) { onLimits(limits.copy(sector = it)) }
            LimitSlider("Three largest stocks", limits.top3) { onLimits(limits.copy(top3 = it)) }
            TextButton(onClick = { onLimits(BalanceLimits()) }, enabled = limits != BalanceLimits()) { Text("Reset to 20%, 40% and 60%") }
        }
    }
}

/** 5% to 100% in steps of 5, saved when the finger lifts. */
@Composable
private fun LimitSlider(label: String, value: Double, onSet: (Double) -> Unit) {
    // Follows the saved value, so that a reset moves the thumb.
    var percent by remember(value) { mutableFloatStateOf((value * 100).toFloat()) }
    fun stepped() = (percent / 5).roundToInt() * 5
    Column(Modifier.padding(top = 12.dp)) {
        Text("$label: ${stepped()}%", style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = percent,
            onValueChange = { percent = it },
            onValueChangeFinished = { onSet(stepped() / 100.0) },
            valueRange = 5f..100f,
            steps = 18,
            // The default unfilled track is a colour the app's theme does not use.
            colors = SliderDefaults.colors(inactiveTrackColor = Hairline, activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
            modifier = Modifier.semantics {
                contentDescription = "$label limit"
                stateDescription = "${stepped()} percent"
            },
        )
    }
}
