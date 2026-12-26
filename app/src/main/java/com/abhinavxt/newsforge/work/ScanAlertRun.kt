package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.scan.AlertState
import com.abhinavxt.newsforge.core.scan.AlertTiming
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanAlerts
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.TodayRows
import com.abhinavxt.newsforge.core.sync.TickBudget
import com.abhinavxt.newsforge.core.sync.fetchWithin
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.ScanAlert
import com.abhinavxt.newsforge.data.ScanAlertStore
import com.abhinavxt.newsforge.data.ScanFiles
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.alertAnswers
import com.abhinavxt.newsforge.data.scanSymbols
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
    val today: () -> TodayRows,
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
internal class ScanAlertRunner {
    private val turn = Mutex()
    private val triedAt = HashMap<ScanAlert, Long>()
    private var liveAt = 0L
    private var memorySaidDay = -1L

    suspend fun run(steps: ScanAlertSteps, limitMillis: Long = TickBudget.SCAN_ALERTS_MS) = turn.withLock {
        val alerts = steps.preferences.current().activeAlerts()
        // Nothing is read or used up while the reader cannot be told.
        if (alerts.isEmpty() || !steps.mayRing()) return@withLock
        steps.settle()
        val now = steps.clock()
        val live = if (MarketClock.phase(now) == MarketPhase.OPEN && now - liveAt >= LIVE_SCAN_GAP_MS) {
            steps.today().takeIf { it.quotes.isNotEmpty() }
        } else {
            null
        }
        if (live != null && alerts.any { (rule, a) -> ScanAlerts.timing(rule, a.list.alertList) == AlertTiming.LIVE }) liveAt = now
        val pass = Pass(steps, now, live, steps.events(), steps.hears(), steps.rung())
        // In turn: what the time does not reach goes first next time.
        fetchWithin(limitMillis, alerts.map { it.second }, triedAt, steps.clock) { alert ->
            try {
                pass.check(alert)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotEnoughMemory) {
                val day = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate().toEpochDay()
                if (memorySaidDay != day) {
                    memorySaidDay = day
                    steps.log(DeskNotice("scanalert#memory#$day", "Scan", "Scan alerts", e.message!!))
                }
            } catch (e: Exception) {
                steps.failed(e)
            }
        }
        Unit
    }

