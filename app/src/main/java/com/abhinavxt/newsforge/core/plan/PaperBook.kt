package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import java.time.LocalDate
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ln

/** A paper position: opened at the live price, closed by hand or when its stop or target trades. */
data class PaperTrade(
    val id: Long,
    val symbol: String,
    val long: Boolean,
    val quantity: Int,
    val entry: Double,
    val stop: Double?,
    val target: Double?,
    val openedAtMillis: Long,
    val setup: String = "",
    val exit: Double? = null,
    val closedAtMillis: Long? = null,
    val exitReason: String? = null,
    /** Placed but not filled; [entry] is what it is expected to cost until then. */
    val pending: Boolean = false,
    /** The most a buyer will pay, or the least a seller will take; null fills at the market. */
    val limit: Double? = null,
    /** Rupees the stop follows behind the best price seen; null leaves it where it was put. */
    val trail: Double? = null,
    /** Squared off at 3:20, as a broker does. */
    val intraday: Boolean = false,
    /** The furthest the price went for the trade, and against it. */
    val best: Double? = null,
    val worst: Double? = null,
    val note: String = "",
    /** Where the stop started, which is the risk R is counted in; [stop] may have moved since. */
    val firstStop: Double? = stop,
    val mistakes: Set<Mistake> = emptySet(),
    /** When its strategy said to get out; it sells at the next session's open. */
    val sellAfter: Long? = null,
    /** The last session (epoch day) whose splits and bonuses the shares and prices reflect; null is the day it was priced. */
    val sharesAsOf: Long? = null,
    /** The session a trailing stop last moved in, and the day's low (a short's high) made by then. */
    val raisedOn: Long? = null,
    val raisedPast: Double? = null,
    /** The first session in which a split or bonus check went unanswered; null once one is read. */
    val unreadSince: Long? = null,
) {
    val open: Boolean get() = exit == null
    fun pnlAt(price: Double): Double = (if (long) price - entry else entry - price) * quantity

    /** Before charges; null for an order that never filled, whose [exit] only marks it cancelled. */
    val gross: Double? get() = exit?.takeIf { !pending }?.let { pnlAt(it) }
    val charges: Double get() = PaperCosts.of(this)

    /** What the trade made after every charge. */
    val realised: Double? get() = gross?.let { it - charges }
    val cost: Double get() = entry * quantity
    val rMultiple: Double?
        get() {
            return rAt(exit?.takeIf { !pending } ?: return null)
        }
    val bestR: Double? get() = best?.let(::rAt)
    val worstR: Double? get() = worst?.let(::rAt)

    fun rAt(price: Double): Double? {
        val risk = firstStop?.let { abs(entry - it) }?.takeIf { it > 1e-9 } ?: return null
        return (if (long) price - entry else entry - price) / risk
    }
}

data class PaperStats(
    val startCash: Double,
    val cash: Double,
    val openValue: Double,
    val equity: Double,
    val realised: Double,
    val unrealised: Double,
    val closed: Int,
    val winRate: Double?,
    val averageR: Double?,
    val maxDrawdown: Double,
    /** Equity after each closed trade, oldest first, starting from [startCash]. */
    val curve: List<Double>,
    val charges: Double = 0.0,
) {
    val returnPercent: Double get() = (equity / startCash - 1) * 100
}

/**
 * The paper book: virtual cash, positions marked to the live price, and stops and targets
 * that close themselves.
 *
 * Orders at the market pay [SLIPPAGE], limits fill only when the price trades through them, and
 * every closed trade pays what a broker and the state would take: see [PaperCosts].
 *
 * An exit is checked against the last price on the day a trade was opened, since the day's
 * high and low may have come before the entry; on later days against the day's range too,
 * so a stop touched while the app slept still counts. When both stop and target sit inside
 * one day's range, the stop is assumed first, and a stop the market opened beyond fills at
 * the open: a paper book that flatters itself teaches the
 * wrong lesson. A trailing stop raised during a day answers only to prices after the raise.
 *
 * A split or bonus restates an open trade before its first check on or after the ex-date. Until
 * a stock's events are read, a gap of [UNREAD_GAP] is left alone for up to [MAX_BLIND_SESSIONS]
 * sessions from the first that went unread, and no order fills on a new day.
 *
 * Shares of a trade-to-trade stock are not sold in the session they were bought in, by stop, target,
 * trail or square-off: see [TradeToTrade]. Those are checked from the next session, against that
 * session's prices. An intraday buy of one still open then is held for delivery: see [TradeToTrade.delivered].
 *
 * A market order lives for one session: the one it was placed in, or the next to open. A limit
 * waits until its price is met, since it cannot fill at a worse one.
 */
