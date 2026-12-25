package com.abhinavxt.newsforge.ui.kite

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.data.KiteRepository
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Price alerts kept by Zerodha, which reach the reader even with this phone off.
 *
 * @param symbol one stock, with a way to add; null lists every stock's.
 */
@Composable
fun KiteAlertsCard(kite: KiteRepository, symbol: String?, lastPrice: Double? = null, onLogin: () -> Unit) {
    val loggedIn by kite.loggedIn.collectAsStateWithLifecycle()
    val alerts by kite.alerts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var level by rememberSaveable(symbol) { mutableStateOf("") }
    LaunchedEffect(loggedIn) { if (loggedIn && alerts == null) error = kite.loadAlerts() }
    fun work(block: suspend () -> String?) { scope.launch { busy = true; error = block(); busy = false } }

    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        Eyebrow("Alerts kept at Zerodha")
        if (!loggedIn) {
            Text(if (kite.hasKeys) "Log in to set price alerts that work with this phone off." else "Set up Zerodha under Tools to set price alerts that work with this phone off.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
            if (kite.hasKeys) TonalButton("Log in to Zerodha", onLogin, Modifier.fillMaxWidth().padding(top = 8.dp))
            return@NfCard
        }
        val shown = alerts.orEmpty().filter { symbol == null || it.symbol == symbol }
        if (shown.isEmpty()) Text(if (alerts == null) "Asking Zerodha…" else "None yet. Zerodha sends these itself, so they work with this phone off.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
        shown.forEach { a ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (symbol == null) "${a.symbol} " else "") + (if (a.above) "rises to " else "falls to ") + "₹%,.2f".format(Locale.US, a.price) + (if (a.active) "" else " (off)"),
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                )
                IconCircleButton(R.drawable.ic_close, "Remove this alert from Zerodha", { if (!busy) work { kite.removeAlert(a.id) } }, size = 36.dp)
            }
        }
        if (symbol != null) {
            val price = level.toDoubleOrNull()?.takeIf { it > 0 }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(level, { level = it }, label = { Text("Price, ₹") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                // Which way it has to move follows from where the price is now.
                TonalButton("Add", { if (price != null && lastPrice != null) work { kite.addAlert(symbol, price >= lastPrice, price).also { if (it == null) level = "" } } }, enabled = price != null && lastPrice != null && !busy)
            }
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 6.dp)) }
    }
}
