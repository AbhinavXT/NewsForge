package com.abhinavxt.newsforge.core.news

/** What one chip shows: the dated list, what is folded under it, and the count on each chip. */
data class NewsShown(
    val dated: List<NewsEvent> = emptyList(),
    /** Under one line at the end of the list; only [NewsFilter.ALL] has any. */
    val minor: List<NewsEvent> = emptyList(),
    val counts: Map<NewsFilter, Int> = emptyMap(),
) {
    companion object {
        /**
         * On the chips with the broker card, a story leaves the list when the card holds every one of its
         * versions, and each of the card's calls is counted in its place.
         */
        fun of(events: List<NewsEvent>, filter: NewsFilter, card: BrokerShown? = null): NewsShown {
            val held = card?.view?.versionIds.orEmpty()
            fun listed(chip: NewsFilter) = events.filter { e -> chip.shows(e) && !(chip.hasCard && e.versions.all { it.id in held }) }
            val (minor, dated) = listed(filter).partition { filter == NewsFilter.ALL && it.minor }
            val calls = card?.listed ?: 0
            return NewsShown(dated, minor, NewsFilter.entries.associateWith { chip -> listed(chip).size + if (chip.hasCard) calls else 0 })
        }
    }
}
