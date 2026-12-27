package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.CategoryGroup
import com.abhinavxt.newsforge.core.notify.AlertCandidate

/** News on a holding, set beside the reason the reader gave for owning it. */
data class ThesisNudge(val key: String, val symbol: String, val title: String, val detail: String)

object ThesisCheck {

    /** One a day for each holding with a written reason, for the weightiest company news on it. */
    /** [noted] are the reasons written for stocks not held. */
    fun nudges(holdings: List<Holding>, stories: List<AlertCandidate>, day: Long, sent: Set<String>, noted: Map<String, String> = emptyMap()): List<ThesisNudge> =
        (noted + holdings.mapNotNull { h -> h.reasonText?.let { h.symbol to it } }).mapNotNull { (symbol, reason) ->
            val key = "thesis#$symbol#$day"
            if (key in sent) return@mapNotNull null
            // A story naming many companies is seldom about this one.
            val story = stories.filter { symbol in it.symbols && it.symbols.size <= 2 && matters(it.category) }
                .maxByOrNull { it.category.weight } ?: return@mapNotNull null
            ThesisNudge(key, symbol, "$symbol: does your reason still hold?", "${story.title}\n$reason")
        }

    private fun matters(c: Category) =
        c.group == CategoryGroup.RESULTS || (c.group == CategoryGroup.MOVERS && c != Category.DIVIDEND)
}