object PaperBook {
    const val DEFAULT_CASH = 1_000_000.0

    /** 0.05%: about the spread on a liquid stock; thin ones cost more. */
    const val SLIPPAGE = 0.0005
    const val MIN_LESSON_TRADES = 5

    /** Price fall (a short's gain) not acted on while events are unread: a 1 for 10 bonus is 1.1. */
    const val UNREAD_GAP = 1.08
    const val MAX_BLIND_SESSIONS = 3
    const val UNREAD_NOTE = "Split data could not be read"
    private const val NOTE_JOIN = " · "
    const val NOT_FILLED_UNREAD = "Not filled: NSE's split and bonus data could not be read"
    const val NOT_FILLED = "Not filled during its session"
    const val NOT_FILLED_CASH = "Not filled: not enough free cash"
    const val TOO_FEW_SHARES = "No whole share left after a split or bonus"
    private const val MAX_SHARE_ASKS = 12
    private const val SHARE_RETRY_MS = 30L * 60 * 1000
    internal const val OPEN_MINUTE = 9 * 60 + 15
    private const val CLOSE_MINUTE = 15 * 60 + 30
    private const val SQUARE_OFF_MINUTE = 15 * 60 + 20

    fun stats(startCash: Double, trades: List<PaperTrade>, prices: Map<String, Double>): PaperStats {
        val closed = trades.filter { !it.open && !it.pending }.sortedBy { it.closedAtMillis }
        val realised = closed.sumOf { it.realised ?: 0.0 }
        val open = trades.filter { it.open && !it.pending }
        // A waiting order holds its cash, or the same rupee could back two of them.
        val reserved = trades.filter { it.pending && it.open }.sumOf { it.cost }
        val openCost = open.sumOf { it.cost }
        val unrealised = open.sumOf { t -> prices[t.symbol]?.let { t.pnlAt(it) } ?: 0.0 }
        val cash = startCash + realised - openCost - reserved
        val curve = closed.runningFold(startCash) { eq, t -> eq + (t.realised ?: 0.0) }
        var peak = startCash
        var dd = 0.0
        for (v in curve) {
            peak = maxOf(peak, v)
            dd = maxOf(dd, (peak - v) / peak * 100)
        }
        val rs = closed.mapNotNull { it.rMultiple }
        return PaperStats(
            startCash = startCash,
            cash = cash,
            openValue = openCost + unrealised,
            equity = cash + reserved + openCost + unrealised,
            realised = realised,
            unrealised = unrealised,
            closed = closed.size,
            winRate = if (closed.isEmpty()) null else closed.count { (it.realised ?: 0.0) > 0 }.toDouble() / closed.size,
            averageR = rs.takeIf { it.isNotEmpty() }?.average(),
            maxDrawdown = dd,
            curve = curve,
            charges = closed.sumOf { it.charges },
        )
    }

