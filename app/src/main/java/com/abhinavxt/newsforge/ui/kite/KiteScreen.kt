package com.abhinavxt.newsforge.ui.kite

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.viewinterop.AndroidView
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
fun KiteScreen(kite: KiteRepository, candles: CandleRepository, alerts: IndicatorAlertRepository, quotes: Map<String, DeskPayload>, onOpenSymbol: (String) -> Unit, onBack: () -> Unit) {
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
    var signingIn by remember { mutableStateOf(false) }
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
    BackHandler(enabled = signingIn) { signingIn = false }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                "Zerodha", onBack = { if (signingIn) signingIn = false else onBack() },
                subtitle = if (!loggedIn) "Your holdings and live prices" else if (streaming) "Prices are live" else "Logged in for today",
            )
        },
    ) { padding ->
        if (signingIn) {
            LoginPage(kite.loginUrl, Modifier.padding(padding).fillMaxSize().imePadding()) { token ->
                signingIn = false
                work { kite.finishLogin(token) }
            }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(padding).fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (busy) item("busy") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter)) }
            error?.let { item("error") { Text(it, color = QuoteDown, modifier = Modifier.padding(ScreenGutter)) } }
            if (!hasKeys) item("keys") { KeysCard { key, secret -> kite.setKeys(key, secret); hasKeys = true } }
            else if (!loggedIn) item("login") {
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                    Text("Zerodha asks for a new login each day.", style = MaterialTheme.typography.bodyMedium)
                    PrimaryButton("Log in to Zerodha", { error = null; signingIn = true }, Modifier.fillMaxWidth().padding(top = 10.dp), enabled = !busy)
                }
            }
            account?.let { a ->
                val held = a.holdings
                fun last(p: KitePosition) = quotes[p.symbol]?.ltp ?: p.lastPrice
                item("sum") {
                    val value = held.sumOf { it.quantity * last(it) }
                    val cost = held.sumOf { it.quantity * it.averagePrice }
                    StatStrip(
                        listOf(
                            Stat("Shares", rs(value)),
                            Stat("Gain", rs(value - cost), color = if (value >= cost) QuoteUp else QuoteDown),
                            a.free?.let { Stat("Free cash", rs(it)) } ?: Stat("Funds", rs(a.funds.sumOf { it.value })),
                        ),
                        Modifier.padding(horizontal = ScreenGutter),
                    )
                }
                if (a.positions.isNotEmpty()) {
                    item("pos-title") { SectionTitle("Open positions", count = a.positions.size) }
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
            if (loggedIn) item("alerts") { com.abhinavxt.newsforge.ui.kite.KiteAlertsCard(kite, symbol = null) }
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

/** Zerodha's own login page. The one-time token in the address it ends on is all this app takes from it. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginPage(url: String, modifier: Modifier, onToken: (String) -> Unit) = AndroidView(
    factory = { context ->
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                private var done = false
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val host = request.url.host.orEmpty()
                    if (host == "zerodha.com" || host.endsWith(".zerodha.com") || host == "kite.trade" || host.endsWith(".kite.trade")) return false
                    request.url.takeIf { it.isHierarchical }?.getQueryParameter("request_token")?.let { if (!done) { done = true; onToken(it) } }
                    // Nothing else belongs in this window.
                    return true
                }
            }
            loadUrl(url)
        }
    },
    onRelease = WebView::destroy,
    modifier = modifier,
)

@Composable
private fun PositionCard(p: KitePosition, last: Double, candles: CandleRepository, alertSet: Boolean, onToggleAlert: () -> Unit, onOpen: () -> Unit) {
    val stop by produceState<com.abhinavxt.newsforge.core.kite.TrailingStop?>(null, p.symbol) {
        // A trailing stop under the price only suits something owned, not a short.
        value = if (p.quantity <= 0) null else try { Kite.trailingStop(candles.dailyBars(p.symbol), last) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }
    val gain = p.quantity * (last - p.averagePrice)
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.symbol, style = NumStyle, fontWeight = FontWeight.Bold)
                Text("${p.quantity} at ${rs(p.averagePrice, 2)} · now ${rs(last, 2)}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                stop?.let { Text("Trailing stop ${rs(it.price, 2)}, %.1f%% below".format(Locale.US, it.belowPercent), style = MaterialTheme.typography.labelSmall, color = if (it.belowPercent < 0) QuoteDown else Chalk500) }
                // Already through the stop: there is nothing left to warn about.
                if (alertSet || (stop?.belowPercent ?: -1.0) > 0) NfChip(if (alertSet) "Stop alert on" else "Alert me if it is hit", selected = alertSet, onClick = onToggleAlert, modifier = Modifier.padding(top = 4.dp))
            }
            p.product?.let { Pill(it, Chalk500) }
            Text(rs(gain), style = NumStyle, color = if (gain >= 0) QuoteUp else QuoteDown, modifier = Modifier.padding(start = 8.dp))
        }
    }
}
