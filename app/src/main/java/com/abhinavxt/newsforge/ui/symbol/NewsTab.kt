@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.news.DayMove
import com.abhinavxt.newsforge.core.news.NewsEvent
import com.abhinavxt.newsforge.core.news.NewsFilter
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.core.news.RowPlace
import com.abhinavxt.newsforge.core.news.keepPlace
import com.abhinavxt.newsforge.core.news.savedStories
import com.abhinavxt.newsforge.core.news.versionsLine
import com.abhinavxt.newsforge.core.quote.EventOutcome
import com.abhinavxt.newsforge.core.quote.EventStudyResult
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.model.ArticleSummary
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.moveColor
import com.abhinavxt.newsforge.ui.feed.PriceBook
import com.abhinavxt.newsforge.ui.feed.StoryCard
import com.abhinavxt.newsforge.ui.feed.accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Mono
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import com.abhinavxt.newsforge.ui.util.RelativeTime
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * Holds the reader's place when the lists change: Compose follows the first row in view, and that row may have
 * moved up with a new story. A newly chosen chip starts at the top. Called before the list is laid out, with
 * what was [held] at the last call. Showing or hiding the minor stories needs nothing: no row above moves.
 */
@Composable
internal fun KeepNewsPlace(list: LazyListState, news: NewsState, rows: List<NewsRow>, held: MutableList<Pair<NewsState, List<NewsRow>>>) {
    val (before, oldRows) = held.firstOrNull() ?: (null to emptyList())
    if (before === news && oldRows == rows) return
    Snapshot.withoutReadObservation {
        if (before != null && before !== news) {
            val atTop = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
            val chipChanged = before.filter != news.filter
            // Asking for a place stops a scroll under way, so a new price alone asks for none.
            if (chipChanged || (atTop && rowsAboveChanged(before, news))) {
                list.requestScrollToItem(0)
            } else if (rowsAboveChanged(before, news)) {
                val shown = list.layoutInfo.visibleItemsInfo.mapNotNull { item -> (item.key as? String)?.let { RowPlace(it, item.offset) } }
                val top = shown.firstOrNull()?.key
                // A reader on What matters stays on it, which Compose does by itself.
                if (top == null || !top.startsWith("wm-") || rows.none { it.key == top }) {
                    keepPlace(listedEntries(oldRows), listedEntries(rows), shown)?.let { anchor ->
                        val index = rows.indexOfFirst { it.key == anchor.key }
                        if (index >= 0) list.requestScrollToItem(index, -anchor.offset)
                    }
                }
            }
        }
    }
    held.clear()
    held.add(news to rows)
}

/**
 * A stock's News tab: what matters, one dated list of events each opening in place to its versions, and the
 * minor stories under one line.
 *
 * @param opened ids of the versions of every open entry.
 */
