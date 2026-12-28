package com.abhinavxt.newsforge.ui.kite

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.kite.Kite
import com.abhinavxt.newsforge.core.kite.KitePosition
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.IndicatorAlertRepository
import com.abhinavxt.newsforge.data.KiteRepository
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.PrimaryButton
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

private fun rs(v: Double, digits: Int = 0) = (if (v < 0) "−₹" else "₹") + "%,.${digits}f".format(Locale.US, kotlin.math.abs(v))

/** The reader's Zerodha account: what they hold, open positions, SIPs, and where a trailing stop would sit. */
@Composable
fun KiteScreen(kite: KiteRepository, candles: CandleRepository, alerts: IndicatorAlertRepository, quotes: Map<String, DeskPayload>, onOpenSymbol: (String) -> Unit, onLogin: () -> Unit, onBack: () -> Unit) {
    val loggedIn by kite.loggedIn.collectAsStateWithLifecycle()
    val account by kite.account.collectAsStateWithLifecycle()
    val imported by kite.imported.collectAsStateWithLifecycle()
    val streaming by kite.streaming.collectAsStateWithLifecycle()
    val stopAlerts = alerts.alerts.collectAsStateWithLifecycle().value.filter { it.armed && it.formula == IndicatorAlerts.TRAIL_FORMULA }.associateBy { it.symbol }
    val scope = rememberCoroutineScope()
    fun toggleStop(symbol: String) {
        val set = stopAlerts[symbol]
        if (set != null) alerts.remove(set.id)
        else alerts.add(IndicatorAlert("ind-${System.currentTimeMillis()}", symbol, IndicatorAlerts.TRAIL_LABEL, IndicatorAlerts.TRAIL_FORMULA, lastHeld = false))
    }
    var hasKeys by remember { mutableStateOf(kite.hasKeys) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun work(block: suspend () -> String?) {
        scope.launch {
            busy = true
            error = block()
            busy = false
        }
    }
    LaunchedEffect(loggedIn) { if (loggedIn && account == null) work(kite::refresh) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                "Zerodha", onBack = onBack,
                subtitle = when {
                    loggedIn -> if (streaming) "Logged in for today · prices are live" else "Logged in for today"
                    hasKeys -> "Login needed today"
                    else -> "Your holdings and live prices"
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (busy) item("busy") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter)) }
            error?.let { item("error") { Text(it, color = QuoteDown, modifier = Modifier.padding(ScreenGutter)) } }
            if (!hasKeys) item("keys") { KeysCard { key, secret -> kite.setKeys(key, secret); hasKeys = true } }
            else if (!loggedIn) item("login") {
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                    Text("Zerodha asks for a new login each day.", style = MaterialTheme.typography.bodyMedium)
                    PrimaryButton("Log in to Zerodha", onLogin, Modifier.fillMaxWidth().padding(top = 10.dp), enabled = !busy)
                }
            }
            account?.let { a ->
                val held = a.holdings
                val prices = kitePrices(a, quotes)
                val summary = kiteSummary(a, prices)
                val totals = summary.holdings
                fun last(p: KitePosition) = prices[p.symbol]?.last ?: p.lastPrice
                item("sum") {
                    val gain = totals?.pnl
                    Column(Modifier.padding(horizontal = ScreenGutter)) {
                        StatStrip(
                            listOf(
                                Stat("Shares", totals?.current?.let { rs(it) } ?: "—"),
                                Stat("Gain", gain?.let { rs(it) } ?: "—", color = gain?.let { if (it >= 0) QuoteUp else QuoteDown } ?: Chalk500),
                                a.free?.let { Stat("Free cash", rs(it)) } ?: Stat("Funds", rs(a.funds.sumOf { it.value })),
                            ),
                        )
                        totals?.uncostedNote?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 4.dp)) }
                    }
                }
                summary.positions?.let { pos ->
                    val anyOpen = a.positions.isNotEmpty()
                    item("pos-title") { if (anyOpen) SectionTitle("Open positions", count = a.positions.size) else SectionTitle("Positions") }
                    item("pos-sum") {
                        fun stat(label: String, v: Double?) =
                            Stat(label, v?.let { rs(it) } ?: "not known", color = v?.let { if (it >= 0) QuoteUp else QuoteDown } ?: Chalk500)
                        val day = stat(if (pos.dayIsToday) "Today" else "Last session", pos.dayPnl)
                        StatStrip(listOfNotNull(if (anyOpen) stat("Open P&L", pos.openPnl) else null, day), Modifier.padding(horizontal = ScreenGutter))
                    }
                    items(a.positions, key = { "p:${it.symbol}:${it.product}" }) { PositionCard(it, last(it), candles, it.symbol in stopAlerts, { toggleStop(it.symbol) }) { onOpenSymbol(it.symbol) } }
                }
                item("hold-title") { SectionTitle("Holdings", count = held.size) }
                items(held, key = { "h:${it.symbol}" }) { PositionCard(it, last(it), candles, it.symbol in stopAlerts, { toggleStop(it.symbol) }) { onOpenSymbol(it.symbol) } }
                if (a.sips.isNotEmpty()) {
                    item("sip-title") { SectionTitle("SIPs", count = a.sips.size) }
                    item("sips") {
                        NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                            a.sips.forEach { s -> KeyValue(s.fund, rs(s.amount) + (s.next?.let { " on ${it.dayOfMonth}/${it.monthValue}" } ?: "") + if (s.active) "" else " (paused)") }
                        }
                    }
                }
                if (a.funds.isNotEmpty()) {
                    item("fund-title") { SectionTitle("Funds", count = a.funds.size) }
                    item("funds") { NfCard(Modifier.padding(horizontal = ScreenGutter)) { a.funds.forEach { f -> KeyValue(f.name, "${rs(f.value)} (${rs(f.value - f.units * f.averageNav)})") } } }
                }
            }
            if (loggedIn) item("alerts") { com.abhinavxt.newsforge.ui.kite.KiteAlertsCard(kite, symbol = null, onLogin = onLogin) }
            imported?.let { item("imported") { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp)) } }
            if (loggedIn) item("refresh") { TonalButton("Read the account again", { work(kite::refresh) }, Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp), enabled = !busy) }
            if (hasKeys) item("forget") { TextButton(onClick = { kite.forget(); hasKeys = false }, modifier = Modifier.padding(horizontal = ScreenGutter)) { Text("Remove my Kite keys") } }
            item("note") {
                Text(
                    "This app cannot place, change or cancel an order. Your shares are copied into Holdings and each day's trades into the Journal, with Zerodha's own charges; the depository fee on delivery sales is billed separately. Zerodha lists only today's trades, so log in each day you trade. Live prices and price history need the paid Kite plan.",
                    style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(ScreenGutter),
                )
            }
        }
    }
}