    /**
     * Every trade carried forward to the latest quotes: waiting orders filled, trailing stops
     * pulled up, stops and targets closed, intraday positions squared off.
     *
     * [wholeDay] says the quotes are finished sessions, so an order filled at the open also
     * faces that day's range.
     *
     * [shares] holds the splits and bonuses (ex-date, shares per old share) of each stock that
     * could be read, see [sharesDue]. A stock left out counts as unread.
     */
    fun advance(
        trades: List<PaperTrade>, quotes: Map<String, DeskPayload>, nowMillis: Long, wholeDay: Boolean = false,
        shares: Map<String, List<Pair<LocalDate, Double>>> = emptyMap(),
        /** The book's starting cash: no order fills for more than is free. */
        cash: Double = Double.POSITIVE_INFINITY,
        /** Off for a replay of past bars, whose holidays are not all known. */
        dayOrders: Boolean = true,
        /** Stocks with a waiting order whose events have not been asked for yet: not cancelled as unread. */
        unasked: Set<String> = emptySet(),
        /** Stocks known to be in BE. */
        tradeToTrade: Set<String> = emptySet(),
    ): List<PaperTrade> {
        val book = trades.toMutableList()
        for (i in book.indices) {
            val t = book[i]
            val events = shares[t.symbol]
            val free = { stats(cash, book, emptyMap()).cash + t.cost }
            if (!dayOrders || !t.open || !t.pending || t.limit != null) {
                book[i] = step(t, quotes[t.symbol], nowMillis, wholeDay, events, free, tradeToTrade)
                continue
            }
            val session = firstSession(t)
            val unread = events == null && session > asOf(t)
            val next = tradingDayFrom(session + 1)
            val nextBegun = istDay(nowMillis).let { it > next || (it == next && minuteOfDay(nowMillis) >= OPEN_MINUTE) }
            val late = nextBegun || quotes[t.symbol]?.timestampMillis?.let { istDay(it) > session } == true
            val after = if (late) t else step(t, quotes[t.symbol], nowMillis, wholeDay, events, free, tradeToTrade)
            val over = late || istDay(MarketClock.lastCloseMillis(nowMillis)) >= session
            val wait = !late && unread && t.symbol in unasked
            book[i] = if (over && !wait && after.open && after.pending) cancelled(after, if (unread) NOT_FILLED_UNREAD else NOT_FILLED, nowMillis) else after
        }
        return book
    }

    private fun step(
        t: PaperTrade, q: DeskPayload?, nowMillis: Long, wholeDay: Boolean,
        events: List<Pair<LocalDate, Double>>?, free: () -> Double, tradeToTrade: Set<String>,
    ): PaperTrade {
        val ltp = q?.ltp?.takeIf { it > 0 }
        val stamp = q?.timestampMillis ?: nowMillis
        // A quote read on a shut day is the last session's, which may predate the trade.
        if (!t.open || q == null || ltp == null || stamp < t.openedAtMillis || MarketClock.phase(stamp) == MarketPhase.WEEKEND) return t
        val day = istDay(stamp)
        val unread = events == null && day > asOf(t) && minuteOfDay(stamp) >= OPEN_MINUTE
        val seen = if (unread && t.unreadSince == null) t.copy(unreadSince = day) else t
        val now = restate(seen, q, ltp, stamp, events) ?: return seen
        if (!now.open) return now
        if (now.pending) {
            var filled = fill(now, q, ltp, stamp)
            if (filled.pending) return filled
            val available = free()
            if (filled.cost > available + 1e-6) {
                val fits = (available / filled.entry + 1e-9).toInt()
                if (fits < 1) return cancelled(now, NOT_FILLED_CASH, nowMillis)
                filled = filled.copy(quantity = fits)
            }
            // A limit may have filled after the day's low: only a market order is known to be in from the open.
            return if (wholeDay && now.limit == null) carry(filled, q, ltp, stamp, nowMillis, tradeToTrade, fromOpen = true) else filled
        }
        // A missed square-off closes at the previous close, which the source may or may not have restated.
        val factor = t.entry / now.entry
        val reference = q.dayOpen?.takeIf { it > 0 } ?: ltp
        val close = q.previousClose?.let { c -> listOf(c, c / factor).minBy { abs(ln(it / reference)) } }
        return carry(now, q.copy(previousClose = close), ltp, stamp, nowMillis, tradeToTrade)
    }

    /** An order that will not fill: kept, still [PaperTrade.pending], so the reader sees why. */
    private fun cancelled(t: PaperTrade, reason: String, nowMillis: Long) = t.copy(exit = t.entry, closedAtMillis = nowMillis, exitReason = reason)

    /** The session (epoch day) an order can fill in. */
    private fun firstSession(t: PaperTrade): Long {
        val day = istDay(t.openedAtMillis)
        return tradingDayFrom(if (minuteOfDay(t.openedAtMillis) >= CLOSE_MINUTE) day + 1 else day)
    }

    private fun tradingDayFrom(day: Long): Long = generateSequence(day) { it + 1 }.first { MarketClock.isTradingDay(LocalDate.ofEpochDay(it)) }

