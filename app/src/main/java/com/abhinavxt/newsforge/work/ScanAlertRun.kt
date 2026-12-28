package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.desk.DeskTag
import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.scan.AlertState
import com.abhinavxt.newsforge.core.scan.AlertTiming
import com.abhinavxt.newsforge.core.scan.AlertTrouble
import com.abhinavxt.newsforge.core.scan.ScanAlerts
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.sync.TickBudget
import com.abhinavxt.newsforge.core.sync.fetchWithin
import com.abhinavxt.newsforge.data.AlertProblem
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.ScanAlert
import com.abhinavxt.newsforge.data.ScanAlertStore
import com.abhinavxt.newsforge.data.ScanFiles
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.alertAnswers
import com.abhinavxt.newsforge.data.alertSymbols
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate

/** What a check of the scan alerts reads and tells. Nothing here may ask a server for one stock. */
internal class ScanAlertSteps(
    val preferences: ScanPreferences,
    val store: ScanAlertStore,
    val files: ScanFiles,
    val facts: FactsRepository?,
    val followed: suspend () -> Set<String>,
    val members: suspend (String) -> List<String>,
    /** Final daily bars only, from what is held. */
    val stored: suspend (Set<String>) -> Map<String, List<Candle>>,
    /** Today's bars so far, from quotes already fetched. */
    val today: () -> Map<String, DeskPayload>,
    val events: suspend () -> PriceEvents?,
    /** The notified table's recent keys. */
    val rung: suspend () -> Set<String>,
    val mark: suspend (List<String>) -> Unit,
    /** Drops the keys of a scan edited while they were being written. */
    val forget: suspend (String) -> Unit,
    /** False while alerts are off, quiet or not permitted. */
    val mayRing: () -> Boolean,
    /** Whether a stock is heard of, for this title: false for a muted one. */
    val hears: suspend () -> (symbol: String, title: String) -> Boolean,
    /** False when it could not be shown. */
    val notify: (alert: ScanAlert, session: LocalDate, title: String, text: String) -> Boolean,
    val log: suspend (DeskNotice) -> Unit,
    val failed: (Exception) -> Unit,
    /** Finishes what an edit cut short, before the keys are read. */
    val settle: suspend () -> Unit = {},
    val clock: () -> Long = System::currentTimeMillis,
)

/**
 * Checks the scan alerts that are due: the finished check of the last session once, and during the
 * session a live one. A notification is posted, then its keys marked, then the state saved, so that
 * being stopped in between rings twice at worst and never loses one.
 */
internal class ScanAlertRunner(private val closedMillis: Long = TickBudget.CLOSED_SCAN_ALERTS_MS) {
    private val turn = Mutex()
    private val triedAt = HashMap<ScanAlert, Long>()
    private var liveAt = 0L
    private var memorySaidDay = -1L

    /** What a check of a finished session that taught nothing went by, and when: the bars are not read again at each tick for it. */
    private val idle = HashMap<ScanAlert, Pair<String, Long>>()