@Composable
private fun KeysCard(onSave: (String, String) -> Unit) = NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
    var key by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    Text("You need your own Kite Connect app from developers.kite.trade. Set its redirect URL to http://127.0.0.1:5000/ and copy its key and secret here. They stay on this phone.", style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(key, { key = it }, label = { Text("API key") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii), modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    OutlinedTextField(secret, { secret = it }, label = { Text("API secret") }, singleLine = true, visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        trailingIcon = { TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide" else "Show") } }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    PrimaryButton("Save", { onSave(key, secret) }, Modifier.fillMaxWidth().padding(top = 10.dp), enabled = key.isNotBlank() && secret.isNotBlank())
}

@Composable
private fun PositionCard(p: KitePosition, last: Double, candles: CandleRepository, alertSet: Boolean, onToggleAlert: () -> Unit, onOpen: () -> Unit) {
    val stop by produceState<com.abhinavxt.newsforge.core.kite.TrailingStop?>(null, p.symbol) {
        // A trailing stop under the price only suits something owned, not a short.
        value = if (p.quantity <= 0) null else try { Kite.trailingStop(candles.dailyBars(p.symbol), last) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }
    // No buy price from Zerodha: no gain to show, rather than the whole value as one.
    val gain = if (p.averagePrice > 0) p.quantity * (last - p.averagePrice) else null
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.symbol, style = NumStyle, fontWeight = FontWeight.Bold)
                Text("${p.quantity} ${if (gain == null) "with no buy price" else "at ${rs(p.averagePrice, 2)}"} · now ${rs(last, 2)}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                stop?.let { Text("Trailing stop ${rs(it.price, 2)}, %.1f%% below".format(Locale.US, it.belowPercent), style = MaterialTheme.typography.labelSmall, color = if (it.belowPercent < 0) QuoteDown else Chalk500) }
                // Already through the stop: there is nothing left to warn about.
                if (alertSet || (stop?.belowPercent ?: -1.0) > 0) NfChip(if (alertSet) "Stop alert on" else "Alert me if it is hit", selected = alertSet, onClick = onToggleAlert, modifier = Modifier.padding(top = 4.dp))
            }
            p.product?.let { Pill(it, Chalk500) }
            Text(gain?.let { rs(it) } ?: "—", style = NumStyle, color = gain?.let { if (it >= 0) QuoteUp else QuoteDown } ?: Chalk500, modifier = Modifier.padding(start = 8.dp))
        }
    }
}