    /** Stocks whose open trades have reached a new session since their shares were last checked, and that session. */
    fun sharesDue(trades: List<PaperTrade>, quotes: Map<String, DeskPayload>): Map<String, Long> = trades.mapNotNull { t ->
        val stamp = quotes[t.symbol]?.timestampMillis ?: return@mapNotNull null
        val since = asOf(t)
        val due = t.open && istDay(stamp) > since &&
            minuteOfDay(stamp) >= OPEN_MINUTE && MarketClock.phase(stamp) != MarketPhase.WEEKEND
        if (due) t.symbol to since else null
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.min() }

    private fun asOf(t: PaperTrade): Long = t.sharesAsOf ?: t.openedAtMillis.let {
        // An order placed before the open or on a shut day carries the last close's prices.
        val inSession = minuteOfDay(it) >= OPEN_MINUTE && MarketClock.phase(it) != MarketPhase.WEEKEND
        istDay(if (inSession) it else MarketClock.lastCloseMillis(it))
    }

    /** [t] restated for any split or bonus since it was last checked; null when this price must not be acted on. */
    private fun restate(t: PaperTrade, q: DeskPayload, ltp: Double, stamp: Long, events: List<Pair<LocalDate, Double>>?): PaperTrade? {
        val day = istDay(stamp)
        val since = asOf(t)
        val opened = minuteOfDay(stamp) >= OPEN_MINUTE
        // A quote from before the trade was restated may be on the old scale.
        if (t.sharesAsOf != null && (day < since || (day == since && !opened))) return null
        if (day <= since) return t
        if (!opened) return null
        if (events != null) {
            val factor = events.filter { it.first.toEpochDay() in since + 1..day }.fold(1.0) { all, e -> all * e.second }
            val note = t.note.split(NOTE_JOIN).filter { it != UNREAD_NOTE }.joinToString(NOTE_JOIN)
            return rescaled(t, factor, stamp).copy(sharesAsOf = day, unreadSince = null, note = note)
        }
        // Held no longer than a few sessions: then as if there were no events. [sharesAsOf] stays, so a later read still applies them once.
        val blind = ((t.unreadSince ?: day)..day).count { MarketClock.isTradingDay(LocalDate.ofEpochDay(it)) } > MAX_BLIND_SESSIONS
        if (!blind) return if (t.pending || gapped(t, q)) null else t
        return if (UNREAD_NOTE in t.note) t else t.copy(note = listOf(t.note, UNREAD_NOTE).filter { it.isNotBlank() }.joinToString(NOTE_JOIN))
    }

    /** Whether the price has moved from the trade's own prices by as much as a split or bonus would. */
    fun gapped(t: PaperTrade, q: DeskPayload): Boolean {
        val price = q.dayOpen?.takeIf { it > 0 && q.timestampMillis?.let { at -> minuteOfDay(at) >= OPEN_MINUTE } == true }
            ?: q.ltp?.takeIf { it > 0 } ?: return false
        val was = maxOf(q.previousClose ?: 0.0, t.entry, (if (t.long) t.best else t.worst) ?: 0.0)
        return was / price >= UNREAD_GAP
    }

    /**
     * Reads the events of up to [MAX_SHARE_ASKS] stocks: those [waiting] on a market order first,
     * then [gapped] ones, then the longest unasked. Stops at the first that will not answer, and leaves that one for half an hour.
     */
    suspend fun <T : Any> readShares(
        due: Collection<String>, gapped: Set<String>, asked: MutableMap<String, Long>, failed: MutableMap<String, Long>,
        nowMillis: Long, waiting: Set<String> = emptySet(), read: suspend (String) -> T?,
    ): Map<String, T> {
        val out = HashMap<String, T>()
        val order = due.filter { s -> failed[s].let { it == null || nowMillis - it >= SHARE_RETRY_MS } }
            .sortedWith(compareBy({ it !in waiting }, { it !in gapped }, { asked[it] ?: 0L }))
        for (symbol in order.take(MAX_SHARE_ASKS)) {
            asked[symbol] = nowMillis
            val got = read(symbol)
            if (got == null) {
                failed[symbol] = nowMillis
                break
            }
            failed.remove(symbol)
            out[symbol] = got
        }
        return out
    }