internal fun LazyListScope.newsTab(
    rows: List<NewsRow>,
    news: NewsState,
    moves: Map<String, DayMove>,
    state: SymbolUiState,
    prices: PriceBook,
    studies: Map<String, EventStudyResult>,
    opened: List<String>,
    onSetOpened: (List<String>) -> Unit,
    onSetFilter: (NewsFilter) -> Unit,
    onSetMinorOpen: (Boolean) -> Unit,
    callsOpen: Boolean,
    onSetCallsOpen: (Boolean) -> Unit,
    onOpen: (NewsVersion) -> Unit,
    onSetSaved: (String, Boolean) -> Unit,
    onOpenSymbol: (String) -> Unit,
) {
    val watchlist = state.tier?.let { setOf(state.symbol) }.orEmpty()
    val openIds = opened.toHashSet()
    items(rows, key = { it.key }) { row ->
        when (row) {
            NewsRow.Filters -> FilterChips(news, onSetFilter)
            NewsRow.NoStories -> EmptyState(icon = R.drawable.ic_news, title = "No stories about ${state.symbol} yet", body = "They appear here as they arrive.")
            NewsRow.NoMatch -> EmptyState(
                icon = R.drawable.ic_news,
                title = "No ${news.filter.noun} for ${state.symbol}",
                actionLabel = "Show all news",
                onAction = { onSetFilter(NewsFilter.ALL) },
            )
            NewsRow.MattersTitle -> SectionTitle("What matters", Modifier.semantics(mergeDescendants = true) { heading() }) {
                Text("last 30 days", style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
            is NewsRow.Brokers -> BrokerCard(
                shown = row.shown,
                symbol = state.symbol,
                nowMillis = state.nowMillis,
                // On its own chip there is nothing else to see first.
                open = callsOpen || news.filter == NewsFilter.BROKERS,
                onSetOpen = onSetCallsOpen.takeIf { news.filter != NewsFilter.BROKERS },
                opened = openIds,
                onSetOpened = { onSetOpened(it.toList()) },
                onOpen = onOpen,
                onSetSaved = onSetSaved,
            )
            is NewsRow.Pick -> PickRow(row.event, moves[row.event.key], onOpen)
            NewsRow.MattersNote -> Note("Price moves are for the whole day, not proof of the cause.")
            is NewsRow.Dates -> SectionTitle(row.label, Modifier.semantics(mergeDescendants = true) { heading() }, count = row.count)
            is NewsRow.Entry -> {
                val event = row.event
                val headline = event.headline
                val open = event.versions.size > 1 && event.versions.any { it.id in openIds }
                val saved = event.savedStories()
                Column(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                    StoryCard(
                        article = event.asArticle(saved.isNotEmpty()),
                        nowMillis = state.nowMillis,
                        watchlist = watchlist,
                        onOpen = { onOpen(headline) },
                        // With one saved story a tap unsaves it; with several, each version has its own star. A story
                        // from the web is not stored, so there is nothing to save.
                        onToggleSave = when (saved.size) {
                            0 -> headline.clusterId?.let { id -> { onSetSaved(id, true) } }
                            1 -> ({ onSetSaved(saved.single(), false) })
                            else -> ({ onSetOpened(opened + event.versions.map { it.id }) })
                        },
                        saveLabel = "Saved in ${saved.size} versions, show them".takeIf { saved.size > 1 },
                        // This company's own symbol is inert: opening the page you are already on would look broken.
                        onSelectSymbol = { if (it != state.symbol) onOpenSymbol(it) },
                        onToggleSymbol = {},
                        // Grouped by date here, not by kind, so nothing above the card says what sort of story it is.
                        showCategory = true,
                        prices = prices,
                    )
                    // Stories are measured by their first stored article, which need not be the headline.
                    event.versions.sortedBy { it.at }.firstNotNullOfOrNull { studies[it.id] }?.let { EventStudyLine(it) }
                    if (event.versions.size > 1) {
                        VersionsLine(event, open, state.nowMillis) {
                            val ids = event.versions.map { it.id }
                            onSetOpened(if (open) opened - ids.toSet() else opened + ids)
                        }
                    }
                    if (open) for (version in event.versions) VersionRow(version, state.nowMillis, onOpen, onSetSaved)
                }
            }
            is NewsRow.MinorLine -> MinorLine(row, onSetMinorOpen)
            NewsRow.MinorNote -> Note("Watch lists, price moves under 5%, reference pages and passing mentions.")
        }
    }
}

@Composable
private fun FilterChips(news: NewsState, onSetFilter: (NewsFilter) -> Unit) {
    val scroll = rememberScrollState()
    // Where the chosen chip lies in the strip: its left edge and width.
    var chosenAt by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val gutter = with(LocalDensity.current) { ScreenGutter.roundToPx() }
    // A remembered chip, or one picked from the empty list's button, is brought into view.
    LaunchedEffect(news.filter, chosenAt) {
        val (left, width) = chosenAt ?: return@LaunchedEffect
        if (left < scroll.value || left + width + 2 * gutter > scroll.value + scroll.viewportSize) scroll.animateScrollTo(left)
    }
    ChipStrip(Modifier.nestedScroll(KeepSideways), scroll) {
        for (filter in NewsFilter.entries) {
            val chosen = filter == news.filter
            NfChip(
                label = filter.label,
                selected = chosen,
                onClick = { onSetFilter(filter) },
                modifier = Modifier
                    .onPlaced { if (chosen) chosenAt = it.positionInParent().x.toInt() to it.size.width }
                    .minimumInteractiveComponentSize()
                    .semantics {
                        selected = chosen
                        role = Role.Tab
                    },
                count = news.shown.counts[filter] ?: 0,
            )
        }
    }
}

/** A flick past the end of the chips stays there: left over, it would change the stock's tab. */
private val KeepSideways = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = Offset(available.x, 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity) = Velocity(available.x, 0f)
}

/** One of What matters: when, what kind, the headline and the stock's move that day. */
@Composable
private fun PickRow(event: NewsEvent, move: DayMove?, onOpen: (NewsVersion) -> Unit) {
    // With large text the figure has no room beside the headline.
    val stacked = LocalDensity.current.fontScale > 1.3f
    val headline = @Composable { modifier: Modifier ->
        Column(modifier) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(PICK_DATE.format(Instant.ofEpochMilli(event.firstAt).atZone(MarketClock.ZONE)), style = MaterialTheme.typography.labelSmall, color = Chalk500)
                Text(event.kind.label, style = MaterialTheme.typography.labelSmall, color = event.kind.accent)
            }
            Text(event.headline.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
    val row = Modifier
        .fillMaxWidth()
        .clickable(role = Role.Button) { onOpen(event.headline) }
        .heightIn(min = 48.dp)
        .padding(horizontal = ScreenGutter + 2.dp, vertical = 6.dp)
    if (stacked) {
        Column(row) {
            headline(Modifier)
            move?.let { MoveText(it) }
        }
    } else {
        Row(row, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            headline(Modifier.weight(1f))
            move?.let { MoveText(it) }
        }
    }
}

@Composable
private fun MoveText(move: DayMove) {
    val words = move.words
    // To one decimal, as shown, so a move that reads as nothing is not called a rise.
    val size = String.format(Locale.US, "%.1f", abs(move.percent))
    val spoken = when {
        size == "0.0" -> "unchanged $words"
        move.percent > 0 -> "up $size percent $words"
        else -> "down $size percent $words"
    }
    Text(
        "${signed(move.percent)} $words",
        Modifier.clearAndSetSemantics { contentDescription = spoken },
        style = MaterialTheme.typography.labelMedium,
        fontFamily = Mono,
        color = moveColor(move.percent, decimals = 1),
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(horizontal = ScreenGutter + 2.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun MinorLine(row: NewsRow.MinorLine, onSetOpen: (Boolean) -> Unit) {
    val words = if (row.count == 1) "1 minor story" else "${row.count} minor stories"
    val action = "${if (row.open) "Hide" else "Show"} $words"
    FlowRow(
        Modifier.fillMaxWidth().padding(start = ScreenGutter + 2.dp, end = ScreenGutter, top = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(words, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(
            onClick = { onSetOpen(!row.open) },
            modifier = Modifier.heightIn(min = 48.dp).semantics {
                contentDescription = action
                stateDescription = if (row.open) "Expanded" else "Collapsed"
            },
        ) {
            Text(if (row.open) "Hide" else "Show", Modifier.clearAndSetSemantics {})
        }
    }
}

private val PICK_DATE = DateTimeFormatter.ofPattern("d MMM", Locale.US)

private fun NewsEvent.asArticle(anySaved: Boolean) = ArticleSummary(
    id = headline.id,
    clusterId = headline.clusterId ?: headline.id,
    title = headline.title,
    summary = headline.detail,
    link = headline.link,
    sourceName = headline.source,
    category = kind,
    tier = headline.tier,
    feedKind = headline.feedKind,
    publishedAt = firstAt,
    symbols = headline.tags,
    outletCount = sites,
    // The versions line says how many carried it.
    otherSources = emptyList(),
    read = headline.read,
    saved = anySaved,
)

@Composable
private fun VersionsLine(event: NewsEvent, open: Boolean, nowMillis: Long, onToggle: () -> Unit) {
    val latest = event.latestAt.takeIf { it > event.firstAt }?.let { RelativeTime.ago(it, nowMillis) }
    val action = "${if (open) "Hide" else "Show"} all ${event.versions.size} versions of ${event.headline.title}"
    // The button drops under the words when the two do not fit on a line.
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(versionsLine(event, latest), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(
            onClick = onToggle,
            modifier = Modifier.heightIn(min = 48.dp).semantics {
                contentDescription = action
                stateDescription = if (open) "Expanded" else "Collapsed"
            },
        ) {
            Text(if (open) "Hide" else "Show all", Modifier.clearAndSetSemantics {})
        }
    }
}

@Composable
internal fun VersionRow(version: NewsVersion, nowMillis: Long, onOpen: (NewsVersion) -> Unit, onSetSaved: (String, Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(version) }.heightIn(min = 48.dp).padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                listOfNotNull(if (version.feedKind.isNse) "NSE filing" else version.source, version.at?.let { RelativeTime.format(it, nowMillis) }).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = Chalk500,
            )
            Text(
                version.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (version.read) FontWeight.Normal else FontWeight.Medium,
                color = if (version.read) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
        }
        version.clusterId?.let { id ->
            IconButton(onClick = { onSetSaved(id, !version.saved) }) {
                Icon(
                    painter = painterResource(if (version.saved) R.drawable.ic_star else R.drawable.ic_star_border),
                    contentDescription = if (version.saved) "Remove from saved" else "Save",
                    tint = if (version.saved) MaterialTheme.colorScheme.primary else Chalk500,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/**
 * What the stock did after this story, in one line.
 *
 * Under the card rather than inside it, because it is a claim of a different kind: the
 * card reports what was published and this reports what followed, and the two should not
 * read as one sentence.
 *
 * The abnormal figure leads where there is one. "Up 2.1%" after a filing on a morning the
 * whole market is up 2% is a stock that did nothing, and the raw number alone would say
 * the opposite — which is the mistake this whole feature exists to prevent.
 */
@Composable
private fun EventStudyLine(study: EventStudyResult) {
    val outcome = study.settled ?: study.outcomes.lastOrNull() ?: return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "AFTER",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = Chalk500,
        )
        Text(
            text = signed(outcome.percent),
            style = MaterialTheme.typography.labelMedium,
            fontFamily = Mono,
            fontWeight = FontWeight.SemiBold,
            color = if (outcome.percent >= 0) QuoteUp else QuoteDown,
        )
        Text(
            text = detail(outcome),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun detail(outcome: EventOutcome): String = buildString {
    append("in ")
    append(outcome.horizon.label)
    outcome.abnormalPercent?.let { abnormal ->
        append(" · ")
        append(String.format(Locale.US, "%+.1f", abnormal))
        append(" pts vs market")
    }
    // Said plainly rather than left to be inferred from the clock. A figure taken before
    // its window closed is a partial reading, and reporting it as though it were the
    // answer is how a 09:35 glance becomes a decision.
    if (!outcome.complete) append(" · so far")
}

private fun signed(percent: Double): String = String.format(Locale.US, "%+.1f%%", percent)
