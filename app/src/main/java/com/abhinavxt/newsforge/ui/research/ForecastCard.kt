package com.abhinavxt.newsforge.ui.research

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.ForecastDraft
import com.abhinavxt.newsforge.core.research.ForecastField
import com.abhinavxt.newsforge.core.research.Forecasts
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.PeRange
import com.abhinavxt.newsforge.data.ForecastRepository
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Chalk500
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).withZone(MarketClock.ZONE)

/** The reader's own growth, margin and P/E, and what they would give. Used by nothing else in the app. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ForecastCard(f: Fundamentals, peRange: PeRange?, store: ForecastRepository) {
    // Held here as well as on disk, so the field shows each key at once and the cursor stays put.
    var draft by remember(f.symbol) { mutableStateOf(store.get(f.symbol)) }
    var changes by remember(f.symbol) { mutableIntStateOf(0) }
    var failed by remember(f.symbol) { mutableStateOf(false) }
    fun change(next: ForecastDraft) {
        draft = next
        store.set(next)
        changes++
    }
    // Asked once the typing pauses; the write itself has already been started.
    LaunchedEffect(f.symbol, changes) {
        if (changes == 0) return@LaunchedEffect
        delay(500)
        failed = !withContext(Dispatchers.IO) { store.saved() }
    }
    val x = remember(f, peRange, draft) { Forecasts.of(f, peRange, draft) }
    fun rs(v: Double) = if (v < 100) "₹%,.2f".format(Locale.US, v) else "₹%,.0f".format(Locale.US, v)

    SectionTitle("Your forecast")
    NfCard(Modifier.padding(horizontal = ScreenGutter)) {
        x.blocked?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium)
            return@NfCard
        }
        Figure("Price on the company page, read ${DAY.format(Instant.ofEpochMilli(f.fetchedAtMillis))}", rs(x.price!!))
        x.warning?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        Assumption(if (x.lender) "Profit growth a year, %" else "Sales growth a year, %", x.growth, { change(draft.withGrowth(it, x.lender)) })
        x.margin?.let { m -> Assumption("Net margin, % of sales", m, { change(draft.copy(margin = it)) }) }
        Assumption("P/E at the end", x.pe, { change(draft.copy(pe = it)) })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Forecasts.YEARS.forEach { n ->
                FilterChip(x.years == n, { change(draft.copy(years = n.takeIf { it != 5 })) }, { Text("$n years") })
            }
        }
        if (failed) {
            Text("Could not save. Your figures may be lost when the app closes.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        val r = x.result
        if (r == null) {
            Text("Fill in every field to see a result.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 6.dp))
        } else {
            Figure("Earnings a share in ${x.years} years", "₹%,.2f".format(Locale.US, r.eps))
            Figure("Price in ${x.years} years", rs(r.price))
            Figure("Return a year from that price today", "%.1f%% a year".format(Locale.US, r.yearly * 100))
            Figure("Price if the P/E is 20%% lower, %.1f".format(Locale.US, r.lowPe), rs(r.lowPrice))
            Figure("Price if the P/E is 20%% higher, %.1f".format(Locale.US, r.highPe), rs(r.highPrice))
        }
        if (!draft.isEmpty) TextButton(onClick = { change(ForecastDraft(f.symbol)) }) { Text("Back to the past values") }
        Text(
            "Your assumptions, not a prediction. Dividends and new shares are left out. " +
                (if (x.lender) "Starts from earnings a share" else "Starts from sales and earnings a share") + " of the ${x.period}.",
            style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun Assumption(label: String, field: ForecastField, onChange: (String?) -> Unit) {
    val past = field.pastText?.let { "${field.past}: $it" }
    val note = when {
        field.bad -> "Not used. Type a number from ${field.min} to ${field.max}." + (past?.let { " Past, $it." } ?: "")
        field.yours -> (if (field.text.isBlank()) "Empty." else "Yours.") + (past?.let { " Past, $it." } ?: " Past value not known.")
        past != null -> "From the past, $past."
        else -> "Past value not known. Type your own."
    }
    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            field.text, { onChange(it.take(12)) }, Modifier.fillMaxWidth().padding(top = 4.dp),
            label = { Text(label) }, supportingText = { Text(note) }, isError = field.bad, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        if (field.yours) {
            TextButton(onClick = { onChange(null) }, Modifier.semantics { contentDescription = "Back to the past value for $label" }) { Text("Back to the past value") }
        }
    }
}

/** The label over its value, read as one, whatever the font size. */
@Composable
private fun Figure(label: String, value: String) = Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) {}) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = Chalk500)
    Text(value, style = MaterialTheme.typography.titleMedium)
}
