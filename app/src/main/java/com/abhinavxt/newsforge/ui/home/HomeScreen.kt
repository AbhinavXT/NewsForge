package com.abhinavxt.newsforge.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.home.HomePins
import com.abhinavxt.newsforge.core.home.HomeSection
import com.abhinavxt.newsforge.data.HomeIndex
import com.abhinavxt.newsforge.data.HomePreferences
import com.abhinavxt.newsforge.ui.components.NfPullToRefresh
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.formatMove
import com.abhinavxt.newsforge.ui.components.moveColor
import com.abhinavxt.newsforge.ui.nav.Detail
import com.abhinavxt.newsforge.ui.nav.Tab
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import java.util.Locale

/** Where the home page can take the reader. */
class HomeActions(
    val openSettings: () -> Unit,
    val openStock: (String) -> Unit,
    val openHoldings: () -> Unit,
    val openZerodha: () -> Unit,
    val openPaper: () -> Unit,
    val openIpo: (Int, String) -> Unit,
    val openIpos: () -> Unit,
    val openCalendar: () -> Unit,
    val openScans: () -> Unit,
    val openChart: (String) -> Unit,
    val openPin: (Detail) -> Unit,
    val openTab: (Tab) -> Unit,
    val signIn: () -> Unit,
)

/** The sections drawn as rows of the page. */
private val IN_PAGE = HomeSection.entries - HomeSection.INDICES

@Composable
fun HomeScreen(model: HomeViewModel, names: PinNames, actions: HomeActions, modifier: Modifier = Modifier) {
    val layout by model.layout.collectAsStateWithLifecycle()
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    var customising by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    val shown = layout
    // With nothing pinned there is no row for shortcuts, not even an empty one.
    val rows = shown?.shownSections?.filter { it in IN_PAGE && (it != HomeSection.PINS || HomePins.shown(shown.pins).isNotEmpty()) }.orEmpty()
    // The list holds its place by what is at the top, so a section switched back on above that
    // would be out of sight: a change of sections starts the page from the top.
    val order = shown?.let { (listOf(HomeSection.INDICES).filter { it in shown.shownSections } + rows).joinToString { it.id } }
    var seenOrder by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(order) {
        if (order == null) return@LaunchedEffect
        if (seenOrder != null && seenOrder != order) list.scrollToItem(0)
        seenOrder = order
    }

    Column(modifier.fillMaxSize()) {
        HomeHeader(model, shown?.shownSections?.contains(HomeSection.INDICES) == true, { customising = true }, actions.openSettings)
        message?.let {
            val colors = MaterialTheme.colorScheme
            Text(
                it.text,
                style = MaterialTheme.typography.labelMedium,
                color = if (it.error) colors.onErrorContainer else colors.onSecondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (it.error) colors.errorContainer else colors.secondaryContainer)
                    .padding(horizontal = ScreenGutter, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (shown == null) return@Column
        val chart = shown.chartShown(HomePreferences.HEADER_INDICES)
        val indicesInPage = largeText() && HomeSection.INDICES in shown.shownSections
        Box(Modifier.fillMaxSize()) {
            NfPullToRefresh(refreshing, model::refresh) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = list,
                    // Room for the last row to scroll clear of the floating button.
                    contentPadding = PaddingValues(bottom = if (chart) 88.dp else 24.dp),
                ) {
                    if (indicesInPage) item(key = HomeSection.INDICES.id) { LargeIndices(model) }
                    items(rows, key = { it.id }) { section ->
                        when (section) {
                            HomeSection.ACCOUNT -> AccountSection(model, actions.openHoldings, actions.openZerodha, actions.openPaper, actions.signIn)
                            HomeSection.LISTS -> ListsSection(model, shown, actions.openStock, actions.openScans) { customising = true }
                            HomeSection.EVENTS -> EventsSection(model, shown, actions.openStock, actions.openIpo, actions.openIpos, actions.openCalendar) {
                                val before = rows.indexOf(HomeSection.EVENTS)
                                list.animateScrollToItem(before + if (indicesInPage) 1 else 0)
                            }
                            HomeSection.PINS -> PinnedSection(model, shown, names) { target ->
                                when (target) {
                                    is PinTarget.Open -> actions.openPin(target.detail)
                                    is PinTarget.Switch -> actions.openTab(target.tab)
                                }
                            }
                            HomeSection.INDICES -> Unit
                        }
                    }
                    item(key = "customise") {
                        OutlinedButton(
                            onClick = { customising = true },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 20.dp).heightIn(min = 48.dp),
                        ) { Text("Customise home") }
                    }
                }
            }
            if (chart) {
                FloatingActionButton(
                    onClick = { actions.openChart(shown.chartSymbol) },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                    shape = androidx.compose.foundation.shape.CircleShape,
                ) {
                    Icon(painterResource(R.drawable.ic_chart), contentDescription = "Chart of ${shown.chartSymbol}")
                }
            }
        }
    }

    if (customising && shown != null) {
        CustomiseHomeSheet(shown, names, model::update, model::reset) { customising = false }
    }
}

/** The chosen indices and the two buttons. With large text only the title and buttons stay at the top. */
@Composable
private fun HomeHeader(model: HomeViewModel, showIndices: Boolean, onCustomise: () -> Unit, onSettings: () -> Unit) {
    val beside = showIndices && !largeText()
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = ScreenGutter + 2.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val indices = if (beside) model.indices.collectAsStateWithLifecycle().value else emptyList()
        if (indices.isEmpty()) {
            Text(
                "Home",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
        }
        indices.forEach { IndexFigure(it, Modifier.weight(1f)) }
        Row {
            HeaderButton(R.drawable.ic_edit, "Customise home", onCustomise)
            HeaderButton(R.drawable.ic_settings_gear, "Settings", onSettings)
        }
    }
}

/** The indices on their own lines, scrolling with the page so that large text does not fill the top of it. */
@Composable
private fun LargeIndices(model: HomeViewModel) {
    val indices by model.indices.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter + 2.dp)) {
        indices.forEach { IndexFigure(it, Modifier.fillMaxWidth().padding(bottom = 8.dp)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HeaderButton(icon: Int, label: String, onClick: () -> Unit) {
    // A long press names the button for those who see it.
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        // IconButton for its 48 dp touch target.
        IconButton(onClick = onClick) {
            Icon(painterResource(icon), contentDescription = label, tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun IndexFigure(index: HomeIndex, modifier: Modifier) {
    val last = index.last
    val percent = index.changePercent
    val color = percent?.let { moveColor(it) } ?: MaterialTheme.colorScheme.onBackground
    val moved = if (last != null && percent != null) points(last, percent) else null
    val spoken = listOfNotNull(
        index.name,
        last?.let { price(it) } ?: "not available yet",
        moved?.let { "${spokenMove(percent!!)}, ${String.format(Locale.US, "%.2f", kotlin.math.abs(it))} points" },
    ).joinToString(", ")
    Column(modifier.clearAndSetSemantics { contentDescription = spoken }) {
        Text(index.name, style = MaterialTheme.typography.labelMedium, color = Chalk500, maxLines = 2)
        Text(last?.let { price(it) } ?: "—", style = NumStyle.copy(fontSize = 16.sp, lineHeight = 21.sp), color = color)
        if (moved != null) {
            Text("${formatMove(moved, suffix = "")} (${String.format(Locale.US, "%.2f", kotlin.math.abs(percent!!))}%)", style = NumStyle.copy(fontSize = 11.5.sp), color = color)
        }
    }
}
