package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.auto.AutoPage
import com.abhinavxt.newsforge.core.auto.AutoPageState
import com.abhinavxt.newsforge.core.kite.KitePosition
import com.abhinavxt.newsforge.core.kite.KiteSip
import com.abhinavxt.newsforge.core.plan.Journal
import com.abhinavxt.newsforge.core.plan.JournalAnalytics
import com.abhinavxt.newsforge.core.plan.JournalEntry
import com.abhinavxt.newsforge.core.plan.LossLimit
import com.abhinavxt.newsforge.core.plan.OpenRisk
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.plan.PlanInputs
import com.abhinavxt.newsforge.core.plan.PreTrade
import com.abhinavxt.newsforge.core.plan.StopBasis
import com.abhinavxt.newsforge.core.plan.TradePlan
import com.abhinavxt.newsforge.core.plan.TradePlans
import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.research.HoldingView
import com.abhinavxt.newsforge.core.research.Holdings
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** A price and where it came from, so an answer can say how old it is. */
data class Mark(val last: Double, val source: String, val atMillis: Long?)

data class SizeAsk(val word: String?, val entry: Double?, val stop: Double?, val risk: Double?)

data class LogAsk(val long: Boolean, val word: String, val price: Double, val stop: Double?, val quantity: Int?, val tag: String, val target: Double?)

data class PaperNew(
    val long: Boolean, val word: String?, val quantity: Int?, val stop: Double?, val target: Double?,
    val limit: Double?, val trail: Double?, val intraday: Boolean,
)

/** Holdings as shown by `portfolio`; [changePercent] is null without a price from this session. */
data class Held(
    val symbol: String, val quantity: Double, val average: Double?, val last: Double?, val changePercent: Double?,
    /** When [last] is a stored close rather than a current price. */
    val closedAt: Long? = null,
)

/** What the trade commands read from the typed line, check before writing, and say. */
object TradeAnswers {
    const val NOT_LOGGED = "Nothing was logged."
    const val NOT_CHANGED = "Nothing was changed."

