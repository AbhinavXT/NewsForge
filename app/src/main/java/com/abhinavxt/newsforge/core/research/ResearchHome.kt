package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.scan.ScanRule
import java.time.LocalDate
import java.util.Locale

/** One part of the research home, top to bottom. */
sealed interface HomeSection {
    /** Says what appears here later, to a reader with nothing yet. */
    data object NewLine : HomeSection
    data class Recent(val symbols: List<String>) : HomeSection
    data class Changes(val changes: List<ResearchChange>) : HomeSection
    data class Notes(val notes: List<ResearchNote>) : HomeSection
    data class Scans(val rules: List<ScanRule>) : HomeSection
    /** The good scores. */
    data object Scores : HomeSection
    /** Nothing scored yet: when that happens by itself, and the way to start. */
    data object ScoreStart : HomeSection
    data object More : HomeSection
}

/** What the research home lists, from what is already on the phone. */
object ResearchHome {
    const val RECENT = 8
    const val NEWEST = 3
    const val SCANS = 5
    /** A score older than this many days is of old prices. */
    private const val FRESH_DAYS = 4L

    fun oldestFresh(today: LocalDate): String = today.minusDays(FRESH_DAYS).toString()

    /** A section with nothing in it is left out. [changes] is newest first. */
    fun sections(
        recent: List<String>, changes: List<ResearchChange>, watched: Set<String>,
        notes: List<ResearchNote>, drafts: Set<String>, writtenAt: (String) -> Long,
        scans: List<ScanRule>, scored: Int, scoring: Boolean,
    ): List<HomeSection> = buildList {
        val shownChanges = changes(changes, watched)
        val shownNotes = notes(notes, drafts, writtenAt)
        if (recent.isEmpty() && shownChanges.isEmpty() && shownNotes.isEmpty() && scans.isEmpty()) add(HomeSection.NewLine)
        if (recent.isNotEmpty()) add(HomeSection.Recent(recent))
        if (shownChanges.isNotEmpty()) add(HomeSection.Changes(shownChanges))
        if (shownNotes.isNotEmpty()) add(HomeSection.Notes(shownNotes))
        if (scans.isNotEmpty()) add(HomeSection.Scans(scans.take(SCANS)))
        add(if (scored == 0 && !scoring) HomeSection.ScoreStart else HomeSection.Scores)
        add(HomeSection.More)
    }

    /** The recent stocks after [symbol]'s page was opened, newest first. */
    fun opened(recent: List<String>, symbol: String): List<String> {
        val key = symbol.trim().uppercase(Locale.US)
        return if (key.isEmpty()) recent else (listOf(key) + (recent - key)).take(RECENT)
    }

    /** [cleared] brought back, behind anything opened since. */
    fun restored(recent: List<String>, cleared: List<String>): List<String> = (recent + cleared).distinct().take(RECENT)

    /** Each stock's band at its newest known score of [since] or later; on one day the earlier of [scores] wins. */
    fun bands(scores: List<Triple<String, String, Verdict>>, symbols: List<String>, since: String): Map<String, Verdict> = scores
        .filter { it.first in symbols && it.second >= since && it.third != Verdict.UNKNOWN }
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
