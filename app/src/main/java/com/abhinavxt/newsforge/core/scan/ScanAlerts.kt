package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.time.Instant
import java.time.LocalDate

/** The kind of list an alert watches. */
enum class AlertList { FOLLOWED, INDEX, ALL }

/** When a scan can be checked for new stocks. */
enum class AlertTiming { LIVE, AFTER_CLOSE, DAILY_FILE }

/**
 * What one alert remembers: [out], the stocks checked and not matching at a finished session, each with
 * the last session that was seen, as of [session].
 */
data class AlertState(val fingerprint: String, val session: LocalDate, val out: Map<String, LocalDate>) {

    fun encode(): String = buildString {
        appendLine(HEADER)
        appendLine(fingerprint)
        appendLine(session.toEpochDay())
        appendLine(out.size)
        out.forEach { (symbol, day) -> appendLine("$symbol=${day.toEpochDay()}") }
    }

    companion object {
        private const val HEADER = "scanalert 1"

        /** Null for anything that does not read in full, which counts as no state. */
        fun decode(text: String?): AlertState? = runCatching {
            // A file cut short can end on a shorter number that still reads.
            require(text!!.endsWith("\n"))
            val lines = text.removeSuffix("\n").split('\n')
            require(lines[0] == HEADER && lines.size == 4 + lines[3].toInt())
            val out = lines.drop(4).associate { line ->
                val at = line.lastIndexOf('=')
                require(at > 0)
                line.substring(0, at) to LocalDate.ofEpochDay(line.substring(at + 1).toLong())
            }
            AlertState(lines[1], LocalDate.ofEpochDay(lines[2].toLong()), out)
        }.getOrNull()
    }
}

/**
 * What one check comes to. [ring] are the stocks to tell of, [keys] their notes for the notified table,
 * [since] the session they were last seen not matching when that is older than the one before, and
 * [state] what to save, once [ring] has been posted and [keys] marked.
 */
data class AlertStep(
    val state: AlertState?,
    val ring: List<String> = emptyList(),
    val keys: List<String> = emptyList(),
    val since: LocalDate? = null,
)

/** The quotes that can stand as today's bar, and whether they are its final one. */
class TodayRows(val quotes: Map<String, DeskPayload>, val finished: Boolean)

/**
 * The rules of a scan alert: it rings when a stock matches now and was checked and did not match at the
 * last finished session.
 *
 * Only a finished check moves that baseline. A live one reads it and leaves it as it is, so a stock that
 * matched only at 11:00 does not become "matched at the last session": if the close has it out, it can
 * ring again another day, and the rung keys keep it quiet for the rest of this one. So every alert, live
 * ones too, needs a finished check once a session; one that was missed shows as "since" an older day.
 */
object ScanAlerts {

    /** Changes with what the scan matches, not with its name. "sort by" counts only where "top" cuts by it. */
    fun fingerprint(rule: ScanRule): String {
        val typed = rule.formula?.let { Formula.format(if (it.top == null) Formula.Query(it.root) else it) }
        return "${rule.steps.map { it.name }.sorted().joinToString(",")}|${rule.unreadable ?: typed.orEmpty()}".replace('\n', ' ')
    }

    /** A first run or an edited scan: check the last finished session before any live one. */
    fun needsBaseline(state: AlertState?, rule: ScanRule): Boolean = state?.fingerprint != fingerprint(rule)

    /**
     * [ScanEngine.answer] for every stock of the list, null for one without bars. "top" is applied here,
     * so a match below the cut answers false. Those that match come first, in the scan's order.
     */
    fun answers(
        rule: ScanRule,
        symbols: Set<String>,
        bars: Map<String, List<Candle>>,
        session: LocalDate,
        facts: Map<String, Map<Formula.Fact, Double>> = emptyMap(),
        gaps: Map<String, EventGaps> = emptyMap(),
        /** Called between stocks, so that a long run can be stopped. */
        checkpoint: () -> Unit = {},
    ): Map<String, Boolean?> {
        val said = HashMap<String, Boolean?>()
        val hits = ArrayList<ScanHit>()
        // One stock's bars at a time: [bars] may make them as they are asked for.
        for ((symbol, own) in bars) {
            if (symbol !in symbols) continue
            checkpoint()
            val known = facts[symbol].orEmpty()
            val moved = gaps[symbol] ?: EventGaps.NONE
            said[symbol] = ScanEngine.answer(rule, own, session, known, moved)
            if (said[symbol] == true) hits += ScanEngine.run(symbol, own, listOf(rule), facts = known, gaps = moved)
        }
        val out = LinkedHashMap<String, Boolean?>()
        ScanEngine.ranked(hits).forEach { out[it.symbol] = true }
        for (symbol in symbols) if (symbol !in out) out[symbol] = if (said[symbol] == true) false else said[symbol]
        return out
    }

