package com.abhinavxt.newsforge.ui.links

import com.abhinavxt.newsforge.ui.components.AlertHealthLine
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.links.Deal
import com.abhinavxt.newsforge.core.links.Material
import com.abhinavxt.newsforge.core.links.MaterialLink
import com.abhinavxt.newsforge.core.links.PriceEffect
import com.abhinavxt.newsforge.core.links.StockWeb
import com.abhinavxt.newsforge.core.links.ringPositions
import com.abhinavxt.newsforge.core.tag.SymbolEntry
import com.abhinavxt.newsforge.data.StockWebRepository
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.KeyValue
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.PanelShape
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.CatDeal
import com.abhinavxt.newsforge.ui.theme.CatOrder
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.CatResults
import com.abhinavxt.newsforge.ui.theme.CatViews
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class StockWebUiState(val loading: Boolean = true, val web: StockWeb? = null)

class StockWebViewModel(private val repo: StockWebRepository, private val symbol: String) : ViewModel() {
    private val mutable = MutableStateFlow(StockWebUiState())
    val state: StateFlow<StockWebUiState> = mutable.asStateFlow()

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            mutable.value = mutable.value.copy(loading = true)
            val web = try {
                repo.load(symbol).onEach { mutable.value = StockWebUiState(loading = true, web = it) }.last()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("StockWeb", "web for $symbol failed", e)
                mutable.value.web
            }
            mutable.value = StockWebUiState(loading = false, web = web)
        }
    }

    companion object {
        fun factory(repo: StockWebRepository, symbol: String): ViewModelProvider.Factory =
            viewModelFactory { initializer { StockWebViewModel(repo, symbol) } }
    }
}

/** The branches of the graph, each with its own colour throughout the screen. */
private enum class Branch(val label: String) { MATERIALS("Materials"), DEALS("Deals"), PARTNERS("Partners"), RESULTS("Results"), OWNERS("Owners") }

private val Branch.color: Color
    get() = when (this) {
        Branch.MATERIALS -> CatPolicy
        Branch.DEALS -> CatOrder
        Branch.PARTNERS -> CatDeal
        Branch.RESULTS -> CatResults
        Branch.OWNERS -> CatViews
    }

/** One dot on the graph. [effect] is what it went with in the price, in per cent; null when unmeasured. */
private data class Node(val key: String, val branch: Branch, val title: String, val effect: Double?)

private val DATE = DateTimeFormatter.ofPattern("d MMM yy", Locale.ENGLISH).withZone(ZoneId.of("Asia/Kolkata"))
private fun date(ms: Long) = DATE.format(Instant.ofEpochMilli(ms))
// Adding zero turns a rounded -0.0 into 0.0.
internal fun pct(v: Double) = String.format(Locale.US, "%+.1f%%", Math.round(v * 10) / 10.0 + 0.0)
internal fun crore(v: Double) = if (v < 10) String.format(Locale.US, "₹%.1f cr", v) else String.format(Locale.US, "₹%,.0f cr", v)
internal fun tint(v: Double?) = if (v == null) Chalk500 else if (v >= 0) QuoteUp else QuoteDown

private fun nodes(web: StockWeb, branch: Branch): List<Node> = when (branch) {
    // Only a clear link is coloured: a weak one would read as a finding.
    Branch.MATERIALS -> web.materials.map { Node(it.use.material.name, branch, it.use.material.label.substringBefore(" ("), it.measured?.takeIf { m -> m.clear }?.perTenPercent) }
    Branch.DEALS -> web.deals.map {
        Node("${it.atMillis}${it.kind}", branch, it.partners.firstOrNull() ?: it.crore?.let(::crore) ?: it.kind.label, it.effect?.day)
    }
    Branch.PARTNERS -> web.partners.map { Node(it.name, branch, it.name, it.averageDay) }
    Branch.RESULTS -> web.results.map { Node("${it.atMillis}", branch, it.quarter?.period.orEmpty(), it.effect.day) }
    Branch.OWNERS -> web.owners.map { Node(it.label, branch, "${it.label} ${String.format(Locale.US, "%.0f%%", it.percent)}", null) }
}

