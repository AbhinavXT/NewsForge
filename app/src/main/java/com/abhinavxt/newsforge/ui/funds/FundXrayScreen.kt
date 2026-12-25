package com.abhinavxt.newsforge.ui.funds

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.core.export.readAtMost
import com.abhinavxt.newsforge.core.funds.FundHoldings
import com.abhinavxt.newsforge.core.funds.FundStake
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.PrimaryButton
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.today.AmountDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private const val MAX_BYTES = 20 * 1024 * 1024

/** What the reader's funds hold: how much two funds repeat each other, and each company's real weight across funds and shares. */
@Composable
fun FundXrayScreen(app: AppContainer, onBack: () -> Unit) {
    val store = app.fundHoldingsRepository
    val funds by store.funds.collectAsStateWithLifecycle()
    val holdings by app.holdingsRepository.holdings.collectAsStateWithLifecycle()
    val quotes by app.quoteRepository.quotes().collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var choices by remember { mutableStateOf<Map<String, List<FundStake>>>(emptyMap()) }
    var pricing by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val read = withContext(Dispatchers.IO) {
                runCatching {
                    val file = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readAtMost(MAX_BYTES + 1) } ?: ByteArray(0)
                    require(bytes.size <= MAX_BYTES)
                    file?.substringBeforeLast('.').orEmpty().ifEmpty { "Fund" } to store.read(bytes)
                }.getOrNull()
            }
            error = null
            when {
                read == null || read.second.isEmpty() -> error = "No list of holdings found in that file. It needs a column for the company and one for its % of the fund. An old .xls file has to be saved as .xlsx or CSV first."
                read.second.size == 1 -> store.save(read.first, read.second.values.first())
                else -> choices = read.second
            }
        }
    }
    val exposures by produceState(emptyList<com.abhinavxt.newsforge.core.funds.Exposure>(), funds, holdings, quotes) {
        value = withContext(Dispatchers.Default) {
            val names = app.symbolDirectory
            // Fund sheets name companies, holdings name symbols.
            val direct = holdings.mapNotNull { h ->
                val price = quotes[h.symbol]?.ltp ?: h.averagePrice
                if (h.quantity == null || price == null) null else (names.search(h.symbol, 1).firstOrNull { it.symbol.equals(h.symbol, true) }?.name ?: h.symbol) to h.quantity * price
            }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
            FundHoldings.lookThrough(direct, funds.filterValues { it > 0 }.toList())
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = { ScreenHeader("Inside your funds", subtitle = "Overlap, and what you really own", onBack = onBack) }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item("add") {
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                    Text("Open a fund under Tools, Funds & ETFs and tap \"I own this\". If its holdings are not there, download the monthly portfolio file from the fund house and add it here (Excel .xlsx or CSV).", style = MaterialTheme.typography.bodyMedium)
                    PrimaryButton("Add a portfolio file", { picker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().padding(top = 10.dp))
                    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(top = 6.dp)) }
                }
            }
            items(funds.entries.toList(), key = { "f:${it.key.fund}" }) { (f, value) ->
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp)) {
                    Text(f.fund, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text("${f.stakes.size} companies · top: ${f.stakes.sortedByDescending { it.percent }.take(3).joinToString { it.name }}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                    TextButton(onClick = { pricing = f.fund }) { Text(if (value > 0) "You have ₹%,.0f in it".format(Locale.US, value) else "Set how much you have in it") }
                    TextButton(onClick = { store.remove(f.fund) }) { Text("Remove") }
                }
            }
            val list = funds.keys.toList()
            if (list.size >= 2) {
                item("over-title") { SectionTitle("How much they repeat each other") }
                for (i in list.indices) for (j in i + 1 until list.size) item("o:$i:$j") {
                    val o = remember(list[i], list[j]) { FundHoldings.overlap(list[i], list[j]) }
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp)) {
                        KeyValue("${list[i].fund} and ${list[j].fund}", "%.0f%%".format(Locale.US, o.percent), valueColor = if (o.percent >= 50) QuoteDown else MaterialTheme.colorScheme.onSurface)
                        Text("${o.shared.size} in both. Biggest: ${o.shared.take(4).joinToString { it.name }.ifEmpty { "none" }}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                    }
                }
            }
            if (exposures.isNotEmpty()) {
                val total = exposures.sumOf { it.direct + it.viaFunds }
                item("own-title") { SectionTitle("What you really own") }
                item("own") {
                    Column {
                        NfCard(Modifier.padding(horizontal = ScreenGutter)) {
                            exposures.take(25).forEach { e -> KeyValue(e.name, "%.1f%%".format(Locale.US, (e.direct + e.viaFunds) / total * 100) + if (e.direct > 0 && e.viaFunds > 0) " · shares and funds" else if (e.direct > 0) " · shares" else " · funds") }
                        }
                        Text("Shares from Holdings plus your part of each fund you set an amount for.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(ScreenGutter))
                    }
                }
            }
        }
    }
    if (choices.isNotEmpty()) AlertDialog(
        onDismissRequest = { choices = emptyMap() },
        title = { Text("Which scheme?") },
        text = { LazyColumn { items(choices.entries.toList(), key = { it.key }) { (name, stakes) -> TextButton(onClick = { store.save(name, stakes); choices = emptyMap() }) { Text("$name (${stakes.size})") } } } },
        confirmButton = { TextButton(onClick = { choices = emptyMap() }) { Text("Cancel") } },
    )
    pricing?.let { name ->
        AmountDialog("Amount in this fund", "What it is worth now, ₹", funds.entries.firstOrNull { it.key.fund == name }?.value ?: 0.0, { pricing = null }) { store.setValue(name, it); pricing = null }
    }
}
