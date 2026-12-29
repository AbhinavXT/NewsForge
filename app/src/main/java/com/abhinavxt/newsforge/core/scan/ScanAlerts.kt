package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.sync.TickBudget
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.time.Instant
import java.time.LocalDate

/** The kind of list an alert watches. */
enum class AlertList { FOLLOWED, INDEX, ALL }

/** When a scan can be checked for new stocks. */
enum class AlertTiming { LIVE, AFTER_CLOSE, DAILY_FILE }

/**
 * Why an alert could not be checked on this phone: too long for a session's short pass, too long also after
 * the close, or too little memory.
 */
enum class AlertTrouble { SESSION, SLOW, MEMORY }

/**
 * What one alert remembers: [out], the stocks checked and not matching at a finished session, each with
 * the last session that was seen, as of [session]. [inside], for a scan with "top" alone, are those within
 * the cut and when each was last seen there.
 */
data class AlertState(
    val fingerprint: String, val session: LocalDate, val out: Map<String, LocalDate>, val inside: Map<String, LocalDate> = emptyMap(),
) {

    fun encode(): String = buildString {
        appendLine(HEADER)
        appendLine(fingerprint)
        appendLine(session.toEpochDay())
        appendLine("${out.size} ${inside.size}")
        (out.entries + inside.entries).forEach { (symbol, day) -> appendLine("$symbol=${day.toEpochDay()}") }
    }

    companion object {
        private const val HEADER = "scanalert 1"

        /** Null for anything that does not read in full, which counts as no state. */
        fun decode(text: String?): AlertState? = runCatching {
            // A file cut short can end on a shorter number that still reads.
            require(text!!.endsWith("\n"))
            val lines = text.removeSuffix("\n").split('\n')
            val (out, inside) = lines[3].split(' ').map { it.toInt() }
            require(lines[0] == HEADER && lines.size == 4 + out + inside)
            val seen = lines.drop(4).map { line ->
                val at = line.lastIndexOf('=')
                require(at > 0)
                line.substring(0, at) to LocalDate.ofEpochDay(line.substring(at + 1).toLong())
            }
            AlertState(lines[1], LocalDate.ofEpochDay(lines[2].toLong()), SymbolRenames.current(seen.take(out).toMap()), SymbolRenames.current(seen.drop(out).toMap()))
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
    /** What an alert says when [rule] asks for results dates and [feed], which brings them, is off; null otherwise. */
    fun feedOffNote(rule: ScanRule, feed: String, enabled: Boolean): String? =
        "The feed \"$feed\" is off, so no new results dates are read and this alert can stay silent."
            .takeIf { !enabled && rule.formula?.facts.orEmpty().any { it in Formula.DATE_FACTS } }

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
     *
     * A stock of [inside], from [places], that is not known now keeps its place in the cut: those that
     * would be within it only without that stock are not known either.
     */
    fun answers(
        rule: ScanRule,
        symbols: Set<String>,
        bars: Map<String, List<Candle>>,
        session: LocalDate,
        facts: Map<String, Map<Formula.Fact, Double>> = emptyMap(),
        gaps: Map<String, EventGaps> = emptyMap(),
        inside: Set<String> = emptySet(),
        /** As [ScanEngine.answer] has it: the results calendar is here, so a stock without a date has none. */
        undatedOut: Boolean = false,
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
            said[symbol] = ScanEngine.answer(rule, own, session, known, moved, undatedOut)
            if (said[symbol] == true) hits += ScanEngine.run(symbol, own, listOf(rule), facts = known, gaps = moved)
        }
        val out = LinkedHashMap<String, Boolean?>()
        val ranked = ScanEngine.ranked(hits).map { it.symbol }
        val taken = symbols.count { it in inside && said[it] == null }
        val sure = rule.formula?.top?.let { ranked.take((it - taken).coerceAtLeast(0)) } ?: ranked
        sure.forEach { out[it] = true }
        val doubtful = ranked.drop(sure.size).toSet()
        for (symbol in symbols) if (symbol !in out) out[symbol] = if (symbol in doubtful) null else if (said[symbol] == true) false else said[symbol]
        return out
    }

    /**
     * Who held a place in the "top" at the last finished check, as [answers] takes it. One not seen for
     * [PLACE_DAYS] has lost it, or a suspended stock would keep a short list closed for good.
     */
    fun places(state: AlertState?, session: LocalDate): Set<String> =
        state?.inside.orEmpty().filterValues { it >= session.minusDays(PLACE_DAYS) }.keys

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
        val matched = if (rule.formula?.top == null) emptyMap() else answers.filterValues { it == true }.keys.associateWith { session }
        if (state == null || needsBaseline(state, rule)) {
            return AlertStep(if (finished) AlertState(fingerprint(rule), session, failed, matched) else state)
        }
        if (session < state.session || !finished && session == state.session) return AlertStep(state)
        fun key(symbol: String) = Intraday.scanAlertKey(session, symbol, rule.id)
        val ring = answers.keys.filter { answers[it] == true && it in state.out && key(it) !in rung && !muted(it) }
        val before = generateSequence(session.minusDays(1)) { it.minusDays(1) }.first(MarketClock::isTradingDay)
        val since = ring.minOfOrNull { state.out.getValue(it) }?.takeIf { it < before }
        // A stock that left the list is forgotten; one not known this time stays as it was.
        val next = if (!finished) state else state.copy(
            session = session,
            out = state.out.filterKeys { it in answers && answers[it] != true } + failed,
            inside = state.inside.filterKeys { it in answers && answers[it] == null } + matched,
        )
        return AlertStep(next, ring, ring.map(::key), since)
    }

    /** When [rule] can be checked on [list]; null when it cannot alert there. */
    fun timing(rule: ScanRule, list: AlertList): AlertTiming? = when {
        rule.isEmpty || rule.unreadable != null -> null
        rule.needsAccounts && list != AlertList.FOLLOWED -> null
        list == AlertList.ALL || rule.formula?.uses(Formula.Series.DELIVERY) == true -> AlertTiming.DAILY_FILE
        rule.needsAccounts || usesDates(rule) || rule.steps.any { it in SETTLE_AT_CLOSE } || rule.formula?.let(::needsWholeDay) == true -> AlertTiming.AFTER_CLOSE
        else -> AlertTiming.LIVE
    }

    /** Whether a results date decides what [rule] matches; it moves by the day, so the session adds nothing. */
    fun usesDates(rule: ScanRule): Boolean = rule.formula?.let { if (it.top == null) it.conditionOperands else it.operands }.orEmpty()
        .any { it is Formula.Operand.Known && it.fact in Formula.DATE_FACTS }

    /** [timing] in a sentence for the reader. */
    fun timingNote(rule: ScanRule, list: AlertList): String = when (timing(rule, list)) {
        AlertTiming.LIVE -> "Checked during the session, so it can ring before the close, and again on the closing prices in the evening."
        AlertTiming.AFTER_CLOSE -> "Checked once a session, on NSE's closing prices, in the evening or by the next morning."
        AlertTiming.DAILY_FILE -> "Checked when NSE's file for the day arrives, in the evening or later."
        null -> if (rule.isEmpty || rule.unreadable != null) ScanResults.UNREADABLE else "Scans on company figures can alert for followed stocks only."
    }

    /** What keeps an alert on [list], "Nifty 500", from being checked, for the reader. */
    fun troubleNote(trouble: AlertTrouble, list: String): String = when (trouble) {
        AlertTrouble.SESSION -> "This phone takes too long to check it while the market is open, so it is checked after the close only."
        AlertTrouble.SLOW -> "This phone could not finish checking this scan on $list in ${TickBudget.CLOSED_SCAN_ALERTS_MS / 60_000} minutes, so it may never ring. Choose a shorter list."
        AlertTrouble.MEMORY -> "This phone has too little free memory to check this scan on $list, so it may never ring. Choose a shorter list."
    }

    /**
     * Those of [quotes] that describe today's session: stamped by the exchange today, after the open, and
     * not left behind by a feed that stopped. They can stand as today's bar so far.
     */
    fun today(quotes: Map<String, DeskPayload>, nowMillis: Long): Map<String, DeskPayload> {
        val day = Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE).toLocalDate()
        if (!MarketClock.isTradingDay(day)) return emptyMap()
        val open = day.atTime(MarketClock.OPEN_TIME).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        val from = maxOf(open, minOf(nowMillis, MarketClock.closeMillis(day)) - STALE_MS)
        val to = day.plusDays(1).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()
        return quotes.filterValues { q ->
            // Without a volume a volume condition would answer "no", which later reads as newly entered.
            q.timeKnown && q.timestampMillis?.let { it >= from && it < to } == true &&
                q.volume != null && (q.ltp ?: 0.0) > 0 && (q.dayOpen ?: 0.0) > 0
        }
    }

    /**
     * Title and text of the notification. It takes the place of the day's earlier one, so [earlier], the
     * names that one told of, newest first, are said again. [day] is "today", or the session's date.
     * Android keeps 1,024 characters, so at most [MAX_NAMES] stocks are named: the Desk log has them all.
     */
    fun notice(
        scan: String, list: String, ring: List<String>, since: LocalDate?, live: Boolean,
        earlier: List<String> = emptyList(), day: String = "today",
    ): Pair<String, String> {
        val count = "${ring.size} new" + if (earlier.isEmpty()) "" else ", ${ring.size + earlier.size} $day,"
        val title = "$scan: $count in $list" + since?.let { " since ${ScanResults.date(MarketClock.closeMillis(it))}" }.orEmpty()
        var text = (if (live) "So far today; it can drop out before the close. " else "") + named(ring, MAX_NAMES)
        if (earlier.isNotEmpty()) text += ". Earlier $day: ${named(earlier, (MAX_NAMES - ring.size).coerceAtLeast(0))}"
        return title to text
    }

    private fun named(symbols: List<String>, room: Int): String {
        val more = symbols.size - room
        return if (more <= 0) symbols.joinToString(", ") else if (room == 0) "$more more" else "${symbols.take(room).joinToString(", ")} and $more more"
    }

    private const val MAX_NAMES = 20
    private const val PLACE_DAYS = 7L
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
        is Formula.Node.Member -> false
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