/** Search for a company to map; opened from the tools list. */
@Composable
fun StockWebSearchScreen(
    search: suspend (String) -> List<SymbolEntry>,
    alerts: Boolean,
    onSetAlerts: (Boolean) -> Unit,
    onOpen: (String) -> Unit,
    onOpenMaterial: (Material) -> Unit,
    onBack: () -> Unit,
) {
    var alertsOn by remember { mutableStateOf(alerts) }
    var query by rememberSaveable { mutableStateOf("") }
    var matches by remember { mutableStateOf<List<SymbolEntry>>(emptyList()) }
    LaunchedEffect(query) { matches = search(query) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "Company web", subtitle = "Materials, deals, partners and results, linked to the price", onBack = onBack) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                OutlinedTextField(
                    query, { query = it }, label = { Text("Company or ticker") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp),
                )
            }
            items(matches, key = { it.symbol }) { match ->
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), onClick = { onOpen(match.symbol) }) {
                    Text(match.symbol, style = MaterialTheme.typography.titleSmall)
                    Text(match.name, style = MaterialTheme.typography.labelSmall, color = Chalk500)
                }
            }
            if (matches.isEmpty()) {
                item(key = "alerts") {
                    AlertHealthLine()
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp)) {
                        Row(Modifier.toggleable(alertsOn, role = SemanticRole.Switch) { alertsOn = it; onSetAlerts(it) }, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Linked news alerts", style = MaterialTheme.typography.titleSmall)
                                Text("When a material or partner of a stock you follow or hold makes an unusual move or news.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                            }
                            Switch(checked = alertsOn, onCheckedChange = null)
                        }
                    }
                }
                item(key = "materials") { SectionTitle("Who uses it?", count = Material.entries.size, accent = Branch.MATERIALS.color) }
                item(key = "material-chips") {
                    FlowRow(Modifier.padding(horizontal = ScreenGutter), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Material.entries.forEach { m -> NfChip(m.label, selected = false, onClick = { onOpenMaterial(m) }) }
                    }
                }
            }
        }
    }
}

/**
 * A company in the middle of what it is connected to: what it uses, who it deals with, what it
 * announced, and what the price did each time.
 */
