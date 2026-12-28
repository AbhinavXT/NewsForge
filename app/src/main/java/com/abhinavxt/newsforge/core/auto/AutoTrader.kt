package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperCosts
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.plan.TradeRecord
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Moves a pretend portfolio through finished sessions. The live trader and the tests of past
 * prices both come through here, so they cannot follow different rules.
 */
object AutoTrader {
    const val STOP_PERCENT = 8.0
    /** Stored in a trial trade's note; never change it. [TRIAL_LABEL] is the wording. */
    const val TRIAL_CODE = "trial"
    const val TRIAL_LABEL = "Trial, not proven"
    /** Processed bars remembered for each held stock, in case one is missing from a later history. */
    private const val CLOSES_KEPT = 5
    private const val CAUGHT_UP = " (caught up later)"
    private const val RESCALE_AT = 0.04
    private const val SUSPENDED_AFTER = 20
    const val PICKS_LAPSE_AFTER = 70
    const val BARRED_FOR = 250
    private const val DROP_AFTER = 10
    private const val LOG_LINES = 500

    fun freeCash(state: AutoState): Double = book(state).cash - reserve(state.trades)

    /** The pot at the last processed closes, net of the charges set aside. */
    fun value(state: AutoState): Double = book(state).equity - reserve(state.trades)

    /** The paper book's sums over the open trades only, the closed ones already being in the cash. */
    private fun book(state: AutoState) = PaperBook.stats(
        state.settings.money + state.realised, state.trades.filter { it.open }, state.closes.mapValues { it.value.last().second },
    )

    /** Closed live trades, trial and proven never mixed; each in per cent of what it cost, after charges. */
    fun record(state: AutoState, trial: Boolean, strategy: Strategy? = null): TradeRecord? = TradeRecord.of(
        state.trades.filter { isTrial(it) == trial && (strategy == null || strategyOf(it) == strategy) }.mapNotNull(::percent),
    )

    fun isTrial(t: PaperTrade): Boolean = t.note == TRIAL_CODE

    /** Buying stops and waiting orders are cancelled; open trades keep their exits. */
    fun paused(state: AutoState): AutoState {
        val s = Run(state, state.lastSession)
        s.trades.filter { it.pending }.forEach { s.cancel(it, "paused") }
        return s.done().copy(pause = Pause.READER)
    }

    /** Only the reader resumes, and the fall is then measured from what the pot is worth now. */
    fun resumed(state: AutoState): AutoState = if (state.pause == null) state else state.copy(pause = null, high = value(state))

    /**
     * Restates open trades in stocks whose history was re-scaled since it was last read, known
     * by a past close that has moved. Running it again changes nothing.
     * The newest remembered bar still in the history is compared; all of them are on one scale.
     */
    fun rescale(state: AutoState, market: Market): AutoState {
        var out = state
        for ((symbol, seen) in state.closes) {
            val (day, close) = seen.lastOrNull { (market.bar(symbol, it.first)?.close ?: 0.0) > 0 } ?: continue
            val now = market.bar(symbol, day)!!.close
            if (abs(now / close - 1) <= RESCALE_AT) continue
            val factor = simpleRatio(close / now, now)
            // A waiting order is sized afresh when it fills, and must not be closed before it was ever bought.
            val trades = out.trades.map {
                if (it.open && !it.pending && it.symbol == symbol) PaperBook.rescaled(it, factor, closeMillis(out.lastSession)) else it
            }
            out = out.withTrades(trades).copy(
                closes = out.closes + (symbol to seen.map { (d, c) -> d to (market.bar(symbol, d)?.close?.takeIf { it > 0 } ?: (c / factor)) }),
                log = (out.log + (out.lastSession to "$symbol restated for a split or bonus")).takeLast(LOG_LINES),
            )
        }
        return out
    }

    /**
     * Runs every session after the last one, up to [through]. A trader that has never run takes
     * only the latest: it did not exist on the earlier days.
     */
    fun catchUp(state: AutoState, market: Market, through: Long): AutoState {
        val due = market.sessions.filter { it > state.lastSession && it <= through }
        return (if (state.lastSession == 0L) due.takeLast(1) else due).fold(state) { s, day ->
            val next = step(s, market, day)
            if (day == due.last()) next
            else next.copy(log = next.log.map { (at, text) -> at to if (at == day && text.startsWith("Will ")) text + CAUGHT_UP else text })
        }
    }

