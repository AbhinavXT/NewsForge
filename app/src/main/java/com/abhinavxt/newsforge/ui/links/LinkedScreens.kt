package com.abhinavxt.newsforge.ui.links

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.links.Listed
import com.abhinavxt.newsforge.core.links.Material
import com.abhinavxt.newsforge.core.links.MaterialUser
import com.abhinavxt.newsforge.core.links.Role
import com.abhinavxt.newsforge.core.links.StockWeb
import com.abhinavxt.newsforge.data.StockWebRepository
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import kotlinx.coroutines.CancellationException
import java.util.Locale

/** The larger listed companies that buy or sell one material, the largest first. */
@Composable
fun MaterialUsersScreen(material: Material, repo: StockWebRepository, onOpenWeb: (String) -> Unit, onBack: () -> Unit) {
    var users by remember { mutableStateOf<List<MaterialUser>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var role by rememberSaveable { mutableStateOf<Role?>(null) }
    LaunchedEffect(material) {
        try {
            repo.usersOf(material).collect { users = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("MaterialUsers", "users of $material failed", e)
        }
        loading = false
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = material.label, subtitle = "Who buys it and who sells it", onBack = onBack) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (loading) {
                item(key = "loading") {
                    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Reading industry lists, then measuring the largest companies. The first time takes a minute.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            item(key = "roles") {
                ChipStrip {
                    NfChip("All", selected = role == null, onClick = { role = null }, count = users.size)
                    Role.entries.forEach { r ->
                        val n = users.count { it.use.role == r }
                        if (n > 0) NfChip(r.label.substringBefore(':'), selected = role == r, onClick = { role = r }, count = n)
                    }
                }
            }
            item(key = "note") {
                Note(
                    if (material.code == null) "No free price feed for this, so effects are not measured. These are the largest companies in each industry that uses it."
                    else "The largest companies in each industry that uses it. The figure is what went with a 10% rise in the price, against the Nifty, over two years; only the largest are measured, and only clear links show one.",
                )
            }
            if (!loading && users.isEmpty()) item(key = "none") { Note("No list came back. Check the connection and open this again.") }
            items(users.filter { role == null || it.use.role == role }, key = { it.company.symbol }) { u ->
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = { onOpenWeb(u.company.symbol) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(u.company.name, style = MaterialTheme.typography.titleSmall)
                            Text("${u.use.role.label.substringBefore(':')} · ${u.industry}" + (u.company.marketCapCrore?.let { " · worth ${crore(it)}" } ?: ""), style = MaterialTheme.typography.labelSmall, color = Chalk500)
                        }
                        u.measured?.let { m ->
                            Text(if (m.clear) pct(m.perTenPercent) else "unclear", style = NumStyle, fontWeight = FontWeight.Bold, color = tint(m.perTenPercent.takeIf { m.clear }))
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_COLUMNS = 4

/** One company beside others like it: their figures, then what the web knows of each. */
@Composable
fun PeersScreen(symbol: String, repo: StockWebRepository, figures: PeerFiguresViewModel, onOpenWeb: (String) -> Unit, onOpenSymbol: (String) -> Unit, onBack: () -> Unit) {
    val state by figures.state.collectAsStateWithLifecycle()
    var orders by rememberSaveable { mutableStateOf(false) }
    var webs by remember { mutableStateOf<Map<String, StockWeb>>(emptyMap()) }
    var peers by remember { mutableStateOf<List<Listed>>(emptyList()) }
    var picked by rememberSaveable { mutableStateOf(listOf(symbol)) }
    var failed by remember { mutableStateOf<Set<String>>(emptySet()) }
    suspend fun load(s: String) {
        if (s in webs) return
        try {
            webs = webs + (s to repo.quick(s))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("Peers", "web for $s failed", e)
            failed = failed + s
        }
    }
    // Several requests a company, so nothing is read until this part is asked for.
    LaunchedEffect(symbol, orders) {
        if (!orders) return@LaunchedEffect
        load(symbol)
        peers = webs[symbol]?.let { runCatching { repo.peers(it) }.getOrNull() }.orEmpty().take(12)
        if (picked.size == 1) picked = picked + peers.take(2).map { it.symbol }
    }
    LaunchedEffect(picked, orders) { if (orders) picked.forEach { load(it) } }
    val now = remember { System.currentTimeMillis() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "$symbol and peers", subtitle = state.company?.industry ?: "Others in its industry", onBack = onBack) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "parts") {
                ChipStrip {
                    NfChip("Figures", selected = !orders, onClick = { orders = false }, modifier = Modifier.semantics { selected = !orders })
                    NfChip("Orders and deals", selected = orders, onClick = { orders = true }, modifier = Modifier.semantics { selected = orders })
                }
            }
            if (!orders) {
                peerFigures(symbol, state, figures, onOpenSymbol)
                return@LazyColumn
            }
            if (picked.any { it !in webs && it !in failed } || (peers.isEmpty() && symbol !in webs && symbol !in failed)) item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp)) }
            item(key = "chips") {
                ChipStrip {
                    peers.forEach { p ->
                        val on = p.symbol in picked
                        NfChip(p.symbol, selected = on, onClick = { if (on) picked = picked - p.symbol else if (picked.size < MAX_COLUMNS) picked = picked + p.symbol })
                    }
                }
            }
            item(key = "table") {
                val shown = picked.mapNotNull { webs[it] }
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                    Column(Modifier.horizontalScroll(rememberScrollState())) {
                        Row {
                            Text("", Modifier.width(LABEL))
                            shown.forEach { w -> Text(w.symbol, Modifier.width(CELL), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        Line("Market value", shown) { w -> w.size?.marketCapCrore?.let(::crore) to null }
                        Line("Orders won, 1 year", shown) { w -> w.ordersInYear(now).let { (n, _) -> "$n" to null } }
                        Line("Their stated value", shown) { w -> w.ordersInYear(now).second.takeIf { it > 0 }?.let(::crore) to null }
                        Line("As a share of sales", shown) { w ->
                            val sales = w.size?.annualSalesCrore
                            val won = w.ordersInYear(now).second
                            (if (sales != null && won > 0) String.format(Locale.US, "%.0f%%", won / sales * 100) else null) to null
                        }
                        for (label in listOf("Order won", "Results")) {
                            Line("Day after: ${label.lowercase()}", shown) { w -> w.habits.firstOrNull { it.label == label }?.let { pct(it.averageDay) + " (${it.count})" to it.averageDay } ?: (null to null) }
                        }
                        Line("Latest profit growth", shown) { w -> w.results.firstOrNull { it.profitYoY != null }.let { r -> r?.profitYoY?.let { "${pct(it)} (${r.quarter?.period})" } to r?.profitYoY } }
                        Line("Latest sales growth", shown) { w -> w.results.firstOrNull { it.salesYoY != null }.let { r -> r?.salesYoY?.let { "${pct(it)} (${r.quarter?.period})" } to r?.salesYoY } }
                        Line("Partners named", shown) { w -> "${w.partners.size}" to null }
                        Line("Clear material links", shown) { w -> w.materials.filter { it.measured?.clear == true }.joinToString { it.use.material.label.substringBefore(" (") }.ifEmpty { "None" } to null }
                    }
                }
            }
            item(key = "note") { Note("Day moves are against the Nifty, with the number of times in brackets. Order values count only orders whose amount was stated, so they are a floor.") }
            if (failed.isNotEmpty()) item(key = "failed") { Note("Could not read ${failed.joinToString(", ")}.") }
            items(picked, key = { "open-$it" }) { s -> androidx.compose.material3.TextButton(onClick = { onOpenWeb(s) }, Modifier.padding(horizontal = ScreenGutter)) { Text("Open $s's web") } }
        }
    }
}

private val LABEL = 132.dp
private val CELL = 104.dp

/** One row: [cell] gives the text, or null for "not known", and a number to colour it by. */
@Composable
private fun Line(label: String, webs: List<StockWeb>, cell: (StockWeb) -> Pair<String?, Double?>) {
    Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(LABEL).padding(end = 6.dp), style = MaterialTheme.typography.labelSmall, color = Chalk500)
        webs.forEach { w ->
            val (text, value) = cell(w)
            Text(text ?: "–", Modifier.width(CELL).padding(end = 6.dp), style = NumStyle, color = if (value == null) MaterialTheme.colorScheme.onSurface else tint(value))
        }
    }
}
