package com.abhinavxt.newsforge.ui.flows

import com.abhinavxt.newsforge.ui.components.UpdatedAgo
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.market.FlowDay
import com.abhinavxt.newsforge.core.market.FlowHistory
import com.abhinavxt.newsforge.core.market.FlowSummary
import com.abhinavxt.newsforge.core.market.Quadrant
import com.abhinavxt.newsforge.core.market.SectorRotation
import com.abhinavxt.newsforge.data.FlowsRepository
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.Stat
import com.abhinavxt.newsforge.ui.components.StatStrip
import com.abhinavxt.newsforge.ui.theme.CatPolicy
import com.abhinavxt.newsforge.ui.theme.CatResults
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Hairline
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

data class FlowsUiState(
    val days: List<FlowDay> = emptyList(),
    val summary: FlowSummary? = null,
    val rotation: List<SectorRotation> = emptyList(),
    val loadingRotation: Boolean = true,
    val rotationAtMillis: Long? = null,
)

class FlowsViewModel(private val repo: FlowsRepository) : ViewModel() {
    private val rotation = MutableStateFlow<List<SectorRotation>>(emptyList())
    private val loading = MutableStateFlow(true)

    val state: StateFlow<FlowsUiState> = combine(repo.days, rotation, loading) { d, r, l ->
        FlowsUiState(d, FlowHistory.summary(d), r, l, repo.rotationAtMillis)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FlowsUiState())

    init { refresh(false) }

    fun refresh(force: Boolean = true) {
        viewModelScope.launch { runCatching { repo.refreshFlows() } }
        viewModelScope.launch {
            loading.value = true
            rotation.value = runCatching { repo.rotation(force) }.getOrDefault(emptyList()).ifEmpty { rotation.value }
            loading.value = false
        }
    }

    companion object {
        fun factory(repo: FlowsRepository): ViewModelProvider.Factory = viewModelFactory { initializer { FlowsViewModel(repo) } }
    }
}

private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

private fun crore(v: Double) = String.format(Locale.US, "%+,.0f cr", v)


