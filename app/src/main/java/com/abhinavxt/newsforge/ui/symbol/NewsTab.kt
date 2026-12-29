@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.abhinavxt.newsforge.ui.symbol

import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.news.NewsEvent
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.core.news.RowPlace
import com.abhinavxt.newsforge.core.news.keepPlace
import com.abhinavxt.newsforge.core.news.savedStories
import com.abhinavxt.newsforge.core.news.versionsLine
import com.abhinavxt.newsforge.core.quote.EventOutcome
import com.abhinavxt.newsforge.core.quote.EventStudyResult
import com.abhinavxt.newsforge.data.model.ArticleSummary
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.feed.PriceBook
import com.abhinavxt.newsforge.ui.feed.StoryCard
import com.abhinavxt.newsforge.ui.feed.accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Mono
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import com.abhinavxt.newsforge.ui.util.RelativeTime

/**
 * Holds the reader's place when the entries change: Compose follows the first row in view, and that row may have
 * moved up with a new story. Called before the list is laid out, with the [held] entries of the last call.
 */
@Composable
internal fun KeepNewsPlace(list: LazyListState, news: NewsState, state: SymbolUiState, held: MutableList<List<NewsEvent>>) {
    val before = held.firstOrNull()
    if (before === news.events) return
    Snapshot.withoutReadObservation {
        if (before != null && list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) {
            list.requestScrollToItem(0)
        } else if (before != null) {
            val shown = list.layoutInfo.visibleItemsInfo.mapNotNull { item -> (item.key as? String)?.let { RowPlace(it, item.offset) } }
            keepPlace(before, news.events, shown)?.let { anchor ->
                val index = rowKeys(news, state).indexOf(anchor.key)
                if (index >= 0) list.requestScrollToItem(index, -anchor.offset)
            }
        }
    }
    held.clear()
    held.add(news.events)
}

/** The keys of [newsTab]'s rows, in order. */
private fun rowKeys(news: NewsState, state: SymbolUiState): List<String> = buildList {
    if (!state.summary?.byCategory.isNullOrEmpty()) add("coverage")
    for (section in SymbolTimeline.sections(news.events, state.nowMillis)) {
        add("h-${section.label}")
        section.events.forEach { add(it.key) }
    }
}

/**
 * A stock's News tab: one dated list of events, each opening in place to its versions.
 *
 * @param opened ids of the versions of every open entry.
 */
internal fun LazyListScope.newsTab(
    news: NewsState,
    state: SymbolUiState,
    prices: PriceBook,
    studies: Map<String, EventStudyResult>,
    opened: List<String>,
    onSetOpened: (List<String>) -> Unit,
    onOpen: (NewsVersion) -> Unit,
    onSetSaved: (String, Boolean) -> Unit,
    onOpenSymbol: (String) -> Unit,
) {
    val counts = state.summary?.byCategory.orEmpty()
    if (counts.isNotEmpty()) item(key = "coverage") {
        // Four regulatory items in a quarter reads very differently from four
        // headlines met a fortnight apart.
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for ((category, count) in counts) Pill("$count ${category.label.lowercase()}", category.accent)
        }
    }
    if (news.loaded && news.events.isEmpty()) item(key = "no-news") {
        EmptyState(icon = R.drawable.ic_news, title = "No stories about ${state.symbol} yet", body = "They appear here as they arrive.")
    }
    val watchlist = state.tier?.let { setOf(state.symbol) }.orEmpty()
    val openIds = opened.toHashSet()
    for (section in SymbolTimeline.sections(news.events, state.nowMillis)) {
        item(key = "h-${section.label}") {
            SectionTitle(section.label, Modifier.semantics(mergeDescendants = true) { heading() }, count = section.events.size)
        }
        items(section.events, key = { it.key }) { event ->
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
    }
}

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
private fun VersionRow(version: NewsVersion, nowMillis: Long, onOpen: (NewsVersion) -> Unit, onSetSaved: (String, Boolean) -> Unit) {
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
        append(String.format(java.util.Locale.US, "%+.1f", abnormal))
        append(" pts vs market")
    }
    // Said plainly rather than left to be inferred from the clock. A figure taken before
    // its window closed is a partial reading, and reporting it as though it were the
    // answer is how a 09:35 glance becomes a decision.
    if (!outcome.complete) append(" · so far")
}

private fun signed(percent: Double): String = String.format(java.util.Locale.US, "%+.1f%%", percent)