    /** Which of [waiting] were neither answered in this pass nor refused lately, after [readShares]. */
    fun unasked(waiting: Set<String>, answered: Set<String>, failed: Map<String, Long>, nowMillis: Long): Set<String> =
        waiting.filterTo(HashSet()) { s -> s !in answered && failed[s].let { it == null || nowMillis - it >= SHARE_RETRY_MS } }

    /** A stop raised by hand answers, like a trailed one, only to prices from after the raise. */
    fun stopMoved(before: PaperTrade, after: PaperTrade, q: DeskPayload?, nowMillis: Long): PaperTrade {
        val stop = after.stop ?: return after
        val raised = before.stop?.let { if (after.long) stop > it else stop < it } != false
        val inSession = minuteOfDay(nowMillis) >= OPEN_MINUTE && MarketClock.phase(nowMillis) != MarketPhase.WEEKEND
        if (!raised || !after.open || after.pending || !inSession) return after
        val today = q?.takeIf { it.timestampMillis?.let { at -> istDay(at) == istDay(nowMillis) && minuteOfDay(at) >= OPEN_MINUTE } == true }
        return after.copy(raisedOn = istDay(nowMillis), raisedPast = if (after.long) today?.dayLow else today?.dayHigh)
    }

    private fun fill(t: PaperTrade, q: DeskPayload, ltp: Double, stamp: Long): PaperTrade {
        // Before the open a quote still carries yesterday's range, which came before the order.
        if (minuteOfDay(stamp) < OPEN_MINUTE) return t
        val sawOpen = istDay(stamp) > istDay(t.openedAtMillis) || minuteOfDay(t.openedAtMillis) < OPEN_MINUTE
        val open = q.dayOpen?.takeIf { sawOpen && it > 0 }
        val price = if (t.limit == null) {
            if (open == null && MarketClock.phase(stamp) != MarketPhase.OPEN) return t
            slipped(open ?: ltp, buying = t.long)
        } else {
            val reach = if (t.long) (if (sawOpen) minOf(ltp, q.dayLow ?: ltp) else ltp) else (if (sawOpen) maxOf(ltp, q.dayHigh ?: ltp) else ltp)
            // Through the limit, not merely at it: others were in the queue first.
            if (if (t.long) reach >= t.limit else reach <= t.limit) return t
            open?.let { if (t.long) minOf(it, t.limit) else maxOf(it, t.limit) } ?: t.limit
        }
        return t.copy(pending = false, entry = price, openedAtMillis = stamp, best = price, worst = price, sharesAsOf = istDay(stamp))
    }