    /**
     * One check. [answers] holds every stock of the list, from [answers]; [session] is the one they are for
     * and [finished] whether its bars are final. [rung] are the notified table's keys.
     */
    fun step(
        rule: ScanRule,
        state: AlertState?,
        answers: Map<String, Boolean?>,
        session: LocalDate,
        finished: Boolean,
        rung: Set<String>,
        muted: (String) -> Boolean = { false },
    ): AlertStep {
        // Nothing could be judged, or the list did not load: nothing to learn.
        if (answers.values.all { it == null }) return AlertStep(state)
        val failed = answers.filterValues { it == false }.keys.associateWith { session }
        if (state == null || needsBaseline(state, rule)) {
            return AlertStep(if (finished) AlertState(fingerprint(rule), session, failed) else state)
        }
        if (session < state.session || !finished && session == state.session) return AlertStep(state)
        fun key(symbol: String) = Intraday.scanAlertKey(session, symbol, rule.id)
        val ring = answers.keys.filter { answers[it] == true && it in state.out && key(it) !in rung && !muted(it) }
        val before = generateSequence(session.minusDays(1)) { it.minusDays(1) }.first(MarketClock::isTradingDay)
        val since = ring.minOfOrNull { state.out.getValue(it) }?.takeIf { it < before }
        // A stock that left the list is forgotten; one not known this time stays as it was.
        val next = if (!finished) state else state.copy(session = session, out = state.out.filterKeys { it in answers && answers[it] != true } + failed)
        return AlertStep(next, ring, ring.map(::key), since)
    }

    /** When [rule] can be checked on [list]; null when it cannot alert there. */
    fun timing(rule: ScanRule, list: AlertList): AlertTiming? = when {
        rule.isEmpty || rule.unreadable != null -> null
        rule.needsAccounts && list != AlertList.FOLLOWED -> null
        list == AlertList.ALL || rule.formula?.uses(Formula.Series.DELIVERY) == true -> AlertTiming.DAILY_FILE
        rule.needsAccounts || rule.steps.any { it in SETTLE_AT_CLOSE } || rule.formula?.let(::needsWholeDay) == true -> AlertTiming.AFTER_CLOSE
        else -> AlertTiming.LIVE
    }

    /** [timing] in a sentence for the reader. */
    fun timingNote(rule: ScanRule, list: AlertList): String = when (timing(rule, list)) {
        AlertTiming.LIVE -> "Checked during the session, so it can ring before the close."
        AlertTiming.AFTER_CLOSE -> "Checked once a session, after the close."
        AlertTiming.DAILY_FILE -> "Checked when NSE's file for the day arrives, in the evening or later."
        null -> if (rule.isEmpty || rule.unreadable != null) ScanResults.UNREADABLE else "Scans on company figures can alert for followed stocks only."
    }

