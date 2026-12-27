package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.quote.Silences
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import java.util.Locale

/**
 * The exchange's own read on the stock, for readers without the desk and as a second
 * opinion for those with it: VWAP, which side the order book leans, how much of today's
 * buying is being taken as delivery, and how far the circuit limits are.
 */
@Composable
fun ExchangeLiveCard(snapshot: SymbolSnapshot?, modifier: Modifier = Modifier) {
    snapshot ?: return
    NfCard(modifier = modifier.padding(horizontal = ScreenGutter, vertical = 6.dp), contentPadding = PaddingValues(14.dp)) {
        Eyebrow("Exchange live")
        val stats = buildList {
            snapshot.vwap?.let { vwap ->
                val above = snapshot.ltp > vwap
                add(
                    Stat(
                        "VWAP",
                        "%,.2f".format(Locale.US, vwap),
                        caption = if (above) "▲ price above" else "▼ price below",
                        color = if (above) QuoteUp else QuoteDown,
                    )
                )
            }
            snapshot.deliveryPercent?.let { add(Stat("Delivery", "%.0f%%".format(Locale.US, it), caption = "so far today")) }
            snapshot.dailyVolatility?.let { add(Stat("Daily vol.", "%.1f%%".format(Locale.US, it), caption = "typical move")) }
            snapshot.pe?.let { pe ->
                add(Stat("P/E", "%.1f".format(Locale.US, pe), caption = snapshot.sectorPe?.let { "sector %.1f".format(Locale.US, it) }))
            }
        }
        if (stats.isNotEmpty()) StatStrip(stats, Modifier.padding(top = 8.dp))

        snapshot.buyShare?.let { share ->
            val percent = (share * 100).toInt()
            Text(
                "Order book: $percent % buy · ${100 - percent} % sell",
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .semantics { contentDescription = "Order book $percent per cent buy orders" },
            ) {
                Box(Modifier.weight(share.toFloat().coerceIn(0.01f, 0.99f)).fillMaxHeight().background(QuoteUp))
                Box(Modifier.weight((1 - share).toFloat().coerceIn(0.01f, 0.99f)).fillMaxHeight().background(QuoteDown))
            }
        }
        if (snapshot.bandLow != null && snapshot.bandHigh != null) {
            Text(
                "Circuit ₹%,.2f – ₹%,.2f · %.1f %% to upper, %.1f %% to lower".format(
                    Locale.US, snapshot.bandLow, snapshot.bandHigh,
                    snapshot.toUpperCircuitPercent ?: 0.0, snapshot.toLowerCircuitPercent ?: 0.0,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** In the live card's place when NSE did not answer, so that its absence does not read as nothing to tell. */
@Composable
fun ExchangeSilentCard(atMillis: Long, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    var retried by rememberSaveable { mutableStateOf(false) }
    NfCard(modifier = modifier.padding(horizontal = ScreenGutter, vertical = 6.dp), contentPadding = PaddingValues(14.dp)) {
        Eyebrow("Exchange live")
        Text(
            Silences.line(atMillis, retried),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 8.dp),
        )
        TextButton(onClick = { retried = true; onRetry() }) { Text("Try again") }
    }
}