@Composable
fun StockWebScreen(
    symbol: String,
    state: StockWebUiState,
    onRefresh: () -> Unit,
    onOpenWeb: (String) -> Unit,
    onOpenSymbol: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onOpenMaterial: (Material) -> Unit,
    onOpenPeers: () -> Unit,
    onBack: () -> Unit,
) {
    var branch by rememberSaveable { mutableStateOf<Branch?>(null) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val web = state.web
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "$symbol web",
                subtitle = web?.let { listOfNotNull(it.name, it.industry).joinToString(" · ") } ?: "What moves it, and who it deals with",
                onBack = onBack,
                actions = { IconCircleButton(R.drawable.ic_refresh, "Refresh", onClick = onRefresh) },
            )
        },
    ) { padding ->
        if (web == null && !state.loading) {
            EmptyState(R.drawable.ic_globe, "Could not build this web", Modifier.padding(padding), body = "Check the connection and try again.", actionLabel = "Try again", onAction = onRefresh)
            return@Scaffold
        }
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (state.loading) {
                item(key = "loading") {
                    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(if (web == null) "Reading two years of filings, prices and deal news. This can take a little while." else "Opening filings for the names and amounts they leave out of the headline…", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            if (web == null) return@LazyColumn
            item(key = "chips") {
                ChipStrip {
                    NfChip("Everything", selected = branch == null, onClick = { branch = null; picked = null })
                    Branch.entries.forEach { b ->
                        NfChip(b.label, selected = branch == b, onClick = { branch = b; picked = null }, count = nodes(web, b).size, accent = b.color)
                    }
                }
            }
            item(key = "graph") {
                Graph(web, branch, picked, onBranch = { branch = it; picked = null }, onPick = { picked = if (picked == it) null else it })
            }
            item(key = "legend") {
                Text(
                    if (branch == null) "Tap a branch to open it. Small dots are its items: green went with a rise against the Nifty, red a fall, grey is unmeasured or unclear."
                    else "Line colour is the price effect against the Nifty; a thicker line is a bigger move. Tap an item for its detail, or the middle to go back.",
                    style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp),
                )
            }
            if (web.missing.isNotEmpty()) {
                item(key = "missing") {
                    Text("Did not answer: ${web.missing.joinToString(", ")}. Those parts are incomplete.", style = MaterialTheme.typography.bodySmall, color = QuoteDown, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp))
                }
            }
            if (branch == null && web.industry != null) item(key = "peers") { TextButton(onClick = onOpenPeers, Modifier.padding(horizontal = ScreenGutter)) { Text("Compare with others in ${web.industry}") } }
            if (branch == null && web.habits.isNotEmpty()) {
                item(key = "habits") { HabitsCard(web) }
            }
            // The picked item alone, or everything on the branch.
            fun shows(b: Branch, key: String) = (branch == null || branch == b) && (picked == null || picked == key)
            fun title(b: Branch, count: Int) {
                if ((branch == null || branch == b) && picked == null) item(key = "t-$b") { SectionTitle(b.label, count = count, accent = b.color) }
            }
            title(Branch.MATERIALS, web.materials.size)
            if (web.materials.isEmpty() && (branch == null || branch == Branch.MATERIALS)) {
                item(key = "m-none") {
                    Note(
                        if (web.financial) "Money is its raw material: interest rates and bad loans matter here, not commodities."
                        else "No material map for this industry yet (${web.industry ?: "industry unknown"}).",
                    )
                }
            }
            items(web.materials.filter { shows(Branch.MATERIALS, it.use.material.name) }, key = { "m-${it.use.material}" }) { MaterialCard(web.symbol, it, onOpenMaterial) }
            title(Branch.DEALS, web.deals.size)
            if (web.deals.isEmpty() && (branch == null || branch == Branch.DEALS)) item(key = "d-none") { Note("No deals found in the filings or headlines that could be read.") }
            items(web.deals.filter { shows(Branch.DEALS, "${it.atMillis}${it.kind}") }, key = { "d-${it.atMillis}-${it.kind}-${it.title.hashCode()}" }) { DealCard(it, onOpenLink) }
            title(Branch.PARTNERS, web.partners.size)
            if (web.partners.isEmpty() && (branch == null || branch == Branch.PARTNERS)) item(key = "p-none") { Note("No deal found names the other side.") }
            items(web.partners.filter { shows(Branch.PARTNERS, it.name) }, key = { "p-${it.name}" }) { p ->
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), rail = Branch.PARTNERS.color) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                (p.deals.map { it.kind.label }.distinct() + listOfNotNull(p.crore?.let { "${crore(it)} in all" })).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall, color = Chalk500,
                            )
                        }
                        p.averageDay?.let { EffectText(it, "avg day") }
                    }
                    p.deals.take(4).forEach { Text("${date(it.atMillis)}: ${it.title}", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
                    p.symbol?.let { s -> TextButton(onClick = { onOpenWeb(s) }) { Text("Open $s's web") } }
                }
            }
            title(Branch.RESULTS, web.results.size)
            if (web.results.isEmpty() && (branch == null || branch == Branch.RESULTS)) item(key = "r-none") { Note("No results filings found in the last two years.") }
            items(web.results.filter { shows(Branch.RESULTS, "${it.atMillis}") }, key = { "r-${it.atMillis}" }) { r ->
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), rail = Branch.RESULTS.color, onClick = r.link?.let { { onOpenLink(it) } }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${r.span.replaceFirstChar(Char::uppercase)} to ${r.quarter?.period}", style = MaterialTheme.typography.titleSmall)
                            Text("Announced ${date(r.atMillis)}", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                            val figures = listOfNotNull(
                                r.quarter?.sales?.let { "Sales ${crore(it)}" + (r.salesYoY?.let { g -> " (${pct(g)} on the year)" } ?: "") },
                                r.quarter?.netProfit?.let { "Profit ${crore(it)}" + (r.profitYoY?.let { g -> " (${pct(g)} on the year)" } ?: "") },
                            )
                            figures.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                        Effects(r.effect)
                    }
                }
            }
            title(Branch.OWNERS, web.owners.size)
            items(web.owners.filter { shows(Branch.OWNERS, it.label) }, key = { "o-${it.label}" }) { o ->
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), rail = Branch.OWNERS.color) {
                    KeyValue(o.label, String.format(Locale.US, "%.1f%%", o.percent))
                    o.note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500) }
                }
            }
            if (picked != null) item(key = "all") { TextButton(onClick = { picked = null }, Modifier.padding(horizontal = ScreenGutter)) { Text("Show all ${branch?.label?.lowercase()}") } }
            if (branch == null) {
                web.about?.let { about -> item(key = "about") { Column { SectionTitle("What it does"); Note(about) } } }
                item(key = "how") { HowToRead() }
            }
            item(key = "stock") { TextButton(onClick = { onOpenSymbol(web.symbol) }, Modifier.padding(horizontal = ScreenGutter)) { Text("Open ${web.symbol}'s chart and news") } }
        }
    }
}

private const val MAX_LEAVES = 8