    /** Fill, exit, value, pause, drop, decide, in that order. Reads no bar after [day]. */
    fun step(state: AutoState, market: Market, day: Long): AutoState {
        if (day <= state.lastSession || !market.isSession(day)) return state
        val restated = rescale(state, market)
        val run = Run(restated, day, unsure(restated, market, day))
        run.unsure.sorted().forEach { run.say("Left $it alone: its price history is missing days, so a split could not be ruled out") }
        fill(run, market)
        exit(run, market)
        value(run, market)
        drop(run)
        decide(run, market)
        return run.done()
    }

    /**
     * A split or bonus is a simple ratio, but measured from rounded prices it lands a hair off and
     * would cost a whole share. Takes that ratio when [factor] is within 0.01% of it, or within one
     * price tick of [price] if that is wider; any other factor stays as measured.
     */
    private fun simpleRatio(factor: Double, price: Double): Double = (1..10).asSequence()
        .map { (factor * it).roundToInt().toDouble() / it }
        .firstOrNull { abs(it / factor - 1) <= maxOf(1e-4, 0.05 / price) } ?: factor

    /** Stocks trading today whose remembered bars are all gone, so a split could not be seen. */
    private fun unsure(state: AutoState, market: Market, day: Long): Set<String> = state.closes.filter { (symbol, seen) ->
        market.bar(symbol, day) != null && seen.none { market.bar(symbol, it.first) != null }
    }.keys

    /** One session's working copy. */
    private class Run(val start: AutoState, val day: Long, val unsure: Set<String> = emptySet()) {
        val stamp: Long = closeMillis(day)
        var trades = start.trades
        var state = start
        private val log = ArrayList<Pair<Long, String>>()

        fun say(text: String) {
            log += day to text
        }

        fun cancel(order: PaperTrade, why: String) {
            trades = trades.filterNot { it.id == order.id }
            say("Cancelled the order for ${order.symbol}: $why${mark(isTrial(order))}")
        }

        fun replace(t: PaperTrade) {
            trades = trades.map { if (it.id == t.id) t else it }
        }

        /** The working state with the trades as they stand. */
        fun now(): AutoState = state.withTrades(trades)

        fun done(): AutoState {
            val held = trades.filter { it.open }.map { it.symbol }.toSet()
            return now().copy(closes = state.closes.filterKeys { it in held }, log = (state.log + log).takeLast(LOG_LINES))
        }
    }

    /** Sizes each waiting order to the real open, in the order it was ranked. */
    private fun fill(run: Run, market: Market) {
        val orders = run.trades.filter { it.pending }
        if (orders.isEmpty()) return
        val settings = run.state.settings
        // Taken before any sale: this morning's money is not spent until the evening.
        var free = freeCash(run.now().copy(trades = run.trades.filterNot { it.pending }))
        val pot = value(run.now())
        for (order in orders) {
            val bar = market.bar(order.symbol, run.day)?.takeIf { it.high > it.low && it.open > 0 }
            val why = when {
                run.state.pause != null -> "paused"
                isTrial(order) && !settings.trial -> "trial trading is off"
                order.symbol in run.unsure -> "its price history is incomplete"
                bar == null -> "no price at the open"
                else -> null
            }
            if (why != null || bar == null) {
                run.cancel(order, why.orEmpty())
                continue
            }
            val price = PaperBook.slipped(bar.open, buying = true)
            val stop = price * (1 - STOP_PERCENT / 100)
            val sized = minOf(order.quantity, PaperBook.sizeFor(price, stop, pot * settings.riskPercent / 100, free))
            val filled = affordable(order.copy(entry = price, stop = stop, firstStop = stop), sized, free)
            if (filled == null) {
                run.cancel(order, "not enough cash at the open")
                continue
            }
            free -= filled.cost + PaperCosts.toClose(filled)
            // The book adds the slippage itself when it fills, to the same price.
            run.replace(filled)
        }
    }

