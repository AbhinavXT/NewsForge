package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.DeskTag
import com.abhinavxt.newsforge.core.auto.Asked
import com.abhinavxt.newsforge.core.auto.AutoLearner
import com.abhinavxt.newsforge.core.auto.AutoPageState
import com.abhinavxt.newsforge.core.auto.AutoRun
import com.abhinavxt.newsforge.core.auto.AutoSettings
import com.abhinavxt.newsforge.core.auto.AutoState
import com.abhinavxt.newsforge.core.auto.AutoTrader
import com.abhinavxt.newsforge.core.auto.Judgement
import com.abhinavxt.newsforge.core.auto.LearnJob
import com.abhinavxt.newsforge.core.auto.Learning
import com.abhinavxt.newsforge.core.auto.Market
import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.WalkForward
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/**
 * The paper-only automatic trader, kept as one saved string.
 *
 * Every change is worked out from the string as read, without a lock, and written only if the
 * string is still the same; otherwise it is worked out again. So the page, the daily step and the
 * learner can run at once, and a kill loses nothing but work that will be redone.
 */
class AutoTraderRepository(
    private val store: AutoStore,
    private val sources: AutoSources,
    /** The learner's frozen prices and finished strategies; losing it only costs the work again. */
    private val cache: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Held only to compare and write, never across a request or a calculation. */
    private val lock = Any()
    private val learnLock = Mutex()
    private var undo: String? = null

    /** Nothing is read until [tick] or an action, both off the main thread. */
    private val pageState = MutableStateFlow(AutoPageState(null, loading = true))
    val page: StateFlow<AutoPageState> = pageState.asStateFlow()

    /** Whether a trader has been started here and can still be read. */
    val started: Boolean get() = load()?.second != null

    /** Works through the finished sessions, then starts a learning if one is due. */
    suspend fun tick(): Unit = withContext(Dispatchers.Default) {
        // What is saved shows before any request is made.
        publish()
        work(fetch = true)
    }

    /** Fills [page] from what is saved, without [tick]'s work, which would advance the trades. */
    suspend fun show(): Unit = withContext(Dispatchers.Default) { publish() }

    suspend fun start(settings: AutoSettings): Unit = withContext(Dispatchers.Default) {
        settings.problem()?.let { return@withContext say(it) }
        val symbols = symbolsFor(settings) ?: return@withContext
        val now = clock()
        val through = AutoRun.lastFinished(now)
        synchronized(lock) {
            val (_, state) = load() ?: return@withContext
            if (state != null) return@withContext
            write(AutoState.start(settings, symbols, after = through).copy(job = LearnJob(now, through, symbols)))
            undo = null
        }
        say(null)
        publish()
        sources.startLearning()
    }

    suspend fun change(settings: AutoSettings): Unit = withContext(Dispatchers.Default) {
        settings.problem()?.let { return@withContext say(it) }
        val before = load()?.second ?: return@withContext
        if (settings.money != before.settings.money) return@withContext say("Changing the maximum money needs a reset")
        // Sessions already finished are decided with the settings that were in force.
        work(fetch = true)
        val symbols = if (settings.list == before.settings.list) null else symbolsFor(settings) ?: return@withContext
        edit { s ->
            if (settings.money != s.settings.money || settings == s.settings) return@edit s
            var next = s.copy(settings = settings, log = s.log + (s.lastSession to "Settings changed"))
            if (symbols != null) {
                forgetStopped(s)
                next = next.copy(
                    // Until the first learning ends there are no old choices to go on trading the old list.
                    symbols = if (s.report == null) symbols else s.symbols,
                    job = LearnJob(clock(), s.lastSession, symbols),
                )
            }
            val report = s.report
            if (settings.trial && !s.settings.trial && report != null && s.picks.isEmpty()) next = next.copy(picks = AutoLearner.picks(report, true))
            next
        }
        say(null)
        if (load()?.second?.job != null) sources.startLearning()
    }

    suspend fun setPaused(on: Boolean): Unit = withContext(Dispatchers.Default) {
        // Pausing takes the phone's prices as they are, so it is immediate with no connection.
        work(fetch = !on)
        edit { s ->
            when {
                on && s.pause == null -> AutoTrader.paused(s).let { it.copy(log = it.log + (it.lastSession to "Paused by you")) }
                !on && s.pause != null -> AutoTrader.resumed(s).let { it.copy(log = it.log + (it.lastSession to "Resumed")) }
                else -> s
            }
        }
    }

    suspend fun learnAgain(): Unit = withContext(Dispatchers.Default) {
        work(fetch = true)
        val s = load()?.second ?: return@withContext
        if (s.job?.stopped == false) return@withContext sources.startLearning()
        val symbols = symbolsFor(s.settings) ?: return@withContext
        edit {
            if (it.job?.stopped == false || it.settings.list != s.settings.list) it
            else {
                forgetStopped(it)
                it.copy(job = LearnJob(clock(), it.lastSession, symbols))
            }
        }
        say(null)
        sources.startLearning()
    }

    fun reset() {
        synchronized(lock) {
            val (raw, state) = load() ?: return
            if (state == null) return
            undo = raw
            store.write(null)
            cache.deleteRecursively()
        }
        pageState.update { it.copy(problem = null, pricesDue = null) }
        publish()
    }

    /** Takes the last reset back, unless a trader has been started since. */
    fun undoReset() {
        synchronized(lock) {
            val (_, state) = load() ?: return
            val before = undo
            if (state != null || before == null) return
            store.write(before)
            undo = null
        }
        publish()
        if (load()?.second?.job != null) sources.startLearning()
    }

    /** The saved string, for the backup file; null when there is nothing readable to back up. */
    fun export(): String? = load()?.takeIf { it.second != null }?.first

    fun restore(raw: String): Int {
        synchronized(lock) {
            val (current, _) = load() ?: return 0
            if (!AutoRun.restorable(current, raw)) return 0
            store.write(raw)
            undo = null
        }
        say(null)
        publish()
        return 1
    }

    /**
     * Learns until [untilMillis], keeping each stock read and each strategy tested.
     * True when no learning is left to do; false when it has to carry on later.
     */
    suspend fun learnSome(untilMillis: Long): Boolean = withContext(Dispatchers.Default) {
        if (!learnLock.tryLock()) return@withContext false
        try {
            learn(untilMillis)
        } finally {
            learnLock.unlock()
            publish()
        }
    }

    private suspend fun learn(untilMillis: Long): Boolean {
        var asked = 0
        var working: Boolean? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val state = (load() ?: return true).second ?: return true
            val job = state.job?.takeUnless { it.stopped } ?: return true
            val dir = folder(job)
            dir.mkdirs()
            cache.listFiles()?.filter { it.name != dir.name }?.forEach { it.deleteRecursively() }

            // 1. Each stock's prices, cut at the session fixed when this learning began and kept as they were.
            val missing = job.symbols.filterNot { bars(dir, it).exists() }.sortedBy { triedAt(dir, it) }
            for (symbol in missing) {
                currentCoroutineContext().ensureActive()
                if (clock() >= untilMillis) return false
                var read = sources.storedLong(symbol, job.through)
                if (read == null) {
                    if (!sources.hasHistory && asked >= STOCKS_A_RUN) break
                    asked++
                    val got = attempt { sources.longBars(symbol, job.through) }.orEmpty()
                    read = sources.storedLong(symbol, job.through)
                    // A history that stops short may be a failed download, so it is only taken after days of trying.
                    if (read == null) {
                        val reachable = working ?: networkWorks().also { working = it }
                        if (reachable) recordFailure(dir, symbol)
                        if (reachable && givenUp(dir, symbol)) {
                            read = got.takeIf { it.isNotEmpty() || job.symbols.any { other -> bars(dir, other).length() > 0 } }
                        }
                    }
                }
                if (read == null) {
                    File(dir, "${name(symbol)}.tried").writeText(clock().toString())
                    continue
                }
                val upTo = read.filter { ScanDigest.dayOf(it.openTimeMillis) <= job.through }
                // Kept before the file is saved, so a stock that has a file has had its stored bars replaced.
                if (upTo.isNotEmpty()) sources.keep(symbol, upTo.takeLast(KEPT_BARS))
                save(bars(dir, symbol), StrategyRepository.encode(upTo))
                publish()
            }
            // Most of the list with nothing to read, after every allowance: asking for ever would not help.
            val without = job.symbols.filter { bars(dir, it).length() == 0L }
            if (without.size * 2 > job.symbols.size && without.all { bars(dir, it).exists() || givenUp(dir, it) }) {
                edit { s ->
                    if (s.job?.id != job.id) s
                    else s.copy(job = job.copy(stopped = true), log = s.log + (s.lastSession to "Learning stopped: most stocks had no price history"))
                }
                return true
            }
            if (job.symbols.any { !bars(dir, it).exists() }) return false
            val series = job.symbols.associateWith { AutoRun.restate(StrategyRepository.decode(bars(dir, it).readText()), state.factors[it].orEmpty(), state.traded[it].orEmpty()) }
                .filterValues { it.isNotEmpty() }

            // 2. Each strategy, keeping the ones already tuned on exactly these prices and costs.
            val market = Market(series)
            val windows = AutoLearner.windows(market.sessions)
            val exits = AutoLearner.exits(state.settings)
            val (fit, left) = AutoRun.units({ s -> unit(dir, s).takeIf(File::exists)?.readText() }, market, windows, exits)
            val tuned = fit.toMutableList()
            for (strategy in left) {
                currentCoroutineContext().ensureActive()
                if (clock() >= untilMillis) return false
                val unit = AutoLearner.tune(strategy, series, windows, exits)
                save(unit(dir, strategy), unit.encode())
                tuned += unit
                publish()
            }

            // 3. Judging, as one last piece of work.
            if (clock() >= untilMillis) return false
            val index = attempt { sources.nifty() }.orEmpty().mapKeys { it.key.toEpochDay() }
            val judged = AutoLearner.judge(tuned, market, windows, index, state.settings, runs = (state.report?.runs ?: 0) + 1)
            // Missing Nifty prices come with a later run.
            val report = (judged as? Judgement.Done)?.report ?: return false
            // A stored bar newer than any just learned from may be one an older version left half formed.
            val checked = series.filter { (symbol, bars) -> reaches(bars.last().openTimeMillis, sources.newestStored(symbol)) }.keys
            synchronized(lock) {
                val current = load()?.second ?: return true
                // Reset, a new list or new money rules since: nothing of this goes in; look again.
                if (current.job?.id != job.id || current.settings.copy(trial = true) != state.settings.copy(trial = true)) return@synchronized
                val first = current.report == null
                val through = if (first) maxOf(current.lastSession, AutoRun.lastFinished(clock())) else current.lastSession
                val picks = AutoLearner.picks(report, current.settings.trial)
                val said = if (picks.isEmpty()) "Learned: nothing passed, so it holds cash"
                else "Learned: will trade ${picks.joinToString { it.rule.strategy.label }}" +
                    if (picks.any { it.trial }) " (${AutoTrader.TRIAL_LABEL})" else ""
                write(
                    current.copy(
                        report = report, picks = picks, symbols = job.symbols, job = null, lastSession = through,
                        asked = null, verified = current.verified + checked, log = current.log + (through to said),
                    ),
                )
                dir.deleteRecursively()
            }
            postLog()
        }
    }

    private suspend fun work(fetch: Boolean) {
        // Again only when something else wrote in between.
        repeat(3) {
            val (raw, state) = load() ?: return publish()
            if (state == null) return publish()
            var next: AutoState = state
            var due: Long? = null
            if (state.report != null) {
                val last = AutoRun.lastFinished(clock())
                if (last > state.lastSession) next = advance(next, last, fetch)
                next = withIndex(next, fetch)
                if (fetch) next = relearnIfDue(next)
                due = AutoRun.tradingDays(next.lastSession, last).firstOrNull()
            }
            val done = synchronized(lock) {
                if (load()?.first != raw) false else {
                    if (next != state) write(next)
                    true
                }
            }
            if (done) {
                pageState.update { it.copy(pricesDue = due) }
                publish()
                postLog()
                if (next.job?.stopped == false) sources.startLearning()
                return
            }
        }
    }

    /** [state] carried through every finished session up to [due] whose prices are in. */
    private suspend fun advance(state: AutoState, due: Long, fetch: Boolean): AutoState {
        val held = state.trades.filter { it.open }.map { it.symbol }.distinct()
        val all = (state.symbols + held).distinct()
        var verified = state.verified
        // Bars stored before only final ones were kept may be half formed, so a stock is read once
        // it has been downloaded again.
        suspend fun read(): Map<String, List<Candle>>? = attempt { sources.bars(all) }?.let { raw ->
            raw.filterKeys { it in verified }
                .mapValues { (_, bars) -> bars.filter { ScanDigest.dayOf(it.openTimeMillis) <= due }.sortedBy { it.openTimeMillis } }
        }
        var bars = read() ?: return state
        val days = AutoRun.tradingDays(state.lastSession, due)
        fun lacking() = all.filter { symbol ->
            val has = bars[symbol].orEmpty().mapTo(HashSet()) { ScanDigest.dayOf(it.openTimeMillis) }
            days.any { it !in has }
        }

        var asked = state.asked?.takeIf { it.day == due } ?: Asked(due)
        val mayAsk = fetch && clock() >= asked.nextAt
        if (fetch && lacking().isNotEmpty()) {
            state.settings.list.index?.let { index -> attempt { sources.indexSession(index, due) } }
            bars = read() ?: return state
            // Those never asked first. One that answered may still lack the bar, published late, so it is asked again.
            val wanted = lacking().sortedBy { it in asked.symbols }
            if (wanted.isNotEmpty() && clock() >= asked.nextAt) {
                val tried = ArrayList<String>()
                for (symbol in wanted) {
                    // Looked at each time: the login can end part way through.
                    if (!sources.hasHistory && tried.size >= STOCKS_A_SYNC) break
                    tried += symbol
                    val before = sources.newestStored(symbol)
                    val got = attempt { sources.topUp(symbol, full = symbol !in verified) }
                    // Short of the newest bar already stored, that bar is still the old one: as good as no answer.
                    val answered = got != null && (symbol in verified || reaches(got, before))
                    if (answered) verified = verified + symbol
                    asked = asked.copy(symbols = asked.symbols + symbol, unanswered = if (answered) asked.unanswered - symbol else asked.unanswered + symbol)
                }
                bars = read() ?: return state
                val still = lacking().toSet()
                // Longer waits only once everything missing has had a turn, or some would miss theirs.
                val failures = if (tried.all { it in still } && still.all { it in asked.symbols }) asked.failures + 1 else 0
                asked = asked.copy(failures = failures, nextAt = if (failures == 0) 0 else clock() + waitAfter(failures))
            }
        }

        // A bonus can look like a fall, or have moved the history already. NSE is asked about it; the
        // market's list, which can miss or lag a row, is trusted only when NSE is silent.
        val listed = if (fetch) attempt { sources.priceEvents() } else null
        // No share factor ever comes for rights or a demerger, so they are no reason to hold a stock back.
        val sized = listed?.let { l -> PriceEvents(l.from, l.to, l.all.filter { it.action != PriceAction.RIGHTS && it.action != PriceAction.DEMERGER }) }
        fun events(symbol: String, from: Long, to: Long) = sized?.between(symbol, LocalDate.ofEpochDay(from), LocalDate.ofEpochDay(to))
        val unsized = ArrayList<String>()
        var factors = state.factors
        var traded = state.traded
        val withheld = HashMap<String, List<Candle>>()
        val unexplained = HashMap<String, Pair<Long, Double>>()
        var unsettled = false
        var latest = due
        for (symbol in held) {
            val seen = state.closes[symbol] ?: continue
            val own = bars[symbol]?.takeIf { it.isNotEmpty() } ?: continue
            val last = seen.last().first
            val known = factors[symbol].orEmpty()
            val closes = traded[symbol].orEmpty()
            val applied = { _: Long, to: Long -> known.any { it.first == to } }
            // With a factor still to be worked through, restate judges the remembered close itself.
            val moved = if (known.none { it.first > last }) AutoRun.moved(own, seen) else null
            val event = events(symbol, last + 1, if (moved == null) due else due + AHEAD_DAYS)?.isNotEmpty() == true
            val unread = AutoRun.restate(own, known, closes, last).isEmpty()
            val restated = moved != null && (event || events(symbol, last + 1, due) == null)
            val ask = unread || restated || AutoRun.fall(own, last, explained = applied) != null
            val told = if (ask && mayAsk) attempt { sources.shareFactors(symbol, LocalDate.ofEpochDay(last)) } else null
            val explained = if (told != null || !mayAsk) applied
            else { from: Long, to: Long -> applied(from, to) || events(symbol, from, to)?.isEmpty() == true }
            val fall = AutoRun.fall(own, last, explained = explained)
            val inDoubt = unread || restated || fall != null
            val word = told?.let { settle(symbol, it, own, seen, known, closes, due) }
            if (word != null) {
                bars = bars + (symbol to word.bars)
                if (word.factors != known) {
                    factors = factors + (symbol to word.factors)
                    traded = traded + (symbol to word.traded)
                    continue
                }
            } else if (inDoubt) {
                unsettled = true
                AutoRun.fall(AutoRun.restate(own, known, closes), last, AutoRun.WAIT_FALL, explained = explained)
                    ?.takeIf { AutoRun.tradingDays(it, due).size < AutoRun.WAIT_SESSIONS }?.let { latest = minOf(latest, it - 1) }
                // The engine reads a wide enough gap as a split by itself; anything smaller it would take for a fall.
                val small = (moved != null && maxOf(moved, 1 / moved) < CorporateActions.MIN_GAP) ||
                    AutoRun.fall(own, last, splits = false, explained = explained) != null
                if (unread || (small && (told != null || event))) {
                    // Before a fall in question the bars are as they were traded; otherwise none can be trusted.
                    val before = own.filter { moved == null && fall != null && ScanDigest.dayOf(it.openTimeMillis) < fall }
                    withheld[symbol] = AutoRun.restate(before, known, closes, last).ifEmpty { AutoRun.rememberedOnly(seen) }
                    sized?.between(symbol, LocalDate.ofEpochDay(last + 1), LocalDate.ofEpochDay(due))
                        ?.firstOrNull { e -> mayAsk && e.action == PriceAction.BONUS && told?.none { it.first == e.exDate } != false }
                        ?.let { unsized += "$symbol set aside: NSE gives no ratio yet for its bonus of ${it.exDate}" }
                    continue
                }
            }
            if (moved != null) AutoRun.remembered(own, seen)?.let { unexplained[symbol] = it }
        }
        if (mayAsk && unsettled && lacking().isEmpty()) {
            val failures = (state.asked?.takeIf { it.day == due }?.failures ?: 0) + 1
            asked = asked.copy(failures = failures, nextAt = clock() + waitAfter(failures))
        }
        // A withheld stock has its bars, so the others do not wait for it as for a missing one.
        val ready = minOf(latest, AutoRun.readyThrough(Market(bars), state.symbols, held, state.lastSession, due, asked.symbols, asked.unanswered))
        // The trades are about to be restated: should the reason be told later, it must not count again.
        if (ready > state.lastSession) unexplained.forEach { (symbol, close) -> traded = traded + (symbol to (traded[symbol].orEmpty() + (ready to close))) }

        val kept = state.copy(
            asked = asked.takeIf { it.symbols.isNotEmpty() || it.failures > 0 }, factors = factors, verified = verified, traded = traded,
        )
        // Nothing was asked, so nothing is given up on: the next step that may ask goes on from here.
        if (!mayAsk && unsettled) return kept.copy(traded = state.traded)
        if (ready <= state.lastSession) return kept
        val market = Market(
            bars.mapValues { (symbol, own) -> withheld[symbol] ?: AutoRun.restate(own, factors[symbol].orEmpty(), traded[symbol].orEmpty()) },
            withheld.keys,
            listed?.all.orEmpty().filter { it.action != PriceAction.CONSOLIDATION }.groupBy({ it.symbol }, { it.exDate.toEpochDay() })
                .mapValues { (symbol, dates) -> dates.filter { AutoRun.skewed(bars[symbol].orEmpty(), it, factors[symbol].orEmpty()) } },
            // The list too: an order placed and filled within this catch-up can also be sold in it.
            sources.tradeToTrade((kept.symbols + kept.trades.filter { it.open }.map { it.symbol }).toSet()),
        )
        val next = AutoTrader.catchUp(kept, market, ready)
        // Under a day only now worked through: the Desk ignores a day it already has.
        return next.copy(log = next.log + unsized.filter { line -> next.log.none { it.second == line } }.map { ready to it })
    }

    /** A stock whose prices are explained: its bars as they now are, and every factor known of it. */
    private class Settled(val bars: List<Candle>, val factors: List<Pair<Long, Double>>, val traded: Map<Long, Pair<Long, Double>>)

    /**
     * Reads what NSE [told] of [symbol] since its last remembered session, and asks for its whole history when
     * that is something new, so that all of it is on one scale. Null while that cannot be told.
     */
    private suspend fun settle(
        symbol: String, told: List<Pair<LocalDate, Double>>, bars: List<Candle>, seen: List<Pair<Long, Double>>, known: List<Pair<Long, Double>>,
        traded: Map<Long, Pair<Long, Double>>, due: Long,
    ): Settled? {
        val last = seen.last().first
        val news = told.map { it.first.toEpochDay() to it.second }.filter { (at, _) -> at > last && known.none { it.first == at } }.sortedBy { it.first }
        val new = news.filter { it.first <= due }
        val asItIs = AutoRun.restate(bars, known, traded, last).takeIf { it.isNotEmpty() }?.let { Settled(bars, known, traded) }
        if (new.isEmpty() && asItIs != null) return asItIs

        val got = attempt { sources.topUp(symbol, full = true) } ?: return null
        val pending = (known + new).filter { it.first > last }.minOfOrNull { it.first } ?: return null
        val eve = bars.lastOrNull { ScanDigest.dayOf(it.openTimeMillis) < pending } ?: return null
        if (!reaches(got, eve.openTimeMillis)) return null
        val fresh = attempt { sources.bars(listOf(symbol)) }?.get(symbol).orEmpty()
            .filter { ScanDigest.dayOf(it.openTimeMillis) <= due }.sortedBy { it.openTimeMillis }
        val all = (known + new).sortedBy { it.first }
        val close = known.firstNotNullOfOrNull { (at, _) -> traded[at]?.takeIf { at > last } }
        // The trades may have followed this very event before it was told of; the close from before that comes first.
        val early = traded.filterKeys { at -> known.none { it.first == at } && pending - at in 1..2L * AHEAD_DAYS }.maxByOrNull { it.key }?.value
        for (asTraded in if (close != null) listOf(close) else listOfNotNull(early, AutoRun.remembered(fresh, seen))) {
            val closes = traded + new.associate { it.first to asTraded }
            if (AutoRun.restate(fresh, all, closes, last).isNotEmpty()) return Settled(fresh, all, closes)
        }
        return asItIs.takeIf { new.isEmpty() }
    }

    /** The Nifty's close for each day that has none yet; it often arrives after the stocks'. */
    private suspend fun withIndex(state: AutoState, fetch: Boolean): AutoState {
        if (!fetch || state.days.all { it.index != null }) return state
        val index = attempt { sources.nifty() } ?: return state
        return state.copy(days = state.days.map { d -> if (d.index != null) d else d.copy(index = index[LocalDate.ofEpochDay(d.day)]) })
    }

    private suspend fun relearnIfDue(state: AutoState): AutoState {
        val report = state.report ?: return state
        if (state.job != null) return state
        // Weekdays first, which costs nothing; the bars then say how many were really sessions.
        if (AutoRun.tradingDays(report.learnedThrough, state.lastSession).size < WalkForward.TEST) return state
        val market = attempt { sources.bars(state.symbols) }?.let(::Market) ?: return state
        if (market.sessionsSince(report.learnedThrough, state.lastSession) < WalkForward.TEST) return state
        // A list that cannot be read, or is now empty, is tried again later; the old one trades on.
        val symbols = attempt { sources.symbols(state.settings.list) }?.let(::capped)?.takeIf { it.isNotEmpty() } ?: return state
        return state.copy(job = LearnJob(clock(), state.lastSession, symbols))
    }

    private fun capped(symbols: List<String>) = symbols.map { it.trim().uppercase() }.distinct().sorted().take(MOST_STOCKS)

    private suspend fun symbolsFor(settings: AutoSettings): List<String>? {
        val label = settings.list.label
        val read = attempt { sources.symbols(settings.list) }
        when {
            read == null -> say("The $label list could not be read. Try again with a connection.")
            read.isEmpty() -> say("The $label list is empty, so there is nothing to trade.")
            else -> return capped(read)
        }
        return null
    }

    private suspend fun postLog() {
        val state = load()?.second ?: return
        // Posted again on later runs too: the Desk ignores a key it has, so a kill loses no line.
        val notices = state.log.filter { it.first > state.lastSession - LOG_DAYS }.groupBy({ it.first }, { it.second })
            // Its lines are plain words; they can only name stocks it was set to trade or has traded.
            .map { (day, lines) -> DeskNotice("auto#$day", DeskTag.AUTO_TRADER, "Auto trader (paper)", lines.joinToString("\n"), state.symbols + state.trades.map { it.symbol }) }
        if (notices.isNotEmpty()) attempt { sources.note(notices) }
    }

    /** Applies [change] to the state as it is now; [change] must be quick, as it runs under the lock. */
    private fun edit(change: (AutoState) -> AutoState) {
        synchronized(lock) {
            val state = load()?.second ?: return
            val next = change(state)
            if (next != state) write(next)
        }
        publish()
    }

    private fun write(state: AutoState) {
        val text = state.encode()
        // Text that could not be read back would lose the trader, so it is never saved.
        check(AutoState.decode(text) != null) { "The auto trader's state did not survive encoding" }
        store.write(text)
    }

    /** The saved text and what it says; null when it could not even be read, and then nothing is written. */
    private fun load(): Pair<String?, AutoState?>? = synchronized(lock) {
        val raw = runCatching { store.read() }.getOrElse { return null }
        val state = AutoState.decode(raw)
        if (raw != null && state == null) runCatching { store.setAside(raw) }.getOrElse { return null }
        raw to state
    }

    private fun say(problem: String?) = pageState.update { it.copy(problem = problem) }

    private fun publish() {
        synchronized(lock) {
            val loaded = load()
            val state = loaded?.second
            val job = state?.job?.takeUnless { it.stopped }
            val learning = job?.let {
                val files = folder(it).list().orEmpty()
                Learning(
                    stocksRead = it.symbols.count { s -> "${name(s)}.csv" in files },
                    stocks = it.symbols.size,
                    strategiesTested = files.count { f -> f.endsWith(".unit") },
                )
            }
            val unreadable = when {
                loaded == null -> "The saved auto trader could not be read just now. Nothing has been changed."
                loaded.first != null && state == null ->
                    "The saved auto trader is damaged. A copy of it is kept on this phone; starting again makes a new one."
                else -> null
            }
            pageState.update {
                it.copy(state = state, loading = false, learning = learning, problem = unreadable ?: it.problem, canUndo = state == null && undo != null)
            }
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun folder(job: LearnJob) = File(cache, job.through.toString())
    private fun name(symbol: String) = symbol.filter { it.isLetterOrDigit() || it in "&-" }
    private fun bars(dir: File, symbol: String) = File(dir, "${name(symbol)}.csv")
    private fun unit(dir: File, strategy: Strategy) = File(dir, "${strategy.name}.unit")
    /** A new learning after a stopped one starts with nothing held against any stock. */
    private fun forgetStopped(state: AutoState) {
        if (state.job?.stopped == true) cache.deleteRecursively()
    }

    /** Whether NSE is really answering now: a Nifty close from the last finished session, or the one before. */
    private suspend fun networkWorks(): Boolean {
        val last = AutoRun.lastFinished(clock())
        var before = last - 1
        while (AutoRun.tradingDays(before - 1, before).isEmpty()) before--
        return attempt { sources.niftyNow() }.orEmpty().keys.any { it.toEpochDay() >= before }
    }

    private fun waitAfter(failures: Int) = minOf(FIRST_WAIT_MS shl minOf(failures - 1, 10), LONGEST_WAIT_MS)

    /** Whether a download whose newest bar opens at [got] replaced the newest one [stored]. */
    private fun reaches(got: Long, stored: Long?) = stored == null || ScanDigest.dayOf(got) >= ScanDigest.dayOf(stored)

    /** At most one a day. Only days on which NSE answered are recorded, so a stretch offline costs nothing. */
    private fun recordFailure(dir: File, symbol: String) {
        val tries = failures(dir, symbol)
        if (tries.none { ScanDigest.dayOf(it) == ScanDigest.dayOf(clock()) }) {
            save(File(dir, "${name(symbol)}.failed"), (tries + clock()).joinToString("\n"))
        }
    }

    private fun failures(dir: File, symbol: String): List<Long> =
        File(dir, "${name(symbol)}.failed").takeIf { it.exists() }?.readLines()?.mapNotNull(String::toLongOrNull).orEmpty()

    private fun givenUp(dir: File, symbol: String): Boolean {
        val tries = failures(dir, symbol)
        return tries.size >= TRIES_BEFORE_GIVING_UP && clock() - tries.first() >= GIVE_UP_MS
    }

    private fun triedAt(dir: File, symbol: String) =
        File(dir, "${name(symbol)}.tried").takeIf { it.exists() }?.readText()?.toLongOrNull() ?: 0L

    /** Whole or not at all, so a kill never leaves half a file to be learned from. */
    private fun save(file: File, text: String) {
        val part = File(file.path + ".part")
        part.writeText(text)
        check(part.renameTo(file)) { "Could not save ${file.name}" }
    }

    private companion object {
        const val MOST_STOCKS = 50
        /** NSE takes twenty requests for one stock's history. */
        const val STOCKS_A_RUN = 2
        /** As [CandleRepository.warm] spends on a sync. */
        const val STOCKS_A_SYNC = 4
        const val GIVE_UP_MS = 3L * 24 * 60 * 60 * 1000
        const val TRIES_BEFORE_GIVING_UP = 3
        const val FIRST_WAIT_MS = 15L * 60 * 1000
        const val LONGEST_WAIT_MS = 4L * 60 * 60 * 1000
        /** About two years. */
        const val KEPT_BARS = 500
        /** Far enough for a weekend and a holiday between the last session and an ex-date. */
        const val AHEAD_DAYS = 5
        const val LOG_DAYS = 7
    }
}