@Composable
private fun Graph(web: StockWeb, branch: Branch?, picked: String?, onBranch: (Branch?) -> Unit, onPick: (String) -> Unit) {
    // Node text grows with the reader's font size, so the ring has to.
    val grow = LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
    val leafWidth = 98.dp
    val leafHeight = 46.dp * grow
    val radiusY = 168.dp * grow
    val all = branch?.let { nodes(web, it) }.orEmpty()
    var page by rememberSaveable(branch) { mutableStateOf(0) }
    val pages = (all.size + MAX_LEAVES - 1) / MAX_LEAVES
    val leaves = all.drop(page * MAX_LEAVES).take(MAX_LEAVES)
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp).clip(PanelShape)
            .background(MaterialTheme.colorScheme.surface).border(1.dp, Hairline, PanelShape).height(radiusY * 2 + leafHeight + 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        val radiusX = minOf((maxWidth - leafWidth) / 2 - 6.dp, 190.dp)
        val hubs = ringPositions(Branch.entries.size)
        val spots = ringPositions(leaves.size)
        // Hubs sit closer in than leaves, to leave room for their own dots outside them.
        val hubX = radiusX * 0.86f
        val hubY = radiusY * 0.72f
        val up = QuoteUp
        val down = QuoteDown
        val grey = Chalk500
        val branches = Branch.entries.map { it to it.color }
        Canvas(Modifier.fillMaxSize()) {
            fun at(p: Pair<Float, Float>, x: Float, y: Float) = Offset(center.x + p.first * x, center.y + p.second * y)
            fun colour(v: Double?) = if (v == null) grey else if (v >= 0) up else down
            if (branch == null) {
                branches.forEachIndexed { i, (b, color) ->
                    val hub = at(hubs[i], hubX.toPx(), hubY.toPx())
                    drawLine(color.copy(alpha = 0.6f), center, hub, 2.5.dp.toPx())
                    val dots = nodes(web, b).take(12)
                    ringPositions(dots.size.coerceAtLeast(1)).zip(dots).forEach { (p, node) ->
                        val dot = Offset(hub.x + p.first * 50.dp.toPx(), hub.y + p.second * 50.dp.toPx())
                        drawLine(colour(node.effect).copy(alpha = 0.45f), hub, dot, 1.dp.toPx())
                        drawCircle(colour(node.effect), 4.dp.toPx(), dot)
                    }
                }
            } else {
                leaves.forEachIndexed { i, node ->
                    val size = 1.5f + (kotlin.math.abs(node.effect ?: 0.0).coerceAtMost(8.0) / 8 * 5).toFloat()
                    val faded = if (picked == null || picked == node.key) 0.85f else 0.25f
                    drawLine(colour(node.effect).copy(alpha = faded), center, at(spots[i], radiusX.toPx(), radiusY.toPx()), size.dp.toPx())
                }
            }
        }
        if (branch == null) {
            Branch.entries.forEachIndexed { i, b ->
                Circle(b.label, "${nodes(web, b).size}", b.color, 70, Modifier.offset(hubX * hubs[i].first, hubY * hubs[i].second)) { onBranch(b) }
            }
            Circle(web.symbol, null, MaterialTheme.colorScheme.primary, 82, Modifier, null)
        } else {
            leaves.forEachIndexed { i, node ->
                Column(
                    Modifier.offset(radiusX * spots[i].first, radiusY * spots[i].second).size(leafWidth, leafHeight).clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(if (picked == node.key) 2.dp else 1.dp, branch.color.copy(alpha = if (picked == node.key) 1f else 0.5f), MaterialTheme.shapes.small)
                        .clickable(role = SemanticRole.Button) { onPick(node.key) }.padding(horizontal = 5.dp, vertical = 3.dp),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(node.title, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = if (node.effect == null) 2 else 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    node.effect?.let { Text(pct(it), style = NumStyle, color = tint(it), maxLines = 1) }
                }
            }
            Circle(web.symbol, branch.label, branch.color, 82, Modifier) { onBranch(null) }
            if (pages > 1) {
                TextButton(onClick = { page = (page + 1) % pages }, Modifier.align(Alignment.BottomEnd)) { Text("${page + 1}/$pages · more") }
            }
            if (leaves.isEmpty()) Text("Nothing found", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.offset(y = 64.dp))
        }
    }
}

@Composable
private fun Circle(title: String, caption: String?, color: Color, size: Int, modifier: Modifier, onClick: (() -> Unit)?) {
    val grow = LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
    Column(
        modifier.size(size.dp * grow).clip(CircleShape).background(MaterialTheme.colorScheme.surface).background(color.copy(alpha = 0.18f))
            .border(2.dp, color, CircleShape).then(if (onClick != null) Modifier.clickable(role = SemanticRole.Button, onClick = onClick) else Modifier).padding(4.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        caption?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Chalk500, maxLines = 1) }
    }
}

