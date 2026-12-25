package com.abhinavxt.newsforge.ui.heatmap

import com.abhinavxt.newsforge.ui.components.UpdatedAgo
import com.abhinavxt.newsforge.ui.components.PullFill
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.rollup.HeatTile
import com.abhinavxt.newsforge.core.rollup.Heatmap
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Delta
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/** Which set of stocks the map covers. [index] is NSE's name for it. */
enum class HeatUniverse(val label: String, val index: String) {
    NIFTY50("Nifty 50", "NIFTY 50"),
    NIFTY500("Nifty 500", "NIFTY 500"),
    BANK("Bank", "NIFTY BANK"),
    IT("IT", "NIFTY IT"),
    MINE("My list", "NIFTY 500"),
}

data class HeatmapUiState(
    val universe: HeatUniverse = HeatUniverse.NIFTY50,
    val grouped: Boolean = true,
    val loading: Boolean = true,
    val failed: Boolean = false,
    val tiles: List<HeatTile> = emptyList(),
    /** Followed names the index rows did not carry: smaller than the Nifty 500. */
    val missing: List<String> = emptyList(),
    val atMillis: Long? = null,
)

class HeatmapViewModel(
    private val market: MarketDataRepository,
    private val news: NewsRepository,
) : ViewModel() {

    private val state = MutableStateFlow(HeatmapUiState())
    val uiState: StateFlow<HeatmapUiState> = state.asStateFlow()
    private var job: Job? = null

    init {
        load()
    }

    fun setUniverse(universe: HeatUniverse) {
        if (universe == state.value.universe) return
        state.update { it.copy(universe = universe, tiles = emptyList(), missing = emptyList()) }
        load()
    }

    fun toggleGrouped() = state.update { it.copy(grouped = !it.grouped) }

    fun load() {
        job?.cancel()
        val universe = state.value.universe
        job = viewModelScope.launch {
            state.update { it.copy(loading = true, failed = false) }
            val rows = try {
                market.indexRows(universe.index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            var tiles = rows?.let { Heatmap.tiles(it, SeedSymbols.SECTORS::sectorOf) }.orEmpty()
            var missing = emptyList<String>()
            if (universe == HeatUniverse.MINE) {
                val followed = news.watchlist().first().map { it.uppercase(Locale.US) }.toSet()
                missing = (followed - tiles.map { it.symbol }.toSet()).sorted()
                tiles = tiles.filter { it.symbol in followed }
            }
            state.update {
                if (it.universe != universe) it
                else it.copy(
                    loading = false,
                    failed = rows == null,
                    tiles = if (rows == null) it.tiles else tiles,
                    missing = missing,
                    atMillis = if (rows != null) System.currentTimeMillis() else it.atMillis,
                )
            }
        }
    }

    companion object {
        fun factory(market: MarketDataRepository, news: NewsRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { HeatmapViewModel(market, news) }
        }
    }
}

/**
 * The market as a map: each stock a tile sized by free-float value and coloured by today's
 * move, grouped into sector blocks. Tap a tile to open the stock.
 */
@Composable
fun HeatmapScreen(
    state: HeatmapUiState,
    onSetUniverse: (HeatUniverse) -> Unit,
    onToggleGrouped: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSymbol: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                ScreenHeader(
                    title = "Heatmap",
                    subtitle = if (state.tiles.isNotEmpty()) {
                        val adv = state.tiles.count { it.changePercent > 0 }
                        val dec = state.tiles.count { it.changePercent < 0 }
                        "${state.tiles.size} stocks · $adv up · $dec down · weighted %+.2f%%"
                            .format(Locale.US, Heatmap.weighted(state.tiles))
                    } else null,
                    onBack = onBack,
                    actions = {
                        IconCircleButton(R.drawable.ic_refresh, "Refresh", onClick = onRefresh)
                    },
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ChipStrip {
                for (u in HeatUniverse.entries) NfChip(u.label, selected = state.universe == u, onClick = { onSetUniverse(u) })
                NfChip("By sector", selected = state.grouped, onClick = onToggleGrouped)
            }
            NfPullToRefresh(state.loading, onRefresh, Modifier.weight(1f)) {
                PullFill {
                    if (state.tiles.isEmpty()) {
                        if (!state.loading) {
                            EmptyState(
                                icon = R.drawable.ic_chart,
                                title = if (state.universe == HeatUniverse.MINE) "None of your list is in the Nifty 500" else "No prices just now",
                                body = if (state.failed) "NSE did not answer. Try again in a moment." else null,
                                actionLabel = "Try again",
                                onAction = onRefresh,
                            )
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            state.atMillis?.let { UpdatedAgo(it) }
                            Legend()
                            HeatCanvas(
                                tiles = state.tiles,
                                grouped = state.grouped && (state.universe != HeatUniverse.MINE || state.tiles.size > 12),
                                onOpenSymbol = onOpenSymbol,
                                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                            if (state.missing.isNotEmpty()) {
                                Text(
                                    "Not shown (outside the Nifty 500): " + state.missing.joinToString(", "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Chalk500,
                                    modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Legend() {
    Row(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 2.dp)) {
        Text("Area: free-float value. Colour: today's move, full at ±3%.", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.weight(1f))
        Delta(-3.0)
        Text("  ", style = MaterialTheme.typography.labelSmall)
        Delta(3.0)
    }
}

@Composable
private fun HeatCanvas(
    tiles: List<HeatTile>,
    grouped: Boolean,
    onOpenSymbol: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val up = QuoteUp
    val down = QuoteDown
    val flat = MaterialTheme.colorScheme.surfaceVariant
    val edge = MaterialTheme.colorScheme.background
    val ink = Color.White
    // Pale tiles take the theme's text colour: white on a near-flat tile vanishes in light mode.
    val paleInk = MaterialTheme.colorScheme.onSurface
    BoxWithConstraints(modifier) {
        val aspect = (constraints.maxWidth.toDouble() / constraints.maxHeight.coerceAtLeast(1)).coerceIn(0.2, 5.0)
        val groups = remember(tiles, grouped, aspect) { Heatmap.layout(tiles, grouped, aspect) }
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(groups) {
                    detectTapGestures { tap ->
                        val fx = tap.x / size.width
                        val fy = tap.y / size.height
                        groups.flatMap { it.tiles }.firstOrNull { (_, r) ->
                            fx >= r.x && fx <= r.x + r.w && fy >= r.y && fy <= r.y + r.h
                        }?.let { onOpenSymbol(it.first.symbol) }
                    }
                },
        ) {
            for (group in groups) {
                for ((tile, r) in group.tiles) {
                    val t = (tile.changePercent / FULL_AT).coerceIn(-1.0, 1.0).toFloat()
                    val fill = if (t >= 0) lerp(flat, up, t) else lerp(flat, down, -t)
                    val topLeft = Offset((r.x * size.width).toFloat(), (r.y * size.height).toFloat())
                    val box = Size((r.w * size.width).toFloat(), (r.h * size.height).toFloat())
                    drawRect(fill, topLeft, box)
                    drawRect(edge, topLeft, box, style = Stroke(width = 1.5f))
                    if (box.width > 56f && box.height > 34f) {
                        val big = box.width > 160f && box.height > 90f
                        val label = measurer.measure(
                            tile.symbol + "\n" + "%+.2f%%".format(Locale.US, tile.changePercent),
                            style = TextStyle(color = if (kotlin.math.abs(t) < 0.45f) paleInk else ink, fontSize = if (big) 13.sp else 10.sp, fontWeight = FontWeight.SemiBold),
                            overflow = TextOverflow.Clip,
                            maxLines = 2,
                            constraints = Constraints(maxWidth = (box.width - 8f).toInt().coerceAtLeast(1), maxHeight = (box.height - 4f).toInt().coerceAtLeast(1)),
                        )
                        drawText(label, topLeft = topLeft + Offset(5f, 3f))
                    }
                }
                if (grouped) {
                    val r = group.rect
                    val topLeft = Offset((r.x * size.width).toFloat(), (r.y * size.height).toFloat())
                    drawRect(edge, topLeft, Size((r.w * size.width).toFloat(), (r.h * size.height).toFloat()), style = Stroke(width = 5f))
                    if (r.w * size.width > 120 && r.h * size.height > 60) {
                        val head = measurer.measure(
                            group.label.uppercase(Locale.US) + " %+.1f%%".format(Locale.US, group.changePercent),
                            style = TextStyle(color = paleInk.copy(alpha = 0.75f), fontSize = 9.sp, fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = (r.w * size.width - 8).toInt().coerceAtLeast(1)),
                        )
                        drawText(head, topLeft = Offset(topLeft.x + 5f, topLeft.y + (r.h * size.height).toFloat() - head.size.height - 3f))
                    }
                }
            }
        }
    }
}

private const val FULL_AT = 3.0
