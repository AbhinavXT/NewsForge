package com.abhinavxt.newsforge.ui.symbol

import com.abhinavxt.newsforge.core.news.BrokerShown
import com.abhinavxt.newsforge.core.news.NewsEvent
import com.abhinavxt.newsforge.core.news.NewsFilter
import com.abhinavxt.newsforge.core.news.NewsShown

/** The News tab's lists; see [SymbolViewModel.newsState]. */
data class NewsState(
    val events: List<NewsEvent> = emptyList(),
    val loaded: Boolean = false,
    val filter: NewsFilter = NewsFilter.ALL,
    val shown: NewsShown = NewsShown(),
    /** [NewsShown.dated] under its dates. */
    val sections: List<TimelineSection> = emptyList(),
    /** What matters; empty when it is not shown. */
    val picks: List<NewsEvent> = emptyList(),
    /** The broker calls, whatever chip is chosen; null until read. */
    val brokers: BrokerShown? = null,
) {
    /** The broker card of the chosen chip; null when it has none. */
    val card: BrokerShown? get() = brokers?.takeIf { filter.hasCard && it.listed > 0 }

    companion object {
        fun of(events: List<NewsEvent>, filter: NewsFilter, picks: List<NewsEvent>, nowMillis: Long, brokers: BrokerShown? = null): NewsState {
            val shown = NewsShown.of(events, filter, brokers)
            return NewsState(
                events = events,
                loaded = true,
                filter = filter,
                shown = shown,
                sections = SymbolTimeline.sections(shown.dated, nowMillis),
                picks = picks.takeIf { filter == NewsFilter.ALL }.orEmpty(),
                brokers = brokers,
            )
        }
    }
}

/** Whether anything that takes room in or above the list changed; the reader's place is kept only then. */
internal fun rowsAboveChanged(before: NewsState, news: NewsState): Boolean =
    before.events !== news.events || before.picks != news.picks || before.card?.outline() != news.card?.outline()

/** A row of the News tab. [key] holds the reader's place, so it names one row in any list. */
sealed class NewsRow(val key: String) {
    data object Filters : NewsRow("filters")
    data object NoStories : NewsRow("no-news")
    data object NoMatch : NewsRow("no-match")
    data object MattersTitle : NewsRow("wm-title")
    data class Pick(val event: NewsEvent) : NewsRow("wm-${event.key}")
    data object MattersNote : NewsRow("wm-note")
    data class Brokers(val shown: BrokerShown) : NewsRow("brokers")
    data class Dates(val label: String, val count: Int) : NewsRow("h-$label")
    data class Entry(val event: NewsEvent) : NewsRow(event.key)
    data class MinorLine(val count: Int, val open: Boolean) : NewsRow("minor")
    data object MinorNote : NewsRow("minor-note")
}

/** The tab, top to bottom. */
fun newsRows(news: NewsState, minorOpen: Boolean): List<NewsRow> = buildList {
    if (!news.loaded) return@buildList
    val card = news.card
    if (news.events.isEmpty() && (news.brokers?.listed ?: 0) == 0) {
        add(NewsRow.NoStories)
        return@buildList
    }
    add(NewsRow.Filters)
    if (news.shown.dated.isEmpty() && news.shown.minor.isEmpty() && card == null) add(NewsRow.NoMatch)
    if (news.picks.isNotEmpty()) {
        add(NewsRow.MattersTitle)
        news.picks.forEach { add(NewsRow.Pick(it)) }
        add(NewsRow.MattersNote)
    }
    card?.let { add(NewsRow.Brokers(it)) }
    for (section in news.sections) {
        add(NewsRow.Dates(section.label, section.events.size))
        section.events.forEach { add(NewsRow.Entry(it)) }
    }
    if (news.shown.minor.isNotEmpty()) {
        add(NewsRow.MinorLine(news.shown.minor.size, minorOpen))
        if (minorOpen) {
            add(NewsRow.MinorNote)
            news.shown.minor.forEach { add(NewsRow.Entry(it)) }
        }
    }
}

/** The entries of the dated list and the opened minor line, in order. */
fun listedEntries(rows: List<NewsRow>): List<NewsEvent> = rows.mapNotNull { (it as? NewsRow.Entry)?.event }
