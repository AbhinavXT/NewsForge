package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.CategoryGroup

/** A company's own doings: an order, a deal, a payout, a regulator, a rating, its board or its funds. */
internal val Category.isCompanyEvent: Boolean get() = group == CategoryGroup.MOVERS

/** Whether a broker's call is among the stories. A round-up of four or more companies is not a call. */
internal val NewsEvent.isBrokerCall: Boolean
    get() = versions.any { !it.feedKind.isNse && it.named.size < 4 && EventFacts.isBrokerCall(it.title, it.category) }

/** The chips above a stock's news. Only [ALL] shows minor entries, and it shows every entry. */
enum class NewsFilter(
    val label: String,
    /** What an empty list says there is none of. */
    val noun: String,
) {
    ALL("All", "stories"),
    EVENTS("Company events", "company events"),
    RESULTS("Results", "results stories"),
    BROKERS("Broker calls", "broker calls"),
    FILINGS("Filings", "filings");

    /** Whether the broker card stands among what this chip shows. */
    val hasCard: Boolean get() = this == ALL || this == BROKERS

    fun shows(e: NewsEvent): Boolean = this == ALL || !e.minor && when (this) {
        // The two that read as the company's own doings hold nothing of another's.
        EVENTS -> e.about && e.kind.isCompanyEvent
        RESULTS -> e.about && e.kind == Category.RESULTS
        BROKERS -> e.isBrokerCall
        // A calendar notice comes from the exchange too.
        else -> e.filings > 0 || e.versions.any { it.feedKind.isNse }
    }

    companion object {
        /** The filter a preference holds; [ALL] for none or one this version does not know. */
        fun of(name: String?): NewsFilter = entries.firstOrNull { it.name == name } ?: ALL
    }
}