@Composable
fun FlowsScreen(state: FlowsUiState, onRefresh: () -> Unit, onBack: () -> Unit) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(
                title = "Money flows",
                subtitle = "Foreign and domestic institutions, and sector rotation",
                onBack = onBack,
                actions = { IconCircleButton(R.drawable.ic_refresh, "Refresh", onClick = onRefresh) },
            )
        },
    ) { padding ->
        NfPullToRefresh(state.loadingRotation, onRefresh, Modifier.padding(padding)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                item(key = "flows-title") { SectionTitle("FII / DII cash market") }
                item(key = "flows") { FlowCard(state) }
                item(key = "rrg-title") { SectionTitle("Sector rotation against the Nifty", count = state.rotation.size) }
                item(key = "rrg") {
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                        if (state.rotation.isEmpty()) {
                            Text(
                                if (state.loadingRotation) "Reading a year of sector indices…" else "NSE didn't send the index history. Try refreshing.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Chalk500,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        } else {
                            state.rotationAtMillis?.let { UpdatedAgo(it) }
                            RotationChart(state.rotation)
                            Text(
                                "Right of centre: stronger than the Nifty. Above centre: gaining on it. Sectors usually turn clockwise — " +
                                    "improving, leading, weakening, lagging. Tails show the last five weeks.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Chalk500,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
                for (q in Quadrant.entries) {
                    val inQ = state.rotation.filter { it.quadrant == q }.sortedByDescending { it.now.ratio + it.now.momentum }
                    if (inQ.isEmpty()) continue
                    item(key = "q-${q.name}") {
                        Column(Modifier.padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp)) {
                            Text(q.label, style = MaterialTheme.typography.titleSmall, color = quadrantColor(q), fontWeight = FontWeight.Bold)
                            Text(q.blurb, style = MaterialTheme.typography.labelSmall, color = Chalk500)
                        }
                    }
                    items(inQ, key = { "s-${it.name}" }) { s ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter + 2.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(s.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Text(
                                String.format(Locale.US, "RS %.1f · mom %.1f", s.now.ratio, s.now.momentum),
                                style = NumStyle, color = Chalk500, modifier = Modifier.padding(end = 10.dp),
                            )
                            s.month?.let {
                                Text(String.format(Locale.US, "%+.1f%% 4w", it), style = NumStyle, color = if (it >= 0) QuoteUp else QuoteDown)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FlowCard(state: FlowsUiState) {
    val s = state.summary
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
        val latest = s?.latest
        if (latest == null) {
            Text("Waiting for NSE's flow figures…", style = MaterialTheme.typography.bodySmall, color = Chalk500)
            return@NfCard
        }
        Text("${DAY.format(latest.date)} · net, provisional", style = MaterialTheme.typography.labelMedium, color = Chalk500)
        StatStrip(
            listOf(
                Stat("FII net", crore(latest.fii), caption = streak(s.fiiStreak), color = if (latest.fii >= 0) QuoteUp else QuoteDown),
                Stat("DII net", crore(latest.dii), caption = streak(s.diiStreak), color = if (latest.dii >= 0) QuoteUp else QuoteDown),
            ),
        )
        if (s.fii5 != null || s.fii20 != null) {
            StatStrip(
                listOfNotNull(
                    s.fii5?.let { Stat("FII 5d", crore(it), caption = s.fii20?.let { m -> "20d ${crore(m)}" }, color = if (it >= 0) QuoteUp else QuoteDown) },
                    s.dii5?.let { Stat("DII 5d", crore(it), caption = s.dii20?.let { m -> "20d ${crore(m)}" }, color = if (it >= 0) QuoteUp else QuoteDown) },
                ),
            )
        }
        val recent = state.days.takeLast(15).asReversed()
        val scale = recent.maxOfOrNull { max(abs(it.fii), abs(it.dii)) }?.takeIf { it > 0 } ?: 1.0
        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            for (d in recent) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(DAY.format(d.date), style = NumStyle, color = Chalk500, modifier = Modifier.width(52.dp))
                    FlowBar(d.fii / scale, CatResults, Modifier.weight(1f))
                    FlowBar(d.dii / scale, CatPolicy, Modifier.weight(1f))
                }
            }
        }
        Text(
            "Blue FII, amber DII; bars to the right are net buying. NSE publishes one day at a time, so the app keeps each day it sees: " +
                "${s.days} day${if (s.days == 1) "" else "s"} kept so far.",
            style = MaterialTheme.typography.labelSmall,
            color = Chalk500,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

private fun streak(n: Int) = when {
    n > 0 -> "$n day${if (n == 1) "" else "s"} buying"
    n < 0 -> "${-n} day${if (n == -1) "" else "s"} selling"
    else -> "—"
}

@Composable
private fun FlowBar(share: Double, color: Color, modifier: Modifier) {
    val line = Hairline
    Canvas(modifier.height(10.dp).padding(horizontal = 4.dp)) {
        val mid = size.width / 2
        drawLine(line, Offset(mid, 0f), Offset(mid, size.height), 1f)
        val w = (share.coerceIn(-1.0, 1.0) * mid).toFloat()
        drawRect(color, topLeft = Offset(if (w >= 0) mid else mid + w, 1f), size = androidx.compose.ui.geometry.Size(abs(w), size.height - 2f))
    }
}

@Composable
private fun quadrantColor(q: Quadrant): Color = when (q) {
    Quadrant.LEADING -> QuoteUp
    Quadrant.WEAKENING -> CatPolicy
    Quadrant.LAGGING -> QuoteDown
    Quadrant.IMPROVING -> CatResults
}

@Composable
private fun RotationChart(sectors: List<SectorRotation>) {
    val measurer = rememberTextMeasurer()
    val axis = Chalk500
    val grid = Hairline
    val colors = Quadrant.entries.associateWith { quadrantColor(it) }
    val labelStyle = NumStyle.copy(fontSize = 9.sp)
    Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
        val all = sectors.flatMap { it.trail + it.now }
        val span = max(1.5, all.maxOf { max(abs(it.ratio - 100), abs(it.momentum - 100)) } * 1.15)
        fun x(r: Double) = ((r - 100 + span) / (2 * span) * size.width).toFloat()
        fun y(m: Double) = ((100 + span - m) / (2 * span) * size.height).toFloat()
        // Quadrant tints and the centre cross.
        val c = Offset(x(100.0), y(100.0))
        drawRect(colors.getValue(Quadrant.LEADING).copy(alpha = 0.06f), topLeft = Offset(c.x, 0f), size = androidx.compose.ui.geometry.Size(size.width - c.x, c.y))
        drawRect(colors.getValue(Quadrant.IMPROVING).copy(alpha = 0.06f), topLeft = Offset(0f, 0f), size = androidx.compose.ui.geometry.Size(c.x, c.y))
        drawRect(colors.getValue(Quadrant.LAGGING).copy(alpha = 0.06f), topLeft = Offset(0f, c.y), size = androidx.compose.ui.geometry.Size(c.x, size.height - c.y))
        drawRect(colors.getValue(Quadrant.WEAKENING).copy(alpha = 0.06f), topLeft = Offset(c.x, c.y), size = androidx.compose.ui.geometry.Size(size.width - c.x, size.height - c.y))
        drawLine(grid, Offset(0f, c.y), Offset(size.width, c.y), 1.5f)
        drawLine(grid, Offset(c.x, 0f), Offset(c.x, size.height), 1.5f)
        for ((q, at) in listOf(Quadrant.IMPROVING to Offset(6f, 4f), Quadrant.LEADING to Offset(size.width - 60f, 4f), Quadrant.LAGGING to Offset(6f, size.height - 16f), Quadrant.WEAKENING to Offset(size.width - 76f, size.height - 16f))) {
            drawText(measurer.measure(q.label, labelStyle.copy(color = colors.getValue(q))), topLeft = at)
        }
        for (s in sectors) {
            val col = colors.getValue(s.quadrant)
            val pts = s.trail.map { Offset(x(it.ratio), y(it.momentum)) }
            for (i in 1 until pts.size) drawLine(col.copy(alpha = 0.25f + 0.6f * i / pts.size), pts[i - 1], pts[i], 2f)
            pts.dropLast(1).forEach { drawCircle(col.copy(alpha = 0.35f), 2.5f, it) }
            val head = pts.last()
            drawCircle(col, 5f, head)
            drawCircle(axis, 5f, head, style = Stroke(1f))
            val text = measurer.measure(s.label, labelStyle.copy(color = col))
            drawText(text, topLeft = Offset((head.x + 6f).coerceAtMost(size.width - text.size.width), head.y - text.size.height / 2f))
        }
    }
}
