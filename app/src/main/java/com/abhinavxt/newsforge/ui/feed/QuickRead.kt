package com.abhinavxt.newsforge.ui.feed

import com.abhinavxt.newsforge.data.model.ScoredArticle

/** One line of the quick read: the top story, and how many others on the same company it stands for. */
data class QuickLine(val story: ScoredArticle, val symbol: String?, val followed: Boolean, val more: Int)

/** Boils a pile of unread stories down to one page of headlines. */
object QuickRead {
    const val MAX_LINES = 15

    /** So a long watchlist cannot push out the day's big news. */
    private const val MAX_FOLLOWED = 8

    /** So results season does not fill the page with results. */
    private const val MAX_PER_CATEGORY = 3

    /** @param stories in rank order. Followed companies come first, then the rest, each in that order. */
    fun build(stories: List<ScoredArticle>, watchlist: Set<String>): List<QuickLine> {
        val lines = stories
            .groupBy { s -> symbolOf(s, watchlist) ?: s.article.clusterId }
            .values.map { group ->
                val symbol = symbolOf(group.first(), watchlist)
                QuickLine(group.first(), symbol, symbol != null && symbol in watchlist, group.size - 1)
            }
        val perCategory = HashMap<Any, Int>()
        val (picked, passed) = lines.partition { line ->
            val key: Any = if (line.followed) "followed" else line.story.article.category
            perCategory.merge(key, 1, Int::plus)!! <= if (line.followed) MAX_FOLLOWED else MAX_PER_CATEGORY
        }
        // The caps are for variety; with nothing else to show, the ones they held back fill the page.
        val chosen = (picked.filter { it.followed } + picked.filterNot { it.followed } + passed).take(MAX_LINES).toSet()
        return lines.filter { it in chosen }.sortedByDescending { it.followed }
    }

    private fun symbolOf(s: ScoredArticle, watchlist: Set<String>): String? =
        s.article.symbols.firstOrNull { it in watchlist } ?: s.article.symbols.firstOrNull()
}