    /**
     * Those of [quotes] that describe today's session: stamped by the exchange today, after the open, and
     * not left behind by a feed that stopped. [fetchedAtMillis] is when the exchange was last read: only a
     * reading after the close has settled gives final bars.
     */
    fun today(quotes: Map<String, DeskPayload>, fetchedAtMillis: Long, nowMillis: Long): TodayRows {
        val day = Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE).toLocalDate()
        if (!MarketClock.isTradingDay(day)) return TodayRows(emptyMap(), false)
        val open = day.atTime(MarketClock.OPEN_TIME).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        val close = MarketClock.closeMillis(day)
        val finished = fetchedAtMillis >= close + MarketClock.SETTLE_MS
        val from = if (finished) close else maxOf(open, minOf(nowMillis, close) - STALE_MS)
        val to = day.plusDays(1).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()
        return TodayRows(
            quotes.filterValues { q ->
                // Without a volume a volume condition would answer "no", which later reads as newly entered.
                q.timeKnown && q.timestampMillis?.let { it >= from && it < to } == true &&
                    q.volume != null && (q.ltp ?: 0.0) > 0 && (q.dayOpen ?: 0.0) > 0
            },
            finished,
        )
    }

    /**
     * Title and text of the notification. It takes the place of the day's earlier one, so [earlier], the
     * names that one told of, newest first, are said again. [day] is "today", or the session's date.
     */
    fun notice(
        scan: String, list: String, ring: List<String>, since: LocalDate?, live: Boolean,
        earlier: List<String> = emptyList(), day: String = "today",
    ): Pair<String, String> {
        val count = "${ring.size} new" + if (earlier.isEmpty()) "" else ", ${ring.size + earlier.size} $day,"
        val title = "$scan: $count in $list" + since?.let { " since ${ScanResults.date(MarketClock.closeMillis(it))}" }.orEmpty()
        var text = ring.joinToString(", ")
        if (live) text += ". So far today; it can drop out before the close."
        if (earlier.isNotEmpty()) text += (if (live) " " else ". ") + "Earlier $day: ${earlier.joinToString(", ")}"
        return title to text
    }

    private const val STALE_MS = 15L * 60 * 1000

    /** Chart shapes that the rest of the day can undo. */
    private val SETTLE_AT_CLOSE = setOf(Scan.NR4, Scan.NR7, Scan.INSIDE_BAR, Scan.CONSOLIDATING, Scan.NEAR_BREAKOUT, Scan.SQUEEZE, Scan.VCP)

    /** Values that today's volume only pushes up as the session goes on, or in MFI's case is allowed to. */
    private val WITH_VOLUME = setOf(Formula.Series.VOLUME, Formula.Series.VOL_RATIO, Formula.Series.TURNOVER, Formula.Series.MFI)

    private fun needsWholeDay(query: Formula.Query): Boolean =
        query.conditionOperands.any { it is Formula.Operand.Of && it.series == Formula.Series.RANGE_PCT } || needsWholeDay(query.root, false)

    private fun needsWholeDay(node: Formula.Node, negated: Boolean): Boolean = when (node) {
        is Formula.Node.Test -> needsWholeDay(node.condition, negated)
        is Formula.Node.All -> node.parts.any { needsWholeDay(it, negated) }
        is Formula.Node.Either -> node.parts.any { needsWholeDay(it, negated) }
        is Formula.Node.Not -> needsWholeDay(node.part, !negated)
        is Formula.Node.Within -> needsWholeDay(node.part, negated)
    }

    /** Volume, turnover and MFI are live only where more of the day's trading can only help the condition. */
    private fun needsWholeDay(condition: Formula.Condition, negated: Boolean): Boolean {
        val left = weight(condition.left)
        val right = weight(condition.right)
        if (left == 0.0 && right == 0.0) return false
        if (left == null || right == null) return true
        val above = condition.op == Formula.Op.GT || condition.op == Formula.Op.GE || condition.op == Formula.Op.CROSS_ABOVE
        return if (above != negated) left <= right else right <= left
    }

    /**
     * How fast a value moves with today's trading: 1 for the bar's own, 1/n in an n-day mean, carried
     * through +, - and a fixed multiple; null when it cannot be told.
     */
    private fun weight(o: Formula.Operand): Double? = when (o) {
        is Formula.Operand.Of -> if (o.series !in WITH_VOLUME || o.back != 0 || o.frame != Timeframe.DAY) 0.0 else o.factor
        is Formula.Operand.Average -> weight(o.value)?.let { it / o.bars }
        is Formula.Operand.Maths -> {
            val left = weight(o.left)
            val right = weight(o.right)
            val times = (o.right as? Formula.Operand.Const)?.value
            val by = (o.left as? Formula.Operand.Const)?.value
            when {
                left == 0.0 && right == 0.0 -> 0.0
                left == null || right == null -> null
                o.op == '+' -> left + right
                o.op == '-' -> left - right
                o.op == '*' && times != null -> left * times
                o.op == '*' && by != null -> right * by
                o.op == '/' && times != null && times != 0.0 -> left / times
                else -> null
            }
        }
        // A count's direction is not followed.
        is Formula.Operand.Count ->
            if (Formula.Query(o.node).conditionOperands.any { weight(it) != 0.0 }) null else 0.0
        is Formula.Operand.Const, is Formula.Operand.Known, is Formula.Operand.Line -> 0.0
    }
}
