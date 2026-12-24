package com.abhinavxt.newsforge.core.plan

/** What went wrong with a trade, in the trader's own judgement. Names are stored; do not rename. */
enum class Mistake(val label: String) {
    CHASED("Chased it"),
    NO_PLAN("No plan"),
    MOVED_STOP("Moved the stop"),
    TOO_BIG("Too big"),
    SOLD_EARLY("Sold too early"),
    HELD_LOSER("Held a loser"),
    REVENGE("Revenge trade"),
    ;

    companion object {
        fun encode(mistakes: Set<Mistake>): String = mistakes.sorted().joinToString(",") { it.name }
        fun decode(raw: String?): Set<Mistake> = raw.orEmpty().split(',').mapNotNull { name -> entries.firstOrNull { it.name == name } }.toSet()

        /** Each habit's record, the costliest first, with the untagged trades last to compare against. */
        fun cost(closed: List<JournalEntry>): List<SliceStats> {
            if (closed.none { it.mistakes.isNotEmpty() }) return emptyList()
            val tagged = entries.mapNotNull { m -> JournalAnalytics.slice(m.label, closed.filter { m in it.mistakes }) }.sortedBy { it.rupees }
            return tagged + listOfNotNull(JournalAnalytics.slice("No mistake marked", closed.filter { it.mistakes.isEmpty() }))
        }
    }
}
