package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.data.CallResult
import com.abhinavxt.newsforge.data.CallSummary
import com.abhinavxt.newsforge.data.EarningsCallRepository
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val FILED = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH).withZone(ZoneId.of("Asia/Kolkata"))

/** The latest earnings call as the assistant sums it up. Only on a tap: each new call uses the reader's key. */
@Composable
fun EarningsCallCard(symbol: String, calls: EarningsCallRepository, hasKey: Boolean, onOpenLink: (String) -> Unit) {
    val runs by calls.runs.collectAsStateWithLifecycle()
    var held by remember(symbol) { mutableStateOf<CallSummary?>(null) }
    val result = runs[symbol]
    LaunchedEffect(symbol, result) { held = calls.held(symbol) }
    val busy = symbol in runs && result == null

    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        Eyebrow("Earnings call")
        held?.let { s ->
            Text(s.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
            Text(
                "Written by AI from the transcript filed ${FILED.format(Instant.ofEpochMilli(s.filedAtMillis))}. Check numbers against it before acting.",
                style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp),
            )
            TextButton(onClick = { onOpenLink(s.link) }) { Text("Open the transcript") }
        }
        (result as? CallResult.Failed)?.let { Text(it.message, style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 6.dp)) }
        when {
            busy -> {
                Text("Reading the transcript. This can take a minute or two; you can leave this page.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(vertical = 6.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            !hasKey -> if (held == null) Text("Add a Claude or free Gemini key in Ask NewsForge to have the latest call summarised: guidance, tone and what changed.", style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
            else -> {
                if (held == null) Text(
                    "Reads the latest call and the one before it: guidance, tone and what changed. Whole transcripts use more of your credit or free limit than a question does.",
                    style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(vertical = 6.dp),
                )
                TonalButton(if (held == null) "Summarise the latest call" else "Check for a newer call", { calls.start(symbol) }, Modifier.fillMaxWidth())
            }
        }
    }
}