    private fun carry(
        held: PaperTrade, q: DeskPayload, ltp: Double, stamp: Long, nowMillis: Long, tradeToTrade: Set<String>, fromOpen: Boolean = false,
    ): PaperTrade {
        val t = TradeToTrade.delivered(held, tradeToTrade, stamp)
        val locked = TradeToTrade.locked(t, tradeToTrade, stamp)
        val sameDay = istDay(stamp) == istDay(t.openedAtMillis)
        // A trade-to-trade lot is still locked before the next session opens: never square it off then.
        if (t.intraday && !sameDay && !locked) {
            // The app slept through the square-off. The previous close is that day's only in the very next session;
            // later, the price now is booked, dated now.
            val missed = q.previousClose?.takeIf { it > 0 && istDay(stamp) == tradingDayFrom(istDay(t.openedAtMillis) + 1) }
            return t.copy(exit = slipped(missed ?: ltp, buying = !t.long), closedAtMillis = if (missed != null) squareOffAt(t.openedAtMillis) else stamp, exitReason = "Square-off")
        }
        val ranged = fromOpen || (!sameDay && minuteOfDay(stamp) >= OPEN_MINUTE)
        if (ranged && t.sellAfter != null && istDay(stamp) > istDay(t.sellAfter)) {
            return t.copy(exit = slipped(q.dayOpen?.takeIf { it > 0 } ?: ltp, buying = !t.long), closedAtMillis = nowMillis, exitReason = "Strategy sold")
        }
        val low = if (ranged) minOf(ltp, q.dayLow ?: ltp) else ltp
        val high = if (ranged) maxOf(ltp, q.dayHigh ?: ltp) else ltp
        // A stop moved today is not hit by a price from before it moved: only the last price,
        // or a low (high) the day had not yet made then, came after.
        val raised = t.raisedOn == istDay(stamp)
        val against = when {
            !raised -> if (t.long) low else high
            !ranged -> ltp
            t.long -> q.dayLow?.takeIf { t.raisedPast != null && it < t.raisedPast }?.let { minOf(ltp, it) } ?: ltp
            else -> q.dayHigh?.takeIf { t.raisedPast != null && it > t.raisedPast }?.let { maxOf(ltp, it) } ?: ltp
        }
        val stopHit = !locked && t.stop?.let { if (t.long) against <= it else against >= it } == true
        val targetHit = !locked && t.target?.let { if (t.long) high >= it else low <= it } == true
        val best = if (t.long) maxOf(t.best ?: t.entry, high) else minOf(t.best ?: t.entry, low)
        val worst = if (t.long) minOf(t.worst ?: t.entry, low) else maxOf(t.worst ?: t.entry, high)
        val seen = t.copy(best = best, worst = worst)
        return when {
            stopHit -> {
                val level = when {
                    raised -> if (t.long) minOf(t.stop!!, ltp) else maxOf(t.stop!!, ltp)
                    ranged -> stopFill(t, q)
                    else -> ltp
                }
                val price = slipped(level, buying = !t.long)
                seen.copy(exit = price, closedAtMillis = nowMillis, exitReason = if (t.trail != null) "Trailing stop" else "Stop", best = t.best ?: t.entry, worst = price)
            }
            targetHit -> seen.copy(exit = if (ranged) t.target else ltp, closedAtMillis = nowMillis, exitReason = "Target")
            !locked && t.intraday && minuteOfDay(stamp) >= SQUARE_OFF_MINUTE -> seen.copy(exit = slipped(ltp, buying = !t.long), closedAtMillis = nowMillis, exitReason = "Square-off")
            t.trail != null -> {
                val trailed = if (t.long) best - t.trail else best + t.trail
                val stop = t.stop?.let { if (t.long) maxOf(it, trailed) else minOf(it, trailed) } ?: trailed
                // Moved before the open, it is in place for the whole day.
                when {
                    stop == t.stop || minuteOfDay(stamp) < OPEN_MINUTE -> seen.copy(stop = stop)
                    // Raised to where the price already is, or past it: out now.
                    !locked && (if (t.long) ltp <= stop else ltp >= stop) -> slipped(ltp, buying = !t.long).let {
                        seen.copy(stop = stop, exit = it, closedAtMillis = nowMillis, exitReason = "Trailing stop", worst = it)
                    }
                    else -> seen.copy(stop = stop, raisedOn = istDay(stamp), raisedPast = if (t.long) q.dayLow else q.dayHigh)
                }
            }
            else -> seen
        }
    }

    /** A stop's fill on a later day: the stop, or the open when the price gapped past it. */
    private fun stopFill(t: PaperTrade, q: DeskPayload): Double {
        val stop = t.stop!!
        val open = q.dayOpen?.takeIf { it > 0 } ?: return stop
        return if (t.long) minOf(stop, open) else maxOf(stop, open)
    }

    /**
     * [t] after a split or bonus that gave [factor] shares for each one held: more shares at
     * lower prices. Shares are whole, so a fraction is dropped and its cost returns to cash.
     * With no whole share left the trade is closed at its entry.
     */
    fun rescaled(t: PaperTrade, factor: Double, atMillis: Long = t.openedAtMillis): PaperTrade {
        if (factor <= 0 || factor == 1.0) return t
        // The 1e-9 keeps 3 shares at 4 for 3 from flooring to 3.
        val shares = (t.quantity * factor + 1e-9).toInt()
        if (shares < 1) return t.copy(exit = t.entry, closedAtMillis = atMillis, exitReason = TOO_FEW_SHARES)
        return t.copy(
            quantity = shares, entry = t.entry / factor, stop = t.stop?.div(factor), target = t.target?.div(factor),
            limit = t.limit?.div(factor), trail = t.trail?.div(factor), best = t.best?.div(factor), worst = t.worst?.div(factor),
            firstStop = t.firstStop?.div(factor), raisedPast = t.raisedPast?.div(factor),
        )
    }

    /** A market order's price: a little worse than the last trade, always. */
    fun slipped(price: Double, buying: Boolean): Double = price * (if (buying) 1 + SLIPPAGE else 1 - SLIPPAGE)