    private class Pass(
        val steps: ScanAlertSteps,
        val now: Long,
        val live: TodayRows?,
        val events: PriceEvents?,
        val hears: (String, String) -> Boolean,
        val rung: Set<String>,
    ) {
        private val day = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate()

        suspend fun check(alert: ScanAlert) {
            val rule = steps.preferences.current().rule(alert.ruleId) ?: return
            val timing = ScanAlerts.timing(rule, alert.list.alertList) ?: return
            var state = steps.store.read(alert)
            val session = MarketClock.lastFinal(now).first
            val closeDue = state == null || ScanAlerts.needsBaseline(state, rule) || state.session < session
            val liveDue = live != null && timing == AlertTiming.LIVE
            if (!closeDue && !liveDue) return
            val symbols = symbols(alert.list) ?: return
            val stored = steps.stored(symbols)
            if (closeDue && ready(rule, timing, symbols, stored, session)) {
                // A refused post leaves everything for the next check.
                state = judge(alert, rule, symbols, official(symbols, stored, session), state, session, finished = true) ?: return
            }
            // Never before the baseline: there is nothing yet to be new against.
            if (liveDue && state != null && !ScanAlerts.needsBaseline(state, rule)) judge(alert, rule, symbols, stored, state, day, finished = false)
        }

        /** The stocks of [list]; null while the list itself is not here, so that nothing is forgotten for it. */
        private suspend fun symbols(list: ScanUniverse): Set<String>? {
            val followed = steps.followed()
            val members = list.index?.let { steps.members(it) }
            val market = if (list == ScanUniverse.ALL) steps.files.market().orEmpty() else null
            if (members?.isEmpty() == true || market?.isEmpty() == true) return null
            return scanSymbols(list, followed, { members.orEmpty() }, steps.files).takeIf { it.isNotEmpty() }
        }

        /**
         * Whether [session] can be judged: on NSE's file for it, or on stored closes. Without them it
         * waits until the next session opens, and is then closed with what is known.
         */
        private suspend fun ready(rule: ScanRule, timing: AlertTiming, symbols: Set<String>, stored: Map<String, List<Candle>>, session: LocalDate): Boolean {
            // Delivery figures are asked for first: that is also what brings the day's file.
            if (rule.formula?.uses(Formula.Series.DELIVERY) == true) steps.facts?.sources(listOf(rule), filesMillis = TickBudget.DELIVERY_MS)
            val filed = session in steps.files.run()
            // Nothing else holds the whole market or delivery, so there is no limit.
            if (timing == AlertTiming.DAILY_FILE) return filed
            val nextOpen = generateSequence(session.plusDays(1)) { it.plusDays(1) }.first(MarketClock::isTradingDay)
                .atTime(MarketClock.OPEN_TIME).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
            if (now >= nextOpen) return true
            if (rule.needsAccounts && steps.preferences.lastAlertPagesDay < session.toEpochDay()) return false
            // Bars made from the index's quotes close at the last trade, not at the official close.
            return filed || steps.preferences.lastBarsDay != session.toEpochDay() &&
                symbols.all { s -> stored[s]?.lastOrNull()?.let { dayOf(it) == session } == true }
        }

        /** [stored] with [session]'s bar taken from NSE's file where both have one: the file's close is the official one. */
        private suspend fun official(symbols: Set<String>, stored: Map<String, List<Candle>>, session: LocalDate): Map<String, List<Candle>> {
            if (session !in steps.files.run()) return stored
            val file = steps.files.read(symbols)
            return stored.mapValues { (symbol, own) ->
                if (own.none { dayOf(it) == session }) return@mapValues own
                val bar = file.bars(symbol).lastOrNull { dayOf(it) == session } ?: return@mapValues own
                own.map { if (dayOf(it) == session) bar else it }
            }
        }

        /** One check; the state after it, or null when nothing may be stored. */
        private suspend fun judge(
            alert: ScanAlert, rule: ScanRule, symbols: Set<String>, stored: Map<String, List<Candle>>,
            state: AlertState?, session: LocalDate, finished: Boolean,
        ): AlertState? {
            val answers = alertAnswers(rule, symbols, session, finished, stored, steps.files, events, steps.facts, now, if (finished) null else live)
            val step = ScanAlerts.step(rule, state, answers, session, finished, rung) { !hears(it, "$it: ${rule.name}") }
            fun on() = steps.preferences.current().let { s -> alert in s.alerts && s.rule(alert.ruleId)?.sameConditions(rule) == true }
            return withContext(NonCancellable) {
                if (!on()) return@withContext null
                if (step.ring.isNotEmpty()) {
                    val name = steps.preferences.current().rule(alert.ruleId)!!.name
                    val earlier = steps.preferences.rang(alert, session) - step.ring.toSet()
                    val (title, text) = ScanAlerts.notice(
                        name, alert.list.label, step.ring, step.since, live = !finished, earlier = earlier,
                        day = if (session == this@Pass.day) "today" else "on ${ScanResults.date(MarketClock.closeMillis(session))}",
                    )
                    if (!steps.mayRing() || !steps.notify(alert, session, title, text)) return@withContext null
                    // Before the keys: a kill between the two rings again, and the names are not said twice.
                    steps.preferences.setRang(alert, session, step.ring + earlier)
                    markAnnounced({ steps.mark(step.keys) }, { steps.preferences.isCurrent(rule) }, { steps.forget(rule.id) })
                    if (!on()) return@withContext null
                }
                if (step.state != null && step.state != state) steps.store.write(alert, step.state)
                step.state
            }
        }

        private fun dayOf(bar: Candle): LocalDate = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
    }
}
