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

/** What the check of the notes' conditions reads and tells. Only [newEvents] may ask a server. */
internal class NoteCheckSteps(
    val notes: ResearchNoteRepository,
    /** Final daily bars only, from what is held. */
    val stored: suspend (Set<String>) -> Map<String, List<Candle>>,
    val files: ScanFiles?,
    /** The ex-dates already held. */
    val events: suspend () -> PriceEvents?,
    /** The daily reader of ex-dates, with its own limit of tries. */
    val newEvents: suspend () -> PriceEvents? = events,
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
    newEvents = container::priceEventsNow,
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
 * that could not judge is made again at the next call; a price condition also goes back for the sessions
 * it missed.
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
        val done = stored.tried == session.toEpochDay() && stored.cannot.isEmpty() && stored.from == null
        if (stored.happened == null && !done) judgeDue(steps, stored, session, atSave)
        val note = steps.notes.note(stored.symbol)
        if (note.condition == condition && note.happened != null && !note.rung && steps.mayRing() && steps.notes.canWrite() && steps.notify(note.symbol, title(note), text(note))) {
            // Posted before it is marked: a kill between the two rings twice at worst and never loses one.
            steps.notes.update(note.symbol, condition) { it.copy(rung = true) }
        }
    }
    true
}

/**
 * [symbol]'s history changed scale: a condition that the bars as they now are show to have held at the close
 * already judged is noted as happened then, and not rung.
 */
internal suspend fun rebaseNote(steps: NoteCheckSteps, symbol: String) = turn.withLock {
    val note = steps.notes.records.value.firstOrNull { it.symbol == symbol } ?: return@withLock
    val checked = note.checked ?: return@withLock
    if (note.condition.isEmpty() || note.happened != null || ResearchNotes.rule(note.condition)?.accountsOnly != false) return@withLock
    val session = LocalDate.ofEpochDay(checked)
    val tried = attempt { judging(steps, symbol, note.condition, session)(session) }.value
    if (tried?.holds == true) steps.notes.update(symbol, note.condition) { it.copy(happened = checked, rung = true, cannot = "", from = null) }
}

private suspend fun judgeDue(steps: NoteCheckSteps, stored: ResearchNote, current: LocalDate, atSave: Boolean) {
    val symbol = stored.symbol
    val condition = stored.condition
    // Company figures are today's, so only a condition on prices alone can be judged for a day gone by.
    val late = ResearchNotes.onPricesAlone(condition)
    val judge = attempt { judging(steps, symbol, condition, current) }
    var gap: Long? = null
    for (session in if (late) ResearchNotes.due(stored, current) else listOf(current)) {
        val tried = judge.value?.let { attempt { it(session) }.value } ?: Tried(null, "this phone could not finish the check")
        steps.notes.update(symbol, condition) { n ->
            tried.holds?.let { ResearchNotes.answered(n, it, session.toEpochDay(), atSave, tried.text) }
                ?: ResearchNotes.unknown(n, session.toEpochDay(), tried.text, atSave)
        }
        if (tried.holds == null && gap == null) gap = session.toEpochDay()
        if (tried.holds == true) break
    }
    steps.notes.update(symbol, condition) { if (it.happened == null) it.copy(from = gap) else it }
}

private class Attempt<T>(val value: T?)

private inline fun <T> attempt(block: () -> T) = try {
    Attempt(block())
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    Attempt<T>(null)
}

private fun title(n: ResearchNote) = "${n.symbol}: what you were watching for happened"

private fun text(n: ResearchNote) = listOfNotNull(
    "${ResearchNotes.words(n.condition)}, on the close of ${ResearchNotes.day(n.happened!!)}.",
    n.detail.ifEmpty { null },
    n.exitIf.takeIf { it.isNotBlank() }?.let { "What would prove you wrong: $it" },
).joinToString("\n")

/** [text] is why not, when [holds] is null, and else which figures it was judged on. */
private class Tried(val holds: Boolean?, val text: String = "")

/** Reads what the condition needs, once, and answers it for any session up to [current]. */
private suspend fun judging(steps: NoteCheckSteps, symbol: String, condition: String, current: LocalDate): suspend (LocalDate) -> Tried {
    fun no(why: String): suspend (LocalDate) -> Tried = { Tried(null, why) }
    val rule = ResearchNotes.rule(condition) ?: return no("this version of the app cannot read the formula")
    val now = steps.clock()
    var page: Fundamentals? = null
    if (rule.needsAccounts) {
        page = withContext(Dispatchers.IO) { steps.research.cachedFundamentals(symbol, ResearchRepository.ALERT_PAGE_MAX_AGE_MS) }
            // A copy held in memory can be older than that.
            ?.takeIf { now - it.fetchedAtMillis <= ResearchRepository.ALERT_PAGE_MAX_AGE_MS }
        if (page == null) {
            return no(
                if (steps.research.isWithoutAccounts(symbol)) "$symbol has no company accounts, as for a fund"
                else "no company page read in the last 7 days. Open $symbol to read it",
            )
        }
    }
    val stored = steps.stored(setOf(symbol))
    var events = steps.events()
    // Without ex-dates up to the close, a fall of 5% or more cannot be told from a bonus or split.
    if (!rule.accountsOnly && (events == null || events.to < current)) events = steps.newEvents() ?: events
    val bars = steps.files?.read(setOf(symbol))?.over(setOf(symbol), stored, events, now) ?: stored
    return { session ->
        val upTo = bars.mapValues { (_, own) -> own.dropLastWhile { day(it) > session } }
        val answer = alertAnswers(rule, setOf(symbol), session, finished = true, upTo, null, events, steps.facts, now, heldOnly = true)[symbol]
        if (answer == null) Tried(null, whyNot(steps, rule, symbol, session, upTo)) else Tried(answer, page?.let(::figures).orEmpty())
    }
}

private fun day(bar: Candle): LocalDate = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()

private fun figures(page: Fundamentals): String {
    val read = Instant.ofEpochMilli(page.fetchedAtMillis).atZone(MarketClock.ZONE).toLocalDate().toEpochDay()
    val quarter = page.quarters.lastOrNull()?.period
    val year = page.statements["Net Profit"]?.keys?.lastOrNull { it != "TTM" }
    return "Company page read ${ResearchNotes.day(read)}" +
        listOfNotNull(quarter?.let { "latest quarter $it" }, year?.let { "latest year $it" }).joinToString("") { ", $it" } + "."
}

private suspend fun whyNot(steps: NoteCheckSteps, rule: ScanRule, symbol: String, session: LocalDate, bars: Map<String, List<Candle>>): String {
    if (bars[symbol].orEmpty().none { day(it) == session }) return "no closing price for ${ResearchNotes.day(session.toEpochDay())} on this phone yet"
    val known = steps.facts.of(listOf(rule), bars, heldOnly = true)[symbol].orEmpty()
    val missing = rule.formula?.facts.orEmpty() - known.keys
    return if (missing.isNotEmpty()) missing.joinToString(" and ") { "“${it.label}” is not known" }
    else "a figure it needs is not known, the price history is too short, or a bonus or split may explain the price's move"
}