    /** Closes [shares] of an open trade at the market; the rest stays open as it was. Does nothing to a [TradeToTrade.locked] one. */
    fun close(
        trades: List<PaperTrade>, id: Long, shares: Int, price: Double, nowMillis: Long, tradeToTrade: Set<String> = emptySet(),
    ): List<PaperTrade> {
        val held = trades.firstOrNull { it.id == id && it.open && !it.pending } ?: return trades
        if (TradeToTrade.locked(held, tradeToTrade, nowMillis)) return trades
        val t = TradeToTrade.delivered(held, tradeToTrade, nowMillis)
        val exit = slipped(price, buying = !t.long)
        val done = t.copy(exit = exit, closedAtMillis = nowMillis, exitReason = "Closed")
        if (shares >= t.quantity || shares < 1) return trades.map { if (it.id == id) done else it }
        val sold = done.copy(id = trades.maxOf { it.id } + 1, quantity = shares)
        return trades.map { if (it.id == id) t.copy(quantity = t.quantity - shares) else it } + sold
    }

    /** What the closed trades say about the trader, in plain words; empty until there are enough. */
    fun lessons(trades: List<PaperTrade>): List<String> {
        val closed = trades.filter { !it.open && !it.pending }
        if (closed.size < MIN_LESSON_TRADES) return emptyList()
        return buildList {
            val gross = closed.sumOf { it.gross ?: 0.0 }
            val costs = closed.sumOf { it.charges }
            if (gross > 0 && costs > gross * 0.2) add(String.format(Locale.US, "Charges took %.0f%% of what you made before them. Fewer, bigger moves would keep more.", costs / gross * 100))
            val winners = closed.filter { (it.realised ?: 0.0) > 0 }
            val gave = winners.mapNotNull { t -> t.bestR?.let { best -> t.rMultiple?.let { best to it } } }
            if (gave.size >= 3 && gave.map { it.first }.average() - gave.map { it.second }.average() >= 0.5) {
                add(String.format(Locale.US, "Winners reached %+.1fR on average and you kept %+.1fR. A trailing stop may hold on to more.", gave.map { it.first }.average(), gave.map { it.second }.average()))
            }
            val turned = closed.filter { (it.realised ?: 0.0) <= 0 && (it.bestR ?: 0.0) >= 1.0 }
            if (turned.size >= 2) add("${turned.size} losing trades were up 1R or more first. Consider moving the stop to your entry once a trade gets there.")
            val early = closed.count { it.exitReason == "Closed" && (it.rMultiple ?: 0.0) in 0.0..0.5 }
            if (early * 3 >= closed.size) add("$early of ${closed.size} trades were closed by hand for half an R or less. Small wins have to be very frequent to pay for full losses.")
            val noStop = closed.count { it.stop == null }
            if (noStop * 3 >= closed.size) add("$noStop of ${closed.size} trades had no stop, so nothing capped the loss.")
        }
    }

    /** Closed trades as journal entries, so the journal's report reads them. Exits are net of charges. */
    fun asJournal(trades: List<PaperTrade>): List<JournalEntry> = trades.filter { !it.open }.mapNotNull { t ->
        val net = (t.realised ?: return@mapNotNull null) / t.quantity
        JournalEntry(
            id = t.id, symbol = t.symbol, setup = t.setup, long = t.long, entry = t.entry, stop = t.firstStop ?: return@mapNotNull null,
            quantity = t.quantity, openedAtMillis = t.openedAtMillis, exit = if (t.long) t.entry + net else t.entry - net, closedAtMillis = t.closedAtMillis, mistakes = t.mistakes,
        )
    }

    /** Shares that risk [riskRupees] between entry and stop, capped by [cash]. */
    fun sizeFor(entry: Double, stop: Double?, riskRupees: Double, cash: Double): Int {
        if (entry <= 0) return 0
        val byCash = (cash / entry).toInt()
        val perShare = stop?.let { abs(entry - it) }?.takeIf { it > 0 } ?: return byCash.coerceAtLeast(0)
        return minOf((riskRupees / perShare).toInt(), byCash).coerceAtLeast(0)
    }

