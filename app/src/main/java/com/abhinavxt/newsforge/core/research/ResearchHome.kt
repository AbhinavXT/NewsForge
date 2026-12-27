package com.abhinavxt.newsforge.core.research

import java.util.Locale

/** What the research home lists, from what is already on the phone. */
object ResearchHome {
    const val RECENT = 8
    const val NEWEST = 3

    /** The recent stocks after [symbol]'s page was opened, newest first. */
    fun opened(recent: List<String>, symbol: String): List<String> {
        val key = symbol.trim().uppercase(Locale.US)
        return if (key.isEmpty()) recent else (listOf(key) + (recent - key)).take(RECENT)
    }

    /** [cleared] brought back, behind anything opened since. */
    fun restored(recent: List<String>, cleared: List<String>): List<String> = (recent + cleared).distinct().take(RECENT)

    /** Each stock's band at its newest known score; on one day the earlier of [scores] wins. */
    fun bands(scores: List<Triple<String, String, Verdict>>, symbols: List<String>): Map<String, Verdict> = scores
        .filter { it.first in symbols && it.third != Verdict.UNKNOWN }
        .groupBy { it.first }
        .mapValues { (_, known) -> known.maxBy { it.second }.third }

    /** The newest changes at a watched stock; [changes] is newest first. */
    fun changes(changes: List<ResearchChange>, watched: Set<String>): List<ResearchChange> =
        changes.filter { it.symbol in watched }.take(NEWEST)

    /** Every note whose condition happened, then the newest few of the rest, unsaved ones counting as newest. */
    fun notes(notes: List<ResearchNote>, drafts: Set<String>, writtenAt: (String) -> Long): List<ResearchNote> {
        val (happened, rest) = notes.partition { it.happened != null }
        return happened.sortedByDescending { it.happened } +
            rest.sortedWith(compareByDescending<ResearchNote> { it.symbol in drafts }.thenByDescending { writtenAt(it.symbol) }).take(NEWEST)
    }
}
