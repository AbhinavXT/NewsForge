package com.abhinavxt.newsforge.core.news

/** What one chip shows: the dated list, what is folded under it, and the count on each chip. */
data class NewsShown(
    val dated: List<NewsEvent> = emptyList(),
    /** Under one line at the end of the list; only [NewsFilter.ALL] has any. */
    val minor: List<NewsEvent> = emptyList(),
    val counts: Map<NewsFilter, Int> = emptyMap(),
) {
    companion object {
        fun of(events: List<NewsEvent>, filter: NewsFilter): NewsShown {
            val (minor, dated) = events.filter(filter::shows).partition { filter == NewsFilter.ALL && it.minor }
            return NewsShown(dated, minor, NewsFilter.entries.associateWith { chip -> events.count(chip::shows) })
        }
    }
}