    /**
     * Stops, targets and strategy sales. A trade-to-trade stock ([Market.tradeToTrade]) is not sold in the
     * session it was bought in: its stop and target are checked from the next session, so that day's fall or
     * rise is not acted on. A stock whose series is not known is treated as any other.
     */
    private fun exit(run: Run, market: Market) {
        val quotes = run.trades.filter { it.open && it.symbol !in run.unsure }.map { it.symbol }.distinct().mapNotNull { symbol ->
            val bar = market.bar(symbol, run.day)?.takeIf { it.high > it.low } ?: return@mapNotNull null
            symbol to DeskPayload(
                symbol = symbol, kind = "quote", timestampMillis = run.stamp, ltp = bar.close,
                dayOpen = bar.open, dayHigh = bar.high, dayLow = bar.low,
            )
        }.toMap()
        val before = run.trades.associateBy { it.id }
        // Splits are already dealt with by rescale. Saying "read, none" for every stock stops the book
        // from holding orders, and trades across a fall, while it waits to hear of one.
        // Orders are cancelled in [fill]: the book's own one-day rule needs a calendar of past holidays.
        run.trades = PaperBook.advance(run.trades, quotes, run.stamp, wholeDay = true, shares = quotes.mapValues { emptyList() }, dayOrders = false, tradeToTrade = market.tradeToTrade)
        for (t in run.trades) {
            val was = before.getValue(t.id)
            if (was.pending && !t.pending) run.say("Bought ${t.quantity} ${t.symbol} at ${money(t.entry)}${mark(isTrial(t))}")
            if (was.open && !t.open) run.say(sold(t))
        }
        for (t in run.trades.filter { it.open && !it.pending && it.symbol !in market.withheld && market.bar(it.symbol, run.day) == null }) {
            val (seen, close) = run.state.closes[t.symbol]?.last() ?: continue
            if (market.sessionsSince(maxOf(seen, market.lastBarDay(t.symbol, run.day) ?: seen), run.day) < SUSPENDED_AFTER) continue
            val closed = t.copy(exit = PaperBook.slipped(close, buying = false), closedAtMillis = run.stamp, exitReason = "Stopped trading")
            run.replace(closed)
            run.say(sold(closed))
        }
    }

    private fun value(run: Run, market: Market) {
        val seen = run.trades.filter { it.open && it.symbol !in run.unsure }.mapNotNull { t ->
            val close = market.bar(t.symbol, run.day)?.close?.takeIf { it > 0 } ?: return@mapNotNull null
            t.symbol to (run.state.closes[t.symbol].orEmpty() + (run.day to close)).takeLast(CLOSES_KEPT)
        }
        run.state = run.state.copy(closes = run.state.closes + seen, lastSession = run.day)
        val now = run.now()
        val value = value(now)
        val invested = now.trades.filter { it.open && !it.pending }.sumOf { (now.closes[it.symbol]?.last()?.second ?: it.entry) * it.quantity }
        val high = maxOf(now.high, value)
        run.state = run.state.copy(days = now.days + DayValue(run.day, value, invested, null), high = high)
        val limit = now.settings.pauseFall
        if (now.pause == null && value <= high * (1 - limit / 100)) {
            run.state = run.state.copy(pause = Pause.FALL)
            run.say("Stopped buying: the pot fell ${String.format(Locale.US, "%.0f", (1 - value / high) * 100)}% from its best")
        }
    }

    /** A pick whose live trades fall well short of its test is dropped and barred. */
    private fun drop(run: Run) {
        for (pick in run.state.picks) {
            val tested = pick.tested ?: continue
            val strategy = pick.rule.strategy
            val since = run.state.dropped[strategy] ?: Long.MIN_VALUE
            // Only trades opened since an earlier drop, or the old ones would drop it again at once.
            val live = run.trades.filter { isTrial(it) == pick.trial && strategyOf(it) == strategy && PaperBook.istDay(it.openedAtMillis) > since }
                .mapNotNull(::percent)
            if (live.size < DROP_AFTER || live.average() >= tested.averagePercent - 2 * tested.spreadPercent / sqrt(live.size.toDouble())) continue
            run.state = run.state.copy(picks = run.state.picks - pick, dropped = run.state.dropped + (strategy to run.day))
            run.say("Dropped ${strategy.label}: its live trades are far short of its test${mark(pick.trial)}")
        }
    }