    suspend fun run(steps: ScanAlertSteps, limitMillis: Long = TickBudget.SCAN_ALERTS_MS) = turn.withLock {
        val alerts = steps.preferences.current().activeAlerts()
        // Nothing is read or used up while the reader cannot be told.
        if (alerts.isEmpty() || !steps.mayRing()) return@withLock
        steps.settle()
        val now = steps.clock()
        val open = MarketClock.phase(now) == MarketPhase.OPEN
        val live = if (open && now - liveAt >= LIVE_SCAN_GAP_MS) {
            steps.today().takeIf { it.isNotEmpty() }
        } else {
            null
        }
        if (live != null && alerts.any { (rule, a) -> ScanAlerts.timing(rule, a.list.alertList) == AlertTiming.LIVE }) liveAt = now
        val pass = Pass(steps, now, live, steps.events(), steps.hears(), steps.rung(), idle)
        val day = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate()
        val session = MarketClock.lastFinal(now).first
        fun trouble(alert: ScanAlert, kind: AlertTrouble) {
            val on = if (kind == AlertTrouble.SESSION) day else session
            val before = steps.preferences.trouble(alert)?.takeIf { it.kind == kind && it.session == on }?.times ?: 0
            if (alert in steps.preferences.current().alerts) steps.preferences.setTrouble(alert, AlertProblem(kind, on, before + 1))
        }
        // Not begun again at every tick; once more after the close, when the phone may only have been busy.
        fun hopeless(alert: ScanAlert) = steps.preferences.trouble(alert)
            ?.let { if (it.kind == AlertTrouble.SESSION) open && it.session == day else it.session == session && it.times >= TRIES } == true
        var begun: Pair<ScanAlert, Long>? = null
        // In turn: what the time does not reach goes first next time.
        val done = fetchWithin(limitMillis, alerts.map { it.second }.filterNot(::hopeless), triedAt, steps.clock) { alert ->
            begun = alert to System.nanoTime()
            try {
                if (pass.check(alert) && steps.preferences.trouble(alert)?.let { open || it.kind != AlertTrouble.SESSION } == true) steps.preferences.setTrouble(alert, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotEnoughMemory) {
                trouble(alert, AlertTrouble.MEMORY)
                if (memorySaidDay != day.toEpochDay()) {
                    memorySaidDay = day.toEpochDay()
                    steps.log(DeskNotice("scanalert#memory#$memorySaidDay", DeskTag.SCAN, "Scan alerts", e.message!!))
                }
            } catch (e: Exception) {
                steps.failed(e)
            }
        }
        // Cut off with the time to itself: it would be cut off again. Less than the full time after the close proves nothing.
        begun?.let { (alert, at) ->
            val alone = System.nanoTime() - at >= limitMillis * 900_000
            if (alert !in done && alone && (open || limitMillis >= closedMillis)) trouble(alert, if (open) AlertTrouble.SESSION else AlertTrouble.SLOW)
        }
        Unit
    }

    /**
     * [symbol]'s bars changed scale: whether each alert had it matching at its last finished session is worked
     * out again, so that the next check rings only what enters after that. Where it cannot be, for a scan on
     * figures of a past day or one that ranks the whole list, it is passed over once and the reader told.
     */
    suspend fun rebase(steps: ScanAlertSteps, symbol: String) = turn.withLock {
        for ((rule, alert) in steps.preferences.current().activeAlerts()) {
            val state = steps.store.read(alert) ?: continue
            if (ScanAlerts.needsBaseline(state, rule)) continue
            val listed = alertSymbols(alert.list, steps.followed, steps.members, steps.files)
            if (symbol !in listed && symbol !in state.out) continue
            val past = !rule.needsAccounts && !ScanAlerts.usesDates(rule) && rule.formula?.top == null
            val answer = if (!past) null else {
                val bars = steps.stored(setOf(symbol)).mapValues { (_, own) ->
                    own.filter { Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() <= state.session }
                }
                alertAnswers(rule, setOf(symbol), state.session, finished = true, bars, null, steps.events(), steps.facts, steps.clock(), heldOnly = true)[symbol]
            }
            steps.store.write(alert, state.copy(out = if (answer == false) state.out + (symbol to (state.out[symbol] ?: state.session)) else state.out - symbol))
            if (answer == null) steps.preferences.setSkipped(alert, Instant.ofEpochMilli(steps.clock()).atZone(MarketClock.ZONE).toLocalDate(), symbol)
        }
    }

    private class Pass(
        val steps: ScanAlertSteps,
        val now: Long,
        val live: Map<String, DeskPayload>?,
        val events: PriceEvents?,
        val hears: (String, String) -> Boolean,
        val rung: Set<String>,
        val idle: MutableMap<ScanAlert, Pair<String, Long>>,
    ) {
        private val day = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate()

        /** @return whether anything was judged. */
        suspend fun check(alert: ScanAlert): Boolean {
            val rule = steps.preferences.current().rule(alert.ruleId) ?: return false
            val timing = ScanAlerts.timing(rule, alert.list.alertList) ?: return false
            var state = steps.store.read(alert)
            val session = MarketClock.lastFinal(now).first
            val first = state == null || ScanAlerts.needsBaseline(state, rule)
            val liveDue = live != null && timing == AlertTiming.LIVE
            val run = if (first || state!!.session < session) steps.files.run() else null
            val closes = run?.let { closes(rule, timing, session, it, first) }
            val by = "$closes ${run?.size} $session"
            val closeDue = closes != null && idle[alert]?.let { it.first == by && now - it.second in 0 until IDLE_MS } != true
            // The bars are read only for a check that can be made.
            if (!closeDue && !liveDue) return false
            val symbols = symbols(alert.list) ?: return false
            val stored = steps.stored(symbols)
            var judged = false
            if (closeDue) {
                val before = state
                if (closes != Closes.STORED || symbols.count { s -> stored[s]?.lastOrNull()?.let(::dayOf) == session } * 2 >= symbols.size) {
                    // A refused post leaves everything for the next check.
                    state = judge(alert, rule, symbols, if (closes == Closes.FILE) official(alert.list, symbols, stored, session) else stored, state, session, finished = true) { return false }
                    judged = state !== before
                }
                if (judged) idle.remove(alert) else idle[alert] = by to now
            }
            // Never before the baseline: there is nothing yet to be new against.
            if (liveDue && state != null && !ScanAlerts.needsBaseline(state, rule)) {
                judge(alert, rule, symbols, stored, state, day, finished = false) { return false }
                judged = true
            }
            return judged
        }

        /** The stocks of [list]; null while the list itself is not here, so that nothing is forgotten for it. */
        private suspend fun symbols(list: ScanUniverse): Set<String>? {
            if (list == ScanUniverse.ALL && steps.files.market().isNullOrEmpty()) return null
            return alertSymbols(list, steps.followed, steps.members, steps.files).takeIf { it.isNotEmpty() }
        }

        /**
         * What [session] is judged on: NSE's file for it, whose closes are the official ones. When it has not
         * come by [ScanDigest.FILE_BY], the stored closes, if half the list has them; once the next session
         * has opened, whatever is stored. Null while it has to wait.
         */
        private fun closes(rule: ScanRule, timing: AlertTiming, session: LocalDate, run: List<LocalDate>, first: Boolean): Closes? {
            val nextOpen = generateSequence(session.plusDays(1)) { it.plusDays(1) }.first(MarketClock::isTradingDay).atTime(MarketClock.OPEN_TIME)
            val over = now >= millis(nextOpen)
            if (rule.needsAccounts && !over && steps.preferences.lastAlertPagesDay < session.toEpochDay()) return null
            return when {
                session in run -> Closes.FILE
                // Nothing else holds the whole market or delivery, so there is no limit.
                timing == AlertTiming.DAILY_FILE -> null
                // A baseline of a few stocks would leave out the others until the next close.
                over -> if (first) Closes.STORED else Closes.ANY
                // Bars made from the index's quotes close at the last trade, not at the official close.
                now >= millis(session.atTime(ScanDigest.FILE_BY)) && steps.preferences.lastBarsDay != session.toEpochDay() -> Closes.STORED
                else -> null
            }
        }

        private fun millis(at: java.time.LocalDateTime) = at.atZone(MarketClock.ZONE).toInstant().toEpochMilli()

        /**
         * [stored] with [session]'s bar as NSE's file has it, and without one where the file has none: that stock
         * is not known. A followed one keeps its own bar, since the files are read without the SME series.
         */
        private suspend fun official(list: ScanUniverse, symbols: Set<String>, stored: Map<String, List<Candle>>, session: LocalDate): Map<String, List<Candle>> {
            val file = steps.files.read(symbols)
            return stored.mapValues { (symbol, own) ->
                val bar = file.bars(symbol).lastOrNull { dayOf(it) == session }
                own.mapNotNull { if (dayOf(it) == session) bar ?: it.takeIf { list == ScanUniverse.FOLLOWED } else it }
            }
        }

        /** One check; the state after it. [refused] when nothing may be stored. */
        private suspend inline fun judge(
            alert: ScanAlert, rule: ScanRule, symbols: Set<String>, stored: Map<String, List<Candle>>,
            state: AlertState?, session: LocalDate, finished: Boolean, refused: () -> Nothing,
        ): AlertState? {
            val inside = if (state == null || ScanAlerts.needsBaseline(state, rule)) emptySet() else ScanAlerts.places(state, session)
            val answers = alertAnswers(rule, symbols, session, finished, stored, steps.files, events, steps.facts, now, live.orEmpty(), inside)
            val step = ScanAlerts.step(rule, state, answers, session, finished, rung) { !hears(it, "$it: ${rule.name}") }
            val on = { steps.preferences.current().let { s -> alert in s.alerts && s.rule(alert.ruleId)?.sameConditions(rule) == true } }
            val kept = withContext(NonCancellable) {
                if (!on()) return@withContext false
                if (step.ring.isNotEmpty()) {
                    val name = steps.preferences.current().rule(alert.ruleId)!!.name
                    val earlier = steps.preferences.rang(alert, session) - step.ring.toSet()
                    val (title, text) = ScanAlerts.notice(
                        name, alert.list.label, step.ring, step.since, live = !finished, earlier = earlier,
                        day = if (session == this@Pass.day) "today" else "on ${ScanResults.date(MarketClock.closeMillis(session))}",
                    )
                    if (!steps.mayRing() || !steps.notify(alert, session, title, text)) return@withContext false
                    // Before the keys: a kill between the two rings again, and the names are not said twice.
                    steps.preferences.setRang(alert, session, step.ring + earlier)
                    // The notification may be cut; this has every name.
                    steps.log(DeskNotice("scanalert#${step.keys.first()}#${alert.list.name}", DeskTag.SCAN_ALERT, title, step.ring.joinToString(", "), step.ring))
                    markAnnounced({ steps.mark(step.keys) }, { steps.preferences.isCurrent(rule) }, { steps.forget(rule.id) })
                    if (!on()) return@withContext false
                }
                if (step.state != null && step.state != state) steps.store.write(alert, step.state)
                true
            }
            return if (kept) step.state else refused()
        }

        private fun dayOf(bar: Candle): LocalDate = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
    }
}

private enum class Closes { FILE, STORED, ANY }

/** How often an alert that cannot be judged yet is looked at again when nothing has come for it. */
private const val IDLE_MS = 60L * 60 * 1000

/** Times a session's check may fail for want of time or memory before it waits for the next session. */
private const val TRIES = 2