@Composable
internal fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp))
}

@Composable
private fun EffectText(value: Double, caption: String) {
    Column(horizontalAlignment = Alignment.End) {
        Text(pct(value), style = NumStyle, fontWeight = FontWeight.Bold, color = tint(value))
        Text(caption, style = MaterialTheme.typography.labelSmall, color = Chalk500)
    }
}

@Composable
private fun Effects(effect: PriceEffect?) {
    Column(Modifier.padding(start = 10.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (effect?.day == null) Text("no price yet", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        effect?.day?.let { EffectText(it, "day vs Nifty") }
        effect?.week?.let { EffectText(it, "week vs Nifty") }
    }
}

@Composable
private fun MaterialCard(symbol: String, link: MaterialLink, onOpenMaterial: (Material) -> Unit) {
    val label = link.use.material.label
    val short = label.substringBefore(" (").lowercase().let { if (it.startsWith("dollar")) "the dollar" else it }
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), rail = Branch.MATERIALS.color) {
        Text(label, style = MaterialTheme.typography.titleSmall)
        Text(link.use.role.label, style = MaterialTheme.typography.labelMedium, color = Branch.MATERIALS.color)
        Text(link.use.why, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
        val m = link.measured
        Text(
            when {
                link.use.material.code == null -> "No free price feed for this, so its effect on the price is not measured."
                m == null -> "Not enough price history to measure."
                m.clear -> String.format(Locale.US, "When %s rose 10%%, %s tended to %s the Nifty by about %.1f%%. A clear link over %d weeks (t %.1f).", short, symbol, if (m.beta >= 0) "beat" else "lag", kotlin.math.abs(m.perTenPercent), m.weeks, m.tStat)
                else -> String.format(Locale.US, "No clear link to the price over %d weeks (t %.1f). It may still matter to profit: hedging, price rises and time lags all hide it.", m.weeks, m.tStat)
            },
            style = MaterialTheme.typography.bodySmall, color = if (m?.clear == true) tint(m.beta) else Chalk500, modifier = Modifier.padding(top = 6.dp),
        )
        m?.materialYear?.let { Text("${label.substringBefore(" (")} is ${pct(it)} over a year", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 2.dp)) }
        TextButton(onClick = { onOpenMaterial(link.use.material) }) { Text("Who else uses it") }
    }
}

@Composable
private fun DealCard(deal: Deal, onOpenLink: (String) -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp), rail = Branch.DEALS.color, onClick = deal.link?.let { { onOpenLink(it) } }) {
        Row {
            Column(Modifier.weight(1f)) {
                Eyebrow("${deal.kind.label} · ${date(deal.atMillis)}")
                if (deal.partners.isNotEmpty()) Text(deal.partners.joinToString(", "), style = MaterialTheme.typography.titleSmall)
                Text(deal.title, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                (deal.impact?.let { "${it.summary} · ${it.tier.label}" } ?: deal.crore?.let(::crore))?.let {
                    Text(it, style = NumStyle, color = Chalk500, modifier = Modifier.padding(top = 4.dp))
                }
                Text(if (deal.official) "Filed with NSE" else "Press report", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 2.dp))
            }
            Effects(deal.effect)
        }
    }
}

@Composable
private fun HabitsCard(web: StockWeb) {
    Column {
        SectionTitle("How it usually takes news")
        NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 3.dp)) {
            web.habits.forEach { h ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(h.label, style = MaterialTheme.typography.bodyMedium)
                        Text("Beat the Nifty ${h.rose} of ${h.count} times" + if (h.count < 8) " · too few to lean on" else "", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                    }
                    Box(Modifier.width(76.dp), contentAlignment = Alignment.CenterEnd) { EffectText(h.averageDay, "day") }
                    Box(Modifier.width(76.dp), contentAlignment = Alignment.CenterEnd) { h.averageWeek?.let { EffectText(it, "week") } }
                }
            }
        }
    }
}

@Composable
private fun HowToRead() {
    Column {
        SectionTitle("How to read this")
        Note("Every move has the Nifty's own move taken out, so a rising market does not make a deal look good. It is measured from the last close before the news could trade.")
        Note("A move after a deal is not proof the deal caused it. Other news lands on the same day, and an expected order is often in the price already.")
        Note("Materials are matched by industry, not from the company's own accounts, and most prices are world prices, not what it pays in India.")
        Note("Partners are read from filings and headlines. Many filings only say an order was received; open one to see the details in its PDF.")
    }
}