    private fun decide(run: Run, market: Market) {
        for (t in run.trades.filter { it.open && !it.pending && it.sellAfter == null && it.symbol !in run.unsure }) {
            val rule = Watched.decode(t.setup).firstOrNull() ?: continue
            if (market.holds(rule, t.symbol, run.day) != false) continue
            if (!market.wasIn(rule, t.symbol, PaperBook.istDay(t.openedAtMillis), run.day)) continue
            run.replace(t.copy(sellAfter = run.stamp))
            run.say("Will sell ${t.symbol} at the next open: ${rule.strategy.label} says out${mark(isTrial(t))}")
        }

        val state = run.now()
        val settings = state.settings
        if (state.pause != null) return
        if (state.report != null && market.sessionsSince(state.report.learnedThrough, run.day) > PICKS_LAPSE_AFTER) return
        val picks = state.picks.filter { pick ->
            (settings.trial || !pick.trial) &&
                state.dropped[pick.rule.strategy]?.let { market.sessionsSince(it, run.day) < BARRED_FOR } != true
        }.sortedBy { it.tested?.luckPercent ?: 0.0 }
        val busy = state.trades.filter { it.open }.map { it.symbol }.toMutableSet()
        var slots = settings.maxOpen - state.trades.count { it.open }
        var free = freeCash(state)
        val pot = value(state)
        var n = 0
        for (pick in picks) {
            val turned = state.symbols.filter { it !in busy && it !in run.unsure && market.turned(pick.rule, it, run.day) == true }
                .sortedWith(compareByDescending<String> { market.tradedValue(it, run.day) }.thenBy { it })
            for (symbol in turned) {
                if (slots <= 0) return
                if (market.skewed(symbol, run.day)) {
                    run.say("Did not order $symbol: a bonus, split, rights issue or demerger in the past year still shows as a fall in its prices${mark(pick.trial)}")
                    continue
                }
                val close = market.bar(symbol, run.day)?.close?.takeIf { it > 0 } ?: continue
                val stop = close * (1 - STOP_PERCENT / 100)
                val order = affordable(
                    PaperTrade(
                        id = run.day * 1000 + n + 1, symbol = symbol, long = true, quantity = 0, entry = close, stop = stop, target = null,
                        openedAtMillis = run.stamp, setup = pick.rule.key, pending = true, note = if (pick.trial) TRIAL_CODE else "",
                    ),
                    PaperBook.sizeFor(close, stop, pot * settings.riskPercent / 100, free), free,
                )
                if (order == null) {
                    run.say("Did not order $symbol: not enough cash${mark(pick.trial)}")
                    continue
                }
                n++
                slots--
                busy += symbol
                free -= order.cost + PaperCosts.toClose(order)
                run.trades = run.trades + order
                run.state = run.state.copy(closes = run.state.closes + (symbol to listOf(run.day to close)))
                run.say("Will buy ${order.quantity} $symbol at the next open: ${pick.rule.strategy.label} says in${mark(pick.trial)}")
            }
        }
    }

    /** [t] with as many of [shares] as [free] pays for, charges to close included; null if not one. */
    private fun affordable(t: PaperTrade, shares: Int, free: Double): PaperTrade? {
        var n = shares
        while (n > 0) {
            val sized = t.copy(quantity = n)
            val short = sized.cost + PaperCosts.toClose(sized) - free
            if (short <= 0) return sized
            n -= maxOf(1, (short / t.entry).toInt())
        }
        return null
    }

    private fun closeMillis(day: Long): Long =
        LocalDate.ofEpochDay(day).atTime(MarketClock.CLOSE_TIME).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private fun reserve(trades: List<PaperTrade>): Double = trades.filter { it.open }.sumOf { PaperCosts.toClose(it) }

    /** A closed trade's result in per cent of what it cost, after charges. */
    internal fun percent(t: PaperTrade): Double? = t.realised?.let { it / t.cost * 100 }

    private fun strategyOf(t: PaperTrade): Strategy? = Watched.decode(t.setup).firstOrNull()?.strategy

    private fun sold(t: PaperTrade): String =
        "Sold ${t.quantity} ${t.symbol} at ${money(t.exit!!)}: ${t.exitReason}. ${money(t.realised!!)} after charges${mark(isTrial(t))}"

    private fun mark(trial: Boolean): String = if (trial) " ($TRIAL_LABEL)" else ""

    private fun money(v: Double): String = PaperBook.rupees(v)
}