    /** Further than this from the market, a typed entry or exit is taken for a slip. */
    private const val SLIP = 0.2
    private const val ID_DIGITS = 5
    private const val LINES = 8

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH)

    fun day(millis: Long): String = DAY.format(Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE))
    fun time(millis: Long): String = TIME.format(Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE))

    private fun price(v: Double) = PriceAlerts.rupees(v)
    private fun money(v: Double) = PaperBook.rupees(v)
    private fun signed(v: Double) = (if (v > 0) "+" else "") + money(v)
    private fun r(v: Double) = String.format(Locale.US, "%+.1fR", v)
    private fun percent(v: Double) = String.format(Locale.US, "%+.2f%%", v)

    private fun stamped(mark: Mark): String {
        val at = mark.atMillis?.let { " " + if (mark.source == "last close") day(it) else time(it) }.orEmpty()
        return "${price(mark.last)} (${mark.source}$at)"
    }

    private fun capped(lines: List<String>, max: Int = LINES) =
        if (lines.size <= max) lines else lines.take(max) + "and ${lines.size - max} more"

    // ---- Reading the line ----

    private fun read(args: List<String>, vararg keys: String): DeskOptions {
        val options = DeskCommands.options(args)
        val odd = options.named.keys.firstOrNull { it !in keys }
        if (odd != null) {
            if (odd == "reason") throw DeskProblem("The journal keeps no reason; add a note on the Journal screen.")
            val takes = if (keys.isEmpty()) "nothing with =" else keys.joinToString { "$it=" }
            throw DeskProblem("This does not take $odd=. It takes $takes.")
        }
        return options
    }

    private fun DeskOptions.positive(key: String): Double? =
        number(key)?.also { if (!(it > 0)) throw DeskProblem("$key has to be above 0.") }

    private fun DeskOptions.shares(): Int? {
        val n = positive("qty") ?: return null
        if (n != Math.floor(n) || n > Int.MAX_VALUE) throw DeskProblem("qty has to be a whole number of shares.")
        return n.toInt()
    }

    private fun typed(name: String, word: String): Double = DeskOptions(emptyList(), mapOf(name to word)).positive(name)!!

    private fun stray(words: List<String>, expected: Int, usage: String) {
        if (words.size > expected) throw DeskProblem("Not understood: ${words.drop(expected).joinToString(" ")}. $usage")
    }

    fun size(args: List<String>, usage: String): SizeAsk {
        val o = read(args, "entry", "sl", "risk")
        stray(o.words, 3, usage)
        return SizeAsk(
            o.words.getOrNull(0),
            o.positive("entry") ?: o.words.getOrNull(1)?.let { typed("entry", it) },
            o.positive("sl") ?: o.words.getOrNull(2)?.let { typed("sl", it) },
            o.positive("risk"),
        )
    }

    fun log(args: List<String>, usage: String): LogAsk {
        val o = read(args, "sl", "qty", "tag", "target")
        stray(o.words, 3, usage)
        val side = o.words.getOrNull(0)?.lowercase(Locale.ROOT)
        if (o.words.size < 3 || (side != "buy" && side != "sell")) throw DeskProblem(usage)
        val long = side == "buy"
        val price = typed("price", o.words[2])
        val stop = o.positive("sl")
        val target = o.positive("target")
        val name = if (long) "buy" else "sell"
        if (stop != null && !(if (long) stop < price else stop > price)) {
            throw DeskProblem("A $name's stop must be ${if (long) "below" else "above"} ${price(price)}.")
        }
        if (target != null && !(if (long) target > price else target < price)) {
            throw DeskProblem("A $name's target must be ${if (long) "above" else "below"} ${price(price)}.")
        }
        val quantity = o.shares()
        if (stop == null && quantity == null) throw DeskProblem("Without sl= say how many shares with qty=.")
        return LogAsk(long, o.words[1], price, stop, quantity, o.named["tag"].orEmpty(), target)
    }

    /** `close SYM|ID PRICE`. */
    fun close(args: List<String>, usage: String): Pair<String, Double> {
        val o = read(args)
        stray(o.words, 2, usage)
        if (o.words.size < 2) throw DeskProblem(usage)
        return o.words[0] to typed("price", o.words[1])
    }

    /** `paper buy|sell SYM …`, without the first word. */
    fun paperNew(long: Boolean, args: List<String>, usage: String): PaperNew {
        val o = read(args, "qty", "sl", "target", "limit", "trail")
        val intraday = o.words.any { it.equals("intraday", ignoreCase = true) }
        val words = o.words.filterNot { it.equals("intraday", ignoreCase = true) }
        stray(words, 1, usage)
        val quantity = o.shares()
        val stop = o.positive("sl")
        if (stop == null && quantity == null) throw DeskProblem("Without sl= say how many shares with qty=.")
        return PaperNew(long, words.firstOrNull(), quantity, stop, o.positive("target"), o.positive("limit"), o.positive("trail"), intraday)
    }

    /** `paper close SYM|ID [qty=]`, without the first word. */
    fun paperClose(args: List<String>, usage: String): Pair<String, Int?> {
        val o = read(args, "qty")
        stray(o.words, 1, usage)
        return (o.words.firstOrNull() ?: throw DeskProblem(usage)) to o.shares()
    }

    fun checkNear(typed: Double, symbol: String, mark: Mark?) {
        if (mark != null && abs(typed - mark.last) > mark.last * SLIP) {
            throw DeskProblem("${price(typed)} is more than 20% from $symbol's ${stamped(mark)}, so it looks like a typing slip.")
        }
    }

    // ---- Ids ----

    fun journalId(id: Long): String = "j" + id.toString().takeLast(ID_DIGITS)
    fun paperId(id: Long): String = "t" + id.toString().takeLast(ID_DIGITS)

    /** The digits of an id such as j48213, or null when [word] is not one. */
    fun idDigits(word: String, letter: Char): String? =
        word.takeIf { it.length > 3 && it[0].equals(letter, ignoreCase = true) && it.drop(1).all(Char::isDigit) }?.drop(1)

    // ---- size ----

    fun sized(
        symbol: String, ask: SizeAsk, mark: Mark?, riskSetting: Double, maxCapital: Double, atr: Double?, overLimit: Boolean,
    ): DeskAnswer {
        val entry = ask.entry ?: mark?.last ?: throw DeskProblem("No price for $symbol; give entry=.")
        val stop = ask.stop ?: TradePlans.stopFor(StopBasis.ATR, entry, null, null, null, null, atr)
            ?: throw DeskProblem("Not enough daily bars on $symbol for an ATR stop; give sl=.")
        if (abs(entry - stop) < 1e-9) throw DeskProblem("The stop is the same as the entry.")
        val risk = ask.risk ?: riskSetting.takeIf { it > 0 } ?: throw DeskProblem("No risk per trade is set; give risk=.")
        val plan = TradePlans.plan(PlanInputs(entry, stop, risk, maxCapital.takeIf { it > 0 }, atr))
            ?: throw DeskProblem("That could not be sized.")
        val lines = listOfNotNull(
            "$symbol: ${plan.quantity} shares to ${if (plan.long) "buy" else "sell short"}.",
            "Entry ${price(entry)}" + (if (ask.entry == null && mark != null) ", the price: ${stamped(mark)}" else "") + ".",
            "Stop ${price(stop)}, ${price(plan.riskPerShare)} a share" + if (ask.stop == null) " (1.5 ATR below, as none was given; assumed a buy)." else ".",
            "Uses ${money(plan.capital)}; risks ${money(plan.riskRupees)} of ${money(risk)}.",
            "Targets: " + plan.targets.mapIndexed { i, t -> "${i + 1}R ${price(t)}" }.joinToString(", ") + ".",
            "You have reached the loss you set for one day.".takeIf { overLimit },
        ) + plan.warnings
        return DeskAnswer(lines.joinToString("\n"), listOf(symbol))
    }

    // ---- log ----

    /** The plan the trade is checked against, and its shares; no plan without a stop. */
    fun logPlan(ask: LogAsk, riskRupees: Double, maxCapital: Double): Pair<TradePlan?, Int> {
        val stop = ask.stop ?: return null to ask.quantity!!
        if (ask.quantity == null && riskRupees <= 0) throw DeskProblem("No risk per trade is set; give qty=.")
        // With shares typed the risk setting does not matter, but the planner wants one.
        val plan = TradePlans.plan(PlanInputs(ask.price, stop, riskRupees.takeIf { it > 0 } ?: 1.0, maxCapital.takeIf { it > 0 }))
            ?: throw DeskProblem("The stop is the same as the entry.")
        val shares = ask.quantity ?: plan.quantity
        if (shares < 1) throw DeskProblem("Not a single share fits your risk at that stop; give qty= or a closer sl=.")
        return plan.withQuantity(shares) to shares
    }

    /** The entry to add, or [DeskProblem] when the journal is full or already has it. */
    fun entry(journal: List<JournalEntry>, ask: LogAsk, symbol: String, shares: Int, flags: Set<PreTrade>, now: Long): JournalEntry {
        if (journal.size >= Journal.MAX_ENTRIES) throw DeskProblem("The journal is full (${Journal.MAX_ENTRIES}). Export or delete some first.")
        journal.firstOrNull { it.open && it.symbol == symbol && it.long == ask.long && it.quantity == shares && abs(it.entry - ask.price) < 1e-9 }
            ?.let { throw DeskProblem("Already logged on ${day(it.openedAtMillis)} (${journalId(it.id)}).") }
        var id = now
        while (journal.any { it.id == id }) id++
        // A stop equal to the entry is how the journal says there is none.
        return JournalEntry(id, symbol, ask.tag, ask.long, ask.price, ask.stop ?: ask.price, shares, now, flags = flags)
    }

    fun logged(e: JournalEntry, warnings: Collection<String>, ask: LogAsk, mark: Mark?, zerodha: Boolean): DeskAnswer {
        val risk = if (e.hasStop) "stop ${price(e.stop)}, risk ${money(abs(e.entry - e.stop) * e.quantity)}" else "no stop"
        val lines = listOfNotNull(
            "Logged: ${if (e.long) "bought" else "sold short"} ${e.quantity} ${e.symbol} at ${price(e.entry)}, $risk. Id ${journalId(e.id)}.",
            "This is a note in your journal; no order was placed. To undo it, delete it on the Journal screen.",
            "The target is not kept: the journal has no field for it.".takeIf { ask.target != null },
            "There was no price to check the entry against.".takeIf { mark == null },
            "Trades filled at Zerodha are added by themselves, so do not log those twice.".takeIf { zerodha },
        ) + warnings.map { "Warning: $it" }
        return DeskAnswer(lines.joinToString("\n"), listOf(e.symbol))
    }

    // ---- close ----

    /** The one open trade [word] means: an id, or a ticker with a single open trade. */
    fun closing(journal: List<JournalEntry>, word: String): JournalEntry {
        val digits = idDigits(word, 'j')
        val matched = journal.filter { if (digits != null) it.id.toString().endsWith(digits) else it.symbol.equals(word, ignoreCase = true) }
        val open = matched.filter { it.open }
        if (open.size > 1) {
            val which = open.joinToString("; ") { (if (digits != null) "j${it.id}" else journalId(it.id)) + " (${it.symbol} ${it.quantity} at ${price(it.entry)}, ${day(it.openedAtMillis)})" }
            throw DeskProblem("Which one? $which. Use `close ID PRICE`.")
        }
        val e = open.singleOrNull() ?: matched.maxByOrNull { it.closedAtMillis ?: 0 }
            ?.let { throw DeskProblem("That trade was closed on ${day(it.closedAtMillis ?: it.openedAtMillis)} at ${price(it.exit ?: it.entry)}.") }
            ?: throw DeskProblem(if (digits != null) "No trade $word in the journal." else "No ${word.uppercase()} trade in the journal.")
        if (e.product.isNotEmpty()) throw DeskProblem("Zerodha filled this trade; its exit is read from there.")
        return e
    }

    fun closed(e: JournalEntry, exit: Double): DeskAnswer {
        val done = e.copy(exit = exit)
        val result = signed(done.profitRupees ?: 0.0) + done.rMultiple?.let { " (${r(it)})" }.orEmpty()
        return DeskAnswer(
            "Closed: ${e.symbol} ${if (e.long) "" else "short "}${e.quantity} shares, ${price(e.entry)} to ${price(exit)}, $result before charges.\n" +
                "This is a note in your journal; no order was placed. A mistake is undone on the Journal screen.",
            listOf(e.symbol),
        )
    }

    // ---- journal ----

    private fun tradeLine(e: JournalEntry, mark: Mark?): String {
        val stop = if (e.hasStop) "stop ${price(e.stop)}" else "no stop"
        val now = mark?.let { m -> " · " + stamped(m) + e.rAt(m.last)?.let { ", ${r(it)}" }.orEmpty() } ?: " · no price"
        return "${journalId(e.id)} ${e.symbol} ${if (e.long) "bought" else "short"} ${e.quantity} at ${price(e.entry)}, $stop$now"
    }

    fun journal(entries: List<JournalEntry>, marks: Map<String, Mark>, risk: OpenRisk?, nowMillis: Long): DeskAnswer {
        if (entries.isEmpty()) return DeskAnswer("No trades logged.")
        val open = entries.filter { it.open }.sortedByDescending { it.openedAtMillis }
        val closedToday = entries.any { e -> e.closedAtMillis?.let { day(it) == day(nowMillis) } == true }
        val lines = buildList {
            add(if (open.isEmpty()) "No open trades. `journal stats` has the results." else "${open.size} open in your journal.")
            addAll(capped(open.map { tradeLine(it, marks[it.symbol]) }))
            add(if (closedToday) "Closed today: ${signed(LossLimit.today(entries, nowMillis))}." else "Nothing closed today.")
            risk?.let { o ->
                add("At risk if every stop is hit: ${money(o.total)}" + o.capitalPercent?.let { String.format(Locale.US, " (%.1f%% of capital)", it) }.orEmpty() + ".")
                addAll(o.warnings.take(3))
            }
        }
        return DeskAnswer(lines.joinToString("\n"), open.map { it.symbol })
    }

    fun journalFor(entries: List<JournalEntry>, symbol: String, mark: Mark?): DeskAnswer {
        val mine = entries.filter { it.symbol.equals(symbol, ignoreCase = true) }
        if (mine.isEmpty()) return DeskAnswer("No $symbol trade in the journal.", listOf(symbol))
        val (open, closed) = mine.partition { it.open }
        val lines = open.map { tradeLine(it, mark) } + closed.sortedByDescending { it.closedAtMillis }.map { e ->
            "${e.quantity} at ${price(e.entry)}, closed ${e.closedAtMillis?.let(::day).orEmpty()} at ${price(e.exit!!)}" +
                e.rMultiple?.let { " (${r(it)})" }.orEmpty()
        }
        return DeskAnswer((listOf("$symbol: ${open.size} open, ${closed.size} closed.") + capped(lines)).joinToString("\n"), listOf(symbol))
    }

    private fun share(winRate: Double) = String.format(Locale.US, "%.0f%% won", winRate * 100)

    fun journalStats(entries: List<JournalEntry>): DeskAnswer {
        val report = JournalAnalytics.report(entries)
        val unstopped = entries.count { !it.open && !it.hasStop }
        val left = "$unstopped closed without a stop ${if (unstopped == 1) "is" else "are"} left out.".takeIf { unstopped > 0 }
        if (report == null) return DeskAnswer(listOfNotNull("No closed trade with a stop yet.", left).joinToString("\n"))
        val head = "${report.closed} closed: ${share(report.winRate)}, ${r(report.expectancyR)} each, ${signed(report.totalRupees)}."
        val setups = Journal.stats(entries).map { "${it.setup} (${it.trades}): ${share(it.winRate)}, ${r(it.averageR)}, ${signed(it.totalRupees)}" }
        return DeskAnswer((listOf(head) + capped(setups) + listOfNotNull(left)).joinToString("\n"))
    }

    fun journalChecks(entries: List<JournalEntry>): DeskAnswer {
        val slices = PreTrade.cost(entries.filter { !it.open })
        if (slices.isEmpty()) return DeskAnswer("No closed trade was logged past a warning.")
        val lines = slices.map { "${it.label} (${it.trades}): ${share(it.winRate)}, ${r(it.averageR)}, ${signed(it.rupees)}" }
        return DeskAnswer((listOf("What trades taken past each warning did:") + lines).joinToString("\n"))
    }

    // ---- paper ----

    private fun side(t: PaperTrade) = if (t.long) "buy" else "short"

    private fun paperLine(t: PaperTrade, mark: Mark?): String {
        val stop = t.stop?.let { "stop ${price(it)}" } ?: "no stop"
        val now = mark?.let { m -> " · " + stamped(m) + t.rAt(m.last)?.let { ", ${r(it)}" }.orEmpty() } ?: " · no price"
        return "${paperId(t.id)} ${t.symbol} ${if (t.long) "long" else "short"} ${t.quantity} at ${price(t.entry)}, $stop$now"
    }

    private fun waitingLine(t: PaperTrade) =
        "${paperId(t.id)} waiting: ${side(t)} ${t.quantity} ${t.symbol} " + (t.limit?.let { "at ${price(it)} or better" } ?: "at the market")

    fun paper(startCash: Double, trades: List<PaperTrade>, marks: Map<String, Mark>): DeskAnswer {
        val stats = PaperBook.stats(startCash, trades, marks.mapValues { it.value.last })
        if (trades.isEmpty()) return DeskAnswer("No paper trades yet. Cash ${money(stats.cash)}. Try `paper buy BEL qty=10`.")
        val (waiting, open) = trades.filter { it.open }.sortedByDescending { it.openedAtMillis }.partition { it.pending }
        val unpriced = open.count { it.symbol !in marks }
        val lines = listOfNotNull(
            "Paper: cash ${money(stats.cash)}, value ${money(stats.equity)} (${percent(stats.returnPercent)}).",
            "$unpriced with no price ${if (unpriced == 1) "is" else "are"} counted at cost.".takeIf { unpriced > 0 },
            "Nothing open.".takeIf { open.isEmpty() && waiting.isEmpty() },
        ) + capped(open.map { paperLine(it, marks[it.symbol]) } + waiting.map(::waitingLine))
        return DeskAnswer(lines.joinToString("\n"), (open + waiting).map { it.symbol })
    }

    fun paperOrders(trades: List<PaperTrade>): DeskAnswer {
        val waiting = trades.filter { it.open && it.pending }
        if (waiting.isEmpty()) return DeskAnswer("No waiting paper orders.")
        return DeskAnswer(capped(waiting.map(::waitingLine)).joinToString("\n"), waiting.map { it.symbol })
    }

    fun paperStats(startCash: Double, trades: List<PaperTrade>): DeskAnswer {
        val s = PaperBook.stats(startCash, trades, emptyMap())
        if (s.closed == 0) return DeskAnswer("No closed paper trades yet.")
        return DeskAnswer(
            "${s.closed} closed paper trades: ${share(s.winRate ?: 0.0)}" + s.averageR?.let { ", ${r(it)} each" }.orEmpty() + ".\n" +
                "Booked ${signed(s.realised)} after ${money(s.charges)} of charges.\n" +
                String.format(Locale.US, "Worst fall %.1f%%.", s.maxDrawdown),
        )
    }

    /** The one open or waiting paper trade [word] means. */
    fun paperTarget(trades: List<PaperTrade>, word: String): PaperTrade {
        val digits = idDigits(word, 't')
        val matched = trades.filter { if (digits != null) it.id.toString().endsWith(digits) else it.symbol.equals(word, ignoreCase = true) }
        val open = matched.filter { it.open }
        if (open.size > 1) {
            val which = open.joinToString("; ") { (if (digits != null) "t${it.id}" else paperId(it.id)) + " (${it.symbol} ${it.quantity})" }
            throw DeskProblem("Which one? $which. Use `paper close ID`.")
        }
        return open.singleOrNull() ?: throw DeskProblem(
            when {
                matched.isNotEmpty() -> "That paper trade is already closed."
                digits != null -> "No paper trade $word."
                else -> "No open paper trade in ${word.uppercase()}."
            },
        )
    }

    /** A second send of the same order within a minute. */
    fun checkRepeat(trades: List<PaperTrade>, t: PaperTrade) {
        val same = trades.any {
            it.symbol == t.symbol && it.long == t.long && it.quantity == t.quantity && abs(it.entry - t.entry) < 1e-9 &&
                t.openedAtMillis - it.openedAtMillis < 60_000
        }
        if (same) throw DeskProblem("The same order went in less than a minute ago.")
    }

    fun placed(t: PaperTrade, cashLeft: Double, mark: Mark): DeskAnswer {
        val levels = "stop ${t.stop?.let(::price) ?: "none"}, target ${t.target?.let(::price) ?: "none"}" +
            t.trail?.let { ", trailing ${price(it)}" }.orEmpty() + if (t.intraday) ", intraday" else ""
        val head = if (!t.pending) {
            "Paper ${if (t.long) "bought" else "sold short"} ${t.quantity} ${t.symbol} at ${price(t.entry)}, $levels."
        } else {
            val at = t.limit?.let { "at ${price(it)}; it waits until the price trades through that" }
                ?: "at the market, about ${price(t.entry)}; it waits for the next open"
            "Paper order placed: ${side(t)} ${t.quantity} ${t.symbol} $at. With $levels."
        }
        val lines = listOfNotNull(
            head,
            "Cash left ${money(cashLeft)}. Id ${paperId(t.id)}. Price used: ${stamped(mark)}.",
            "No stop: nothing will close it for you.".takeIf { t.stop == null && t.trail == null },
            "Practice only; no order was placed. Undo with `paper close ${paperId(t.id)}`.",
        )
        return DeskAnswer(lines.joinToString("\n"), listOf(t.symbol))
    }

    fun cancelled(t: PaperTrade): DeskAnswer = DeskAnswer(
        "Cancelled: the waiting paper order for ${t.quantity} ${t.symbol}. Nothing had been ${if (t.long) "bought" else "sold"}. No order was placed or changed at any broker.",
        listOf(t.symbol),
    )

    fun paperClosed(t: PaperTrade, shares: Int, mark: Mark, nowMillis: Long): DeskAnswer {
        val exit = PaperBook.slipped(mark.last, buying = !t.long)
        val done = t.copy(quantity = shares, exit = exit, closedAtMillis = nowMillis)
        val result = signed(done.realised ?: 0.0) + " after charges" + done.rMultiple?.let { " (${r(it)})" }.orEmpty()
        val left = if (shares < t.quantity) " ${t.quantity - shares} still open." else ""
        return DeskAnswer(
            "Paper ${if (t.long) "sold" else "bought back"} $shares ${t.symbol} at ${price(exit)}, $result.$left\n" +
                "Price used: ${stamped(mark)}. Practice only; no order was placed.",
            listOf(t.symbol),
        )
    }

    // ---- portfolio, sips, auto ----

    /** [note] says where the figures came from and why, when they are not fresh from Zerodha. */
    fun portfolio(held: List<Held>, positions: List<KitePosition>, free: Double?, note: String): DeskAnswer {
        val open = positions.filter { it.quantity != 0 }
        if (held.isEmpty() && open.isEmpty()) return DeskAnswer("No holdings.\n$note")
        val views = held.map { HoldingView(Holding(it.symbol, it.quantity, it.average), it.last, it.changePercent, null) }
        val health = Holdings.health(views)
        val valued = views.filter { it.value != null }.sortedByDescending { it.value }
        val dayOf = views.count { it.dayPnl != null }
        val lines = buildList {
            health.value?.let { add("Holdings worth ${money(it)}, ${held.size} stocks.") }
            health.dayPnl?.let { add("Today ${signed(it)}" + if (dayOf < held.size) " over the $dayOf with a price from today." else ".") }
            health.pnl?.let { add("Since bought ${signed(it)}" + health.pnlPercent?.let { p -> " (${percent(p)})" }.orEmpty() + ".") }
            val total = health.value ?: 0.0
            val closes = held.mapNotNull { h -> h.closedAt?.let { h.symbol to it } }.toMap()
            addAll(valued.take(5).map { v ->
                "${v.symbol} ${money(v.value!!)}" + (if (total > 0) String.format(Locale.US, " (%.0f%%)", v.value!! / total * 100) else "") +
                    closes[v.symbol]?.let { ", close of ${day(it)}" }.orEmpty()
            })
            if (closes.isNotEmpty()) {
                val (from, to) = day(closes.values.min()) to day(closes.values.max())
                add("${closes.size} valued at a stored close of ${if (from == to) from else "$from to $to"}.")
            }
            val unpriced = held.size - valued.size
            if (unpriced > 0) add("$unpriced without a price or quantity left out.")
            if (open.isNotEmpty()) add("Positions: " + capped(open.map { "${it.symbol} ${it.quantity} ${signed(it.pnl)}" }, 5).joinToString(", ") + ".")
            free?.let { add("Free cash ${money(it)}.") }
            add(note)
        }
        return DeskAnswer(lines.joinToString("\n"), valued.take(5).map { it.symbol })
    }

    fun sips(sips: List<KiteSip>, note: String?): DeskAnswer {
        if (sips.isEmpty()) return DeskAnswer(listOfNotNull("Zerodha listed no SIPs. A key without mutual-fund access also shows none.", note).joinToString("\n"))
        val lines = sips.sortedWith(compareBy({ !it.active }, { it.next })).map { s ->
            val next = s.next?.let { "next ${DAY.format(it)}" } ?: "no date"
            "${s.fund}: ${money(s.amount)} ${s.frequency}, ${if (s.active) next else "paused"}"
        }
        return DeskAnswer((listOf("${sips.size} SIPs at Zerodha.") + capped(lines) + listOfNotNull(note)).joinToString("\n"))
    }

    fun auto(page: AutoPageState): DeskAnswer {
        val state = page.state ?: return DeskAnswer(page.problem ?: "The auto trader has not been started.")
        val status = AutoPage.status(page)
        val pot = AutoPage.pot(state)
        val open = state.trades.filter { it.open }
        val trades = open.map { t ->
            if (t.pending) waitingLine(t).substringAfter(' ')
            else "${t.symbol} ${t.quantity} at ${price(t.entry)}" + AutoPage.openResult(state, t)?.let { ", ${signed(it)} at the last close" }.orEmpty()
        }
        val lines = listOfNotNull(status.headline) + status.notes.take(3) + listOfNotNull(page.problem) +
            "Paper pot ${money(pot.value)} (${percent(pot.changePercent)} since it started)." +
            capped(trades) + "Practice money only; no order is ever placed."
        return DeskAnswer(lines.joinToString("\n"), open.map { it.symbol })
    }
}