    fun encode(startCash: Double, trades: List<PaperTrade>): String = buildString {
        append("cash=").append(startCash).append('\n')
        for (t in trades) {
            append(
                listOf(
                    t.id, t.symbol, if (t.long) "L" else "S", t.quantity, t.entry, t.stop ?: "", t.target ?: "", t.openedAtMillis,
                    t.setup.replace('|', '/').replace('\n', ' '), t.exit ?: "", t.closedAtMillis ?: "", t.exitReason.orEmpty(),
                    if (t.pending) 1 else 0, t.limit ?: "", t.trail ?: "", if (t.intraday) 1 else 0, t.best ?: "", t.worst ?: "",
                    t.note.replace('|', '/').replace('\n', ' '), t.firstStop ?: "", Mistake.encode(t.mistakes), t.sellAfter ?: "",
                    t.sharesAsOf ?: "", t.raisedOn ?: "", t.raisedPast ?: "", t.unreadSince ?: "",
                ).joinToString("|"),
            ).append('\n')
        }
    }

    fun decode(raw: String?): Pair<Double, List<PaperTrade>> {
        var cash = DEFAULT_CASH
        val trades = ArrayList<PaperTrade>()
        for (line in raw.orEmpty().lineSequence()) {
            if (line.startsWith("cash=")) {
                cash = line.removePrefix("cash=").toDoubleOrNull() ?: cash
                continue
            }
            val p = line.split('|')
            if (p.size < 12) continue
            trades += PaperTrade(
                id = p[0].toLongOrNull() ?: continue,
                symbol = SymbolRenames.current(p[1].ifBlank { continue }),
                long = p[2] == "L",
                quantity = p[3].toIntOrNull() ?: continue,
                entry = p[4].toDoubleOrNull() ?: continue,
                stop = p[5].toDoubleOrNull(),
                target = p[6].toDoubleOrNull(),
                openedAtMillis = p[7].toLongOrNull() ?: 0L,
                setup = p[8],
                exit = p[9].toDoubleOrNull(),
                closedAtMillis = p[10].toLongOrNull(),
                exitReason = p[11].ifBlank { null },
                // Written since limit orders arrived; an older line ends above.
                pending = p.getOrNull(12) == "1",
                limit = p.getOrNull(13)?.toDoubleOrNull(),
                trail = p.getOrNull(14)?.toDoubleOrNull(),
                intraday = p.getOrNull(15) == "1",
                best = p.getOrNull(16)?.toDoubleOrNull(),
                worst = p.getOrNull(17)?.toDoubleOrNull(),
                note = p.getOrNull(18).orEmpty(),
                firstStop = if (p.size > 19) p[19].toDoubleOrNull() else p[5].toDoubleOrNull(),
                mistakes = Mistake.decode(p.getOrNull(20)),
                sellAfter = p.getOrNull(21)?.toLongOrNull(),
                sharesAsOf = p.getOrNull(22)?.toLongOrNull(),
                raisedOn = p.getOrNull(23)?.toLongOrNull(),
                raisedPast = p.getOrNull(24)?.toDoubleOrNull(),
                unreadSince = p.getOrNull(25)?.toLongOrNull(),
            )
        }
        return cash to trades
    }

    /** Big amounts the Indian way, short enough for a stat tile: ₹10.00 L, ₹1.25 Cr. */
    fun compact(v: Double): String {
        val a = abs(v)
        val sign = if (v < 0) "−" else ""
        return when {
            a >= 1e7 -> sign + String.format(Locale.US, "₹%.2f Cr", a / 1e7)
            a >= 1e5 -> sign + String.format(Locale.US, "₹%.2f L", a / 1e5)
            else -> rupees(v)
        }
    }

    fun rupees(v: Double): String = (if (v < 0) "−₹" else "₹") + String.format(Locale.US, "%,.0f", abs(v))

    private val IST: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")
    internal fun istDay(millis: Long): Long = (millis + IST.getOffset(millis)) / 86_400_000L
    internal fun minuteOfDay(millis: Long): Int = ((millis + IST.getOffset(millis)) % 86_400_000L / 60_000L).toInt()

    /** 3:20 in the afternoon of the day [millis] falls on. */
    private fun squareOffAt(millis: Long): Long = istDay(millis) * 86_400_000L - IST.getOffset(millis) + SQUARE_OFF_MINUTE * 60_000L
}
