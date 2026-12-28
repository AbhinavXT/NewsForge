package com.abhinavxt.newsforge.ui.symbol

import com.abhinavxt.newsforge.ui.components.KeyValue
import kotlinx.coroutines.delay
import com.abhinavxt.newsforge.core.kite.KiteCost
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.market.BuyerWarning
import com.abhinavxt.newsforge.core.plan.PaperPrefill
import com.abhinavxt.newsforge.core.plan.PlanInputs
import com.abhinavxt.newsforge.core.plan.PreTrade
import com.abhinavxt.newsforge.core.plan.StopBasis
import com.abhinavxt.newsforge.core.plan.TradePlan
import com.abhinavxt.newsforge.core.plan.TradePlans
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import com.abhinavxt.newsforge.ui.today.WarningPills
import java.util.Locale

/** The levels the planner can put a stop at, from the quote and the daily bars. */
data class PlannerLevels(
    val last: Double? = null,
    val vwap: Double? = null,
    val dayLow: Double? = null,
    val previousLow: Double? = null,
    val blockBottom: Double? = null,
    val atr: Double? = null,
    val deliveryPercent: Double? = null,
    /** Today's delivery so far, from the exchange's quote page. */
    val deliveryToday: Double? = null,
    val warnings: List<BuyerWarning> = emptyList(),
    /** In NSE's series BE. */
    val tradeToTrade: Boolean = false,
)

/**
 * Size a long from where it would be wrong: entry, stop, the rupees at risk, and out come
 * the quantity and the 1R–3R targets. "Log to journal" records a trade really placed, under a
 * setup name; "Paper trade this plan" carries it to the paper book.
 */
