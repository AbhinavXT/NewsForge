package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.notify.NotificationPolicy
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.ResearchNote
import com.abhinavxt.newsforge.core.research.ResearchNotes
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.ResearchNoteRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.ScanFiles
import com.abhinavxt.newsforge.data.alertAnswers
import com.abhinavxt.newsforge.data.over
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.notify.Notifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate

/** What the check of the notes' conditions reads and tells. Nothing here asks a server for anything. */
internal class NoteCheckSteps(
    val notes: ResearchNoteRepository,
    /** Final daily bars only, from what is held. */
    val stored: suspend (Set<String>) -> Map<String, List<Candle>>,
    val files: ScanFiles?,
    /** The ex-dates already held. */
    val events: suspend () -> PriceEvents?,
    val facts: FactsRepository,
    val research: ResearchRepository,
    /** False while alerts are off, quiet or not permitted. */
    val mayRing: () -> Boolean,
    /** False when it could not be shown. */
    val notify: (symbol: String, title: String, text: String) -> Boolean,
    val clock: () -> Long = System::currentTimeMillis,
)

internal fun noteCheckSteps(container: AppContainer) = NoteCheckSteps(
    notes = container.researchNoteRepository,
    stored = { container.candleRepository.dailySeries(it, finalOnly = true).first() },
    files = container.scanFiles,
    events = { container.priceEventRepository.held() },
    facts = container.factsRepository,
    research = container.researchRepository,
    mayRing = {
        container.notifier.canPost() && !container.notifier.channelBlocked(Notifier.CHANNEL_NOTES) &&
            !NotificationPolicy.isQuiet(System.currentTimeMillis(), container.alertPreferences.settings())
    },
    notify = container.notifier::postNoteCondition,
)

private val turn = Mutex()

/**
 * Judges each condition once for the last finished session, and tells of one that came true, once. A try
 * that could not judge is made again at the next call.
 *
 * With [only], that stock alone. [before] runs first in the same turn, so that a save and the check that
 * says "already true" cannot be parted by the sync; with [atSave] a match is noted and never rung.
 * @return false when [before] did.
 */
internal suspend fun checkNotes(steps: NoteCheckSteps, only: String? = null, atSave: Boolean = false, before: () -> Boolean = { true }): Boolean = turn.withLock {
    if (!before()) return@withLock false
    val session = MarketClock.lastFinal(steps.clock()).first
    for (stored in steps.notes.records.value) {
        val condition = stored.condition
        if (condition.isEmpty() || only != null && stored.symbol != only) continue
        if (stored.happened == null && !(stored.tried == session.toEpochDay() && stored.cannot.isEmpty())) {
            val tried = try {
                judge(steps, stored.symbol, condition, session)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Tried(null, "this phone could not finish the check")
            }
            steps.notes.update(stored.symbol, condition) { n ->
                tried.holds?.let { ResearchNotes.answered(n, it, session.toEpochDay(), atSave, tried.text) }
                    ?: ResearchNotes.unknown(n, session.toEpochDay(), tried.text)
            }
        }
        val note = steps.notes.note(stored.symbol)
        if (note.condition == condition && note.happened != null && !note.rung && steps.mayRing() && steps.notify(note.symbol, title(note), text(note))) {
            // Posted before it is marked: a kill between the two rings twice at worst and never loses one.
            steps.notes.update(note.symbol, condition) { it.copy(rung = true) }
        }
    }
    true
}

private fun title(n: ResearchNote) = "${n.symbol}: what you were watching for happened"

private fun text(n: ResearchNote) = listOfNotNull(
    "${ResearchNotes.words(n.condition)}, on the close of ${ResearchNotes.day(n.happened!!)}.",
    n.detail.ifEmpty { null },
    n.exitIf.takeIf { it.isNotBlank() }?.let { "What would prove you wrong: $it" },
).joinToString("\n")

/** [text] is why not, when [holds] is null, and else which figures it was judged on. */
private class Tried(val holds: Boolean?, val text: String = "")

private suspend fun judge(steps: NoteCheckSteps, symbol: String, condition: String, session: LocalDate): Tried {
    val rule = ResearchNotes.rule(condition) ?: return Tried(null, "this version of the app cannot read the formula")
    val now = steps.clock()
    var page: Fundamentals? = null
    if (rule.needsAccounts) {
        page = withContext(Dispatchers.IO) { steps.research.cachedFundamentals(symbol, ResearchRepository.ALERT_PAGE_MAX_AGE_MS) }
            // A copy held in memory can be older than that.
            ?.takeIf { now - it.fetchedAtMillis <= ResearchRepository.ALERT_PAGE_MAX_AGE_MS }
        if (page == null) {
            return Tried(
                null,
                if (steps.research.isWithoutAccounts(symbol)) "$symbol has no company accounts, as for a fund"
                else "no company page read in the last 7 days. Open $symbol to read it",
            )
        }
    }
    val bars = steps.stored(setOf(symbol))
    val answer = alertAnswers(
        rule, setOf(symbol), session, finished = true, bars, steps.files, steps.events(), steps.facts, now, heldOnly = true,
    )[symbol] ?: return Tried(null, whyNot(steps, rule, symbol, session, bars))
    return Tried(answer, page?.let(::figures).orEmpty())
}

private fun figures(page: Fundamentals): String {
    val read = Instant.ofEpochMilli(page.fetchedAtMillis).atZone(MarketClock.ZONE).toLocalDate().toEpochDay()
    val quarter = page.quarters.lastOrNull()?.period
    val year = page.statements["Net Profit"]?.keys?.lastOrNull { it != "TTM" }
    return "Company page read ${ResearchNotes.day(read)}" +
        listOfNotNull(quarter?.let { "latest quarter $it" }, year?.let { "latest year $it" }).joinToString("") { ", $it" } + "."
}

private suspend fun whyNot(steps: NoteCheckSteps, rule: ScanRule, symbol: String, session: LocalDate, stored: Map<String, List<Candle>>): String {
    val bars = steps.files?.read(setOf(symbol))?.over(setOf(symbol), stored, steps.events(), steps.clock()) ?: stored
    val closed = bars[symbol].orEmpty().any { Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() == session }
    if (!closed) return "no closing price for ${ResearchNotes.day(session.toEpochDay())} on this phone yet"
    val known = steps.facts.of(listOf(rule), bars, heldOnly = true)[symbol].orEmpty()
    val missing = rule.formula?.facts.orEmpty() - known.keys
    return if (missing.isNotEmpty()) missing.joinToString(" and ") { "“${it.label}” is not known" }
    else "a figure it needs is not known, the price history is too short, or a bonus or split may explain the price's move"
}
