package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.quote.Bucket
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.FollowThrough
import com.abhinavxt.newsforge.core.quote.Seasonality
import com.abhinavxt.newsforge.core.quote.SeasonalityReport
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** The stock's calendar habits and what follows its big days; loads two years of bars on open. */
@Composable
fun SeasonalityCard(symbol: String, load: suspend (String) -> List<Candle>, onPaperTrade: () -> Unit) {
    var open by rememberSaveable(symbol) { mutableStateOf(false) }
    var report by remember(symbol) { mutableStateOf<SeasonalityReport?>(null) }
    var loading by remember(symbol) { mutableStateOf(false) }
    LaunchedEffect(symbol, open) {
        if (!open || report != null) return@LaunchedEffect
        loading = true
        report = withContext(Dispatchers.Default) { runCatching { Seasonality.of(load(symbol)) }.getOrNull() }
        loading = false
    }
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("Habits and follow-through", style = MaterialTheme.typography.titleSmall)
                Text("Weekdays, months, expiry weeks, and what came after big days", style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
            TextButton(onClick = onPaperTrade) { Text("Paper trade") }
        }
        if (!open) {
            TextButton(onClick = { open = true }) { Text("Read two years of bars") }
            return@NfCard
        }
        val r = report
        if (r == null) {
            Text(if (loading) "Reading history…" else "Not enough history for this stock.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            return@NfCard
        }
        Text("${r.sessions} sessions from ${r.fromDay}. Bold rows are unlikely to be chance (|t| ≥ 2, 10+ samples).", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(bottom = 6.dp))
        Section("After big days")
        listOfNotNull(r.afterBigUp, r.afterBigDown).forEach { FollowRow(it) }
        if (r.afterBigUp == null && r.afterBigDown == null) Text("Too few days moved ${String.format(Locale.US, "%.1f", r.bigMovePercent)}% or more.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
        Section("Expiry weeks")
        listOfNotNull(r.expiryWeek, r.otherWeeks).forEach { BucketRow(it) }
        Section("Turn of the month")
        listOfNotNull(r.turnOfMonth, r.restOfMonth).forEach { BucketRow(it) }
        Section("Weekday, per session")
        r.weekdays.forEach { BucketRow(it) }
        Section("Month")
        r.months.forEach { BucketRow(it) }
        if (r.months.all { it.count < 4 }) Text("Two or three years per month is anecdote, not a pattern: read the months loosely.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
    }
}

@Composable
private fun Section(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}

@Composable
private fun BucketRow(b: Bucket) {
    val weight = if (b.notable) FontWeight.Bold else FontWeight.Normal
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(b.label, style = MaterialTheme.typography.bodySmall, fontWeight = weight, modifier = Modifier.weight(1f))
        Text(String.format(Locale.US, "%+.2f%%", b.mean), style = NumStyle, fontWeight = weight, color = if (b.mean >= 0) QuoteUp else QuoteDown, modifier = Modifier.width(70.dp))
        Text(String.format(Locale.US, "%.0f%% up", b.upShare * 100), style = NumStyle, color = Chalk500, modifier = Modifier.width(64.dp))
        Text("n ${b.count}", style = NumStyle, color = Chalk500, modifier = Modifier.width(44.dp))
    }
}

@Composable
private fun FollowRow(f: FollowThrough) {
    Column(Modifier.padding(vertical = 2.dp)) {
        Text("${f.label} (${f.count})", style = MaterialTheme.typography.bodySmall)
        Text(
            String.format(Locale.US, "Next day %+.2f%% · next week %+.2f%% · kept going %.0f%% of the time", f.next1, f.next5, f.continued * 100),
            style = NumStyle, color = Chalk500,
        )
    }
}