@Composable
fun TradePlannerCard(
    symbol: String,
    levels: PlannerLevels,
    riskRupees: Double,
    maxCapital: Double,
    onLog: (plan: TradePlan, setup: String, flags: Set<PreTrade>) -> Unit,
    onPaper: (PaperPrefill) -> Unit,
    /** What the checklist needs to know; asked for once a plan is on screen. */
    facts: suspend () -> PreTrade.Companion.Facts = { PreTrade.Companion.Facts() },
    /** What Zerodha would need for an order: money free now, then the cost by product. Null when not logged in. */
    zerodhaCost: suspend (buy: Boolean, quantity: Int, price: Double) -> Pair<Double?, Map<String, KiteCost>>? = { _, _, _ -> null },
    modifier: Modifier = Modifier,
) {
    var entryText by rememberSaveable(symbol) { mutableStateOf("") }
    var stopText by rememberSaveable(symbol) { mutableStateOf("") }
    var setup by rememberSaveable(symbol) { mutableStateOf("") }
    var chosen by rememberSaveable(symbol) { mutableStateOf<StopBasis?>(null) }
    var logged by rememberSaveable(symbol) { mutableStateOf(false) }

    // Fill the entry from the first price that arrives, once; after that it is the reader's.
    LaunchedEffect(symbol, levels.last) {
        if (entryText.isEmpty()) levels.last?.let { entryText = "%.2f".format(Locale.US, it) }
    }
    val entry = PaperPrefill.figure(entryText)
    fun stopFrom(selected: StopBasis): Double? = entry?.let {
        TradePlans.stopFor(selected, it, levels.vwap, levels.dayLow, levels.previousLow, levels.blockBottom, levels.atr)
    }
    // Until the reader picks, the day low, or the first level there is: without a live quote there is no day low.
    val basis = chosen ?: (listOf(StopBasis.DAY_LOW) + StopBasis.entries).firstOrNull { it != StopBasis.CUSTOM && stopFrom(it) != null } ?: StopBasis.CUSTOM
    val suggested = if (basis == StopBasis.CUSTOM) null else stopFrom(basis)
    // The level can arrive after the price does.
    LaunchedEffect(entry, basis, suggested) {
        suggested?.let { stopText = "%.2f".format(Locale.US, it) }
    }
    var sharesText by rememberSaveable(symbol) { mutableStateOf("") }
    val sized = entry?.let { e ->
        PaperPrefill.figure(stopText)?.let { s ->
            TradePlans.plan(PlanInputs(e, s, riskRupees, maxCapital.takeIf { it > 0 }, levels.atr))
        }
    }

    // Blank takes the risk-sized number; anything typed is what gets logged.
    val shares = sharesText.toIntOrNull()
    val plan = if (sharesText.isBlank()) sized else sized?.withQuantity(shares ?: 0)

    var targetText by rememberSaveable(symbol) { mutableStateOf("") }
    val known by produceState<PreTrade.Companion.Facts?>(null, symbol, plan != null) { if (plan != null && value == null) value = facts() }
    val warnings = if (plan == null) emptyMap() else known?.let { PreTrade.check(plan, PaperPrefill.figure(targetText), it) }.orEmpty()

    NfCard(modifier = modifier.padding(horizontal = ScreenGutter, vertical = 6.dp), contentPadding = PaddingValues(14.dp)) {
        Eyebrow("Trade planner · risk ₹%,.0f".format(Locale.US, riskRupees))
        if (levels.warnings.isNotEmpty()) WarningPills(levels.warnings, Modifier.padding(top = 8.dp))
        if (levels.tradeToTrade) Text(
            "Trade-to-trade: shares bought must be taken into delivery; no intraday trading.",
            style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 8.dp),
        )
        listOfNotNull(
            levels.deliveryToday?.let { "Today %.0f%% delivered so far".format(Locale.US, it) },
            levels.deliveryPercent?.let { "last session %.0f%%".format(Locale.US, it) },
        ).takeIf { it.isNotEmpty() }?.joinToString(" · ")?.replaceFirstChar { it.uppercase() }?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = entryText,
                onValueChange = { entryText = it },
                label = { Text("Entry") },
                singleLine = true,
                isError = PaperPrefill.unreadable(entryText),
                supportingText = unreadableNote(entryText),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = stopText,
                onValueChange = {
                    stopText = it
                    chosen = StopBasis.CUSTOM
                },
                label = { Text("Stop") },
                singleLine = true,
                isError = PaperPrefill.unreadable(stopText),
                supportingText = unreadableNote(stopText),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
        }
        FlowRow(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (option in StopBasis.entries) {
                if (option != StopBasis.CUSTOM && stopFrom(option) == null) continue
                NfChip(option.label, selected = basis == option, onClick = { chosen = option })
            }
        }
        if (plan == null) {
            Text(
                "Enter a price and a stop below it.",
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            OutlinedTextField(
                value = sharesText,
                onValueChange = { sharesText = it.filter(Char::isDigit) },
                label = { Text("Number of shares (blank: ${sized?.quantity ?: 0} fits your risk)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            StatStrip(
                listOf(
                    Stat("Quantity", plan.quantity.toString(), caption = "₹%,.0f".format(Locale.US, plan.capital)),
                    Stat("At risk", "₹%,.0f".format(Locale.US, plan.riskRupees), caption = "%.2f/sh".format(Locale.US, plan.riskPerShare)),
                ),
                Modifier.padding(top = 10.dp),
            )
            StatStrip(
                plan.targets.take(3).mapIndexed { i, target -> Stat("${i + 1}R", "%,.2f".format(Locale.US, target), color = QuoteUp) },
                Modifier.padding(top = 6.dp),
            )
            if (!plan.long) Text(
                "Stop above entry: this is a short",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (plan.riskRupees > riskRupees * 1.001) {
                Text(
                    "Risks ₹%,.0f, more than your ₹%,.0f a trade.".format(Locale.US, plan.riskRupees, riskRupees),
                    style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (maxCapital > 0 && plan.capital > maxCapital) {
                Text(
                    "Uses ₹%,.0f, more than your ₹%,.0f limit.".format(Locale.US, plan.capital, maxCapital),
                    style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 4.dp),
                )
            }
            for (warning in plan.warnings) {
                Text(warning, style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 4.dp))
            }
            val cost by produceState<Pair<Double?, Map<String, KiteCost>>?>(null, symbol, plan.long, plan.quantity, plan.entry) {
                value = null
                // Waits for the typing to stop.
                delay(700)
                value = zerodhaCost(plan.long, plan.quantity, plan.entry)
            }
            cost?.let { (free, byProduct) -> ZerodhaCost(free, byProduct, plan) }
            Column(Modifier.padding(top = 8.dp)) {
                OutlinedTextField(
                    value = targetText,
                    onValueChange = { targetText = it },
                    label = { Text("Target (optional)") },
                    singleLine = true,
                    isError = PaperPrefill.unreadable(targetText),
                    supportingText = unreadableNote(targetText),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (known == null) Text("Checking results dates, the market, insiders and your other trades…", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(vertical = 6.dp))
                warnings.forEach { (flag, why) -> Text("${flag.label}. $why", style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 6.dp)) }
                if (warnings.isNotEmpty()) Text("Log it anyway and the journal will show what ignoring this costs you.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(vertical = 6.dp))
                OutlinedTextField(
                    value = setup,
                    onValueChange = { setup = it },
                    label = { Text("Setup (e.g. ORB, VCP)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            onLog(plan, setup.trim(), warnings.keys)
                            logged = true
                        },
                        enabled = plan.quantity > 0,
                    ) { Text(if (logged) "Logged. Log again" else "Log to journal") }
                    TextButton(
                        onClick = { onPaper(PaperPrefill.from(symbol, plan, PaperPrefill.figure(targetText), setup.trim())) },
                        // A target that cannot be read would be left behind without a word.
                        enabled = plan.quantity > 0 && !PaperPrefill.unreadable(targetText),
                    ) { Text("Paper trade this plan") }
                }
                Text("The journal is for trades you have really placed.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
        }
    }
}

private fun unreadableNote(typed: String): (@Composable () -> Unit)? =
    if (PaperPrefill.unreadable(typed)) ({ Text(PaperPrefill.UNREADABLE) }) else null

/** Whether the account can pay for this plan, kept or for the day only, and what the order itself costs. */
@Composable
private fun ZerodhaCost(free: Double?, byProduct: Map<String, KiteCost>, plan: TradePlan) = Column(Modifier.padding(top = 10.dp)) {
    Eyebrow("At Zerodha" + (free?.let { " · ₹%,.0f free".format(Locale.US, it) } ?: ""))
    for ((product, cost) in byProduct) {
        val short = free != null && cost.needed > free
        // Money needed grows with the shares, so this is close for any number of them.
        val most = if (free != null && cost.needed > 0) (free / cost.needed * plan.quantity).toInt().coerceAtLeast(0) else null
        KeyValue(
            if (product == "CNC") "To keep" else "For today only",
            "₹%,.0f".format(Locale.US, cost.needed) + (most?.let { ", up to %,d shares".format(Locale.US, it) } ?: ""),
            valueColor = if (short) QuoteDown else MaterialTheme.colorScheme.onSurface,
        )
        KeyValue("  charges to ${if (plan.long) "buy" else "sell"}", "₹%,.2f".format(Locale.US, cost.charges))
    }
}
