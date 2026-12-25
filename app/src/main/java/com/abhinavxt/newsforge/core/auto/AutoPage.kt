package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperCosts
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.plan.StrategyRecord
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.strategy.Backtester
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.WalkForward
import com.abhinavxt.newsforge.core.strategy.Watched
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** How far a learning has got. */
data class Learning(val stocksRead: Int, val stocks: Int, val strategiesTested: Int = 0)

/** All the auto trader's page is given to show. */
data class AutoPageState(
    /** Null until the reader has started it. */
    val state: AutoState?,
    /** Set while a learning is unfinished. */
    val learning: Learning? = null,
    /** A finished session (epoch day) whose prices have not arrived. */
    val pricesDue: Long? = null,
    /** Why something the reader asked could not be done, or the saved trader could not be read. */
    val problem: String? = null,
    /** Set after a reset, while it can still be taken back. */
    val canUndo: Boolean = false,
    /** Set until the saved trader has been read, so that setup is not shown in its place. */
    val loading: Boolean = false,
)

/** The page's sentences and figures, kept here so they can be tested. */
object AutoPage {

    data class Status(val headline: String, val notes: List<String> = emptyList(), val canResume: Boolean = false)

    /** Live trades of one kind; trial and proven are never added together. */
    data class Results(
        val closed: Int, val winPercent: Double?, val beforeCharges: Double, val charges: Double, val afterCharges: Double,
        val open: Int, val openResult: Double,
        /** Charges set aside to close the open trades and waiting orders. */
        val setAside: Double,
    )

    data class Pot(
        val value: Double, val cash: Double, val changePercent: Double, val worstFall: Double,
        /** The Nifty's change over the same days as [changePercent]; null when that cannot be known. */
        val indexPercent: Double?,
        /** Why there is no [indexPercent]. */
        val noIndex: String?,
    )

    /** The pot and the Nifty, each as a multiple of where it began; empty when there is too little to draw. */
    data class Lines(val pot: List<Double>, val index: List<Double>, val from: Long = 0, val to: Long = 0)

    fun status(page: AutoPageState): Status {
        val state = page.state ?: return Status("Not started")
        val learning = page.learning?.let(::learningLine)
        val prices = page.pricesDue?.let {
            "Prices for ${date(it)} have not arrived." + if (state.lastSession > 0) " Figures are as of ${date(state.lastSession)}." else ""
        }
        val stuck = STUCK.takeIf { state.job?.stopped == true }
        fun status(headline: String, vararg notes: String?, canResume: Boolean = false) =
            Status(headline, listOfNotNull(*notes, stuck, prices), canResume)

        val exits = "Open trades still sell by their own rule.".takeIf { state.trades.any { t -> t.open && !t.pending } }
        if (state.symbols.isEmpty()) {
            val fix = when (state.settings.list) {
                StockList.FOLLOWED -> "Follow some stocks, or choose another list in Settings."
                StockList.HELD -> "Add your holdings, or choose another list in Settings."
                else -> "Choose another list in Settings."
            }
            return status(
                "No stocks to trade", "The ${state.settings.list.label} list is empty. $fix", exits,
                canResume = state.pause != null,
            )
        }
        if (state.pause != null) {
            val headline =
                if (state.pause == Pause.READER) "Paused by you"
                else "Paused: the pot fell too far from its best"
            return status(headline, "Nothing new is bought until you resume.", exits, learning, canResume = true)
        }
        val report = state.report ?: return if (stuck != null) status("Learning stopped")
        else if (learning != null) status(learning, SLOW_LEARNING)
        else status("Waiting to learn", "Learning starts by itself when prices can be fetched.")
        if (sessionsSince(state, report.learnedThrough) > AutoTrader.PICKS_LAPSE_AFTER) {
            return status("Not buying: it has to learn again first", "Its choices are too old to act on.", exits, learning)
        }
        val picks = usable(state)
        if (picks.isNotEmpty()) {
            val count = if (picks.size == 1) "1 strategy" else "${picks.size} strategies"
            val trial = picks.all { it.trial }
            return status(
                if (trial) "${AutoTrader.TRIAL_LABEL}: trying $count" else "Trading $count",
                picks.joinToString(", ") { it.rule.title },
                picks.filter { it.trial }.mapNotNull { p -> p.tested?.let { "${p.rule.strategy.label}: ${AutoLearner.luckWords(it.luckPercent)}." } }
                    .joinToString(" ").ifEmpty { null },
                TRIAL_WARNING.takeIf { trial },
                learning,
            )
        }
        val why = when {
            state.picks.any { it.trial } && !state.settings.trial -> "nothing passed its test and trial trading is off"
            report.verdicts.any { it.failed == null } -> "what passed has since fallen short in live trading"
            else -> "no strategy passed its test"
        }
        return status("Holding cash: $why", "Holding cash is a normal answer.", if (learning == null) nextLearning(state, report) else null, exits, learning)
    }

    const val TRIAL_WARNING =
        "A trial pick turns up almost every time, even when prices are pure chance. Treat it as practice, not a reason to use real money."
    /** The heading over live results of picks that were not trials. */
    const val PASSED = "Passed their test"

    const val STUCK =
        "Price history for most of the stocks could not be read, so it has stopped trying. Check your connection or log in to Zerodha, " +
            "then tap Learn again now, or choose another list in Settings."

    private const val SLOW_LEARNING =
        "With NSE prices alone this takes about 7 hours in the background; under 10 minutes with a Zerodha login that includes price history."

    private fun learningLine(l: Learning): String =
        if (l.stocksRead < l.stocks) "Learning: ${l.stocksRead} of ${l.stocks} stocks read"
        else "Learning: ${l.strategiesTested} of ${Strategy.entries.size} strategies tested"

    /** The picks that may still buy, as [AutoTrader.step] decides it. */
    private fun usable(state: AutoState): List<Judged> = state.picks.filter { pick ->
        (state.settings.trial || !pick.trial) &&
            state.dropped[pick.rule.strategy]?.let { sessionsSince(state, it) < AutoTrader.BARRED_FOR } != true
    }

    private fun sessionsSince(state: AutoState, day: Long): Int = state.days.count { it.day > day }

    private fun nextLearning(state: AutoState, report: LearnReport): String {
        var left = WalkForward.TEST - sessionsSince(state, report.learnedThrough)
        if (left <= 0) return "It is due to learn again."
        var day = maxOf(state.lastSession, report.learnedThrough)
        while (left > 0) if (MarketClock.isTradingDay(LocalDate.ofEpochDay(++day))) left--
        return "Looks again around ${date(day)}."
    }

    /** Null when there is no trade or order of this kind. */
    fun results(state: AutoState, trial: Boolean): Results? {
        val mine = state.trades.filter { AutoTrader.isTrial(it) == trial }
        if (mine.isEmpty()) return null
        val closed = mine.filter { !it.open }
        val open = mine.filter { it.open }
        return Results(
            closed = closed.size,
            winPercent = AutoTrader.record(state, trial)?.winPercent,
            beforeCharges = closed.sumOf { it.gross ?: 0.0 },
            charges = closed.sumOf { it.charges },
            afterCharges = closed.sumOf { it.realised ?: 0.0 },
            open = open.count { !it.pending },
            openResult = open.sumOf { openResult(state, it) ?: 0.0 },
            setAside = open.sumOf { PaperCosts.toClose(it) },
        )
    }

    fun pot(state: AutoState): Pot {
        val value = AutoTrader.value(state)
        // The pot's change runs from the first day to the latest, so the Nifty must have both.
        val first = state.days.firstOrNull()?.index
        val last = state.days.lastOrNull()?.index
        val index = if (state.days.size < 2 || first == null || last == null) null else (last / first - 1) * 100
        return Pot(
            value = value,
            cash = AutoTrader.freeCash(state),
            changePercent = (value / state.settings.money - 1) * 100,
            worstFall = abs(Backtester.drawdown(listOf(state.settings.money) + state.days.map { it.value }).first),
            indexPercent = index,
            noIndex = when {
                index != null -> null
                state.days.size < 2 -> "Needs two days of trading"
                else -> "Not compared: no Nifty figure for ${date((if (first == null) state.days.first() else state.days.last()).day)}"
            },
        )
    }

    /** Only the days that have the Nifty, so both lines cover the same ones. */
    fun lines(state: AutoState): Lines {
        val days = state.days.filter { it.index != null }
        if (days.size < 2) return Lines(emptyList(), emptyList())
        return Lines(
            days.map { it.value / days.first().value }, days.map { it.index!! / days.first().index!! },
            days.first().day, days.last().day,
        )
    }

    fun lastClose(state: AutoState, symbol: String): Double? = state.closes[symbol]?.lastOrNull()?.second

    /** Before charges, at the last close; null for a waiting order. */
    fun openResult(state: AutoState, t: PaperTrade): Double? =
        if (!t.open || t.pending) null else lastClose(state, t.symbol)?.let(t::pnlAt)

    /** Said when a held stock has had no price for some sessions. */
    fun stale(state: AutoState, t: PaperTrade): String? = state.closes[t.symbol]?.lastOrNull()?.first
        ?.takeIf { !t.pending && it < state.lastSession }?.let { "No price since ${date(it)}" }

    fun title(t: PaperTrade): String = Watched.decode(t.setup).firstOrNull()?.title ?: t.setup

    /** Why a strategy is or is not being traded. */
    fun chosen(state: AutoState, strategy: Strategy): String {
        val verdict = state.report?.verdicts?.firstOrNull { it.rule.strategy == strategy }
        val pick = state.picks.firstOrNull { it.rule.strategy == strategy }
        val dropped = state.dropped[strategy]?.takeIf { sessionsSince(state, it) < AutoTrader.BARRED_FOR }
        return when {
            dropped != null -> "Dropped on ${date(dropped)}: its live trades were far short of its test"
            pick?.trial == true ->
                "${AutoTrader.TRIAL_LABEL}${if (state.settings.trial) "" else " (trial trading is off)"}. It failed because: ${pick.failed}" +
                    pick.tested?.let { AutoLearner.luckWords(it.luckPercent) }?.takeIf { it != pick.failed }?.let { ". $it" }.orEmpty()
            pick != null -> "Chosen: it passed every check"
            verdict == null -> "Not tested"
            verdict.failed != null -> verdict.failed
            else -> "Passed, but others were less likely to be luck"
        }
    }

    /** The test's figures, apart from anything that happened live. */
    fun testedFacts(t: Tested): List<Pair<String, String>> = listOf(
        "Made, after charges" to percent(t.totalPercent),
        "Nifty 50, same days" to percent(t.indexPercent),
        "Trades" to "${t.trades}",
        "Worst fall" to "${number(abs(t.worstFall))}%",
        "Chance this is luck" to if (t.trades < StrategyRecord.ENOUGH) "Too few trades to say" else "${number(t.luckPercent)}%",
    )

    /** What buying and selling one typical first trade costs at these settings. */
    fun typicalTrade(money: Double, riskPercent: Double): String {
        val size = minOf(money * riskPercent / AutoTrader.STOP_PERCENT, money)
        val charges = PaperCosts.toClose(PaperTrade(0, "", true, 1, size, null, null, 0L))
        val slip = size * PaperBook.SLIPPAGE * 2
        return "A typical trade would be about ${PaperBook.rupees(size)}. Buying and selling it costs about " +
            "${PaperBook.rupees(charges)} in charges and ${PaperBook.rupees(slip)} in price slip, " +
            "${String.format(Locale.US, "%.2f", (charges + slip) / size * 100)}% together."
    }

    /** A number typed by the reader, or why it cannot be used. */
    data class Typed(val value: Double?, val error: String?)

    // Not \d: on Android it also takes other scripts' digits, which toDouble cannot read.
    private val NUMBER = Regex("-?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)")

    /** [rupees] allows the commas and sign of an amount; elsewhere a comma may have been meant as a decimal point. */
    fun typed(text: String, min: Double, max: Double, whole: Boolean = false, rupees: Boolean = false): Typed {
        val clean = if (rupees) text.filterNot { it == ',' || it == '₹' || it.isWhitespace() } else text.trim()
        fun no(why: String) = Typed(null, why)
        if (clean.isEmpty()) return no("Enter a number")
        if (!rupees && ',' in clean) return no("Use a point for decimals, not a comma")
        if (!NUMBER.matches(clean)) return no("Use numbers only")
        val value = clean.toDouble()
        return when {
            value < 0 -> no("It cannot be negative")
            whole && value % 1 != 0.0 -> no("Use a whole number")
            value < min -> no("It must be at least ${grouped(min)}")
            value > max -> no("It must be at most ${grouped(max)}")
            else -> Typed(value, null)
        }
    }

    /** The settings form as typed. */
    data class Form(val money: String, val maxOpen: String, val risk: String, val pauseFall: String) {
        val moneyTyped get() = typed(money, 10_000.0, 1_000_000_000.0, rupees = true)
        val maxOpenTyped get() = typed(maxOpen, 1.0, 50.0, whole = true)
        val riskTyped get() = typed(risk, 0.1, 10.0)
        val pauseFallTyped get() = typed(pauseFall, 1.0, 100.0)

        /** Null while any field is wrong. */
        fun settings(list: StockList, trial: Boolean): AutoSettings? {
            return AutoSettings(
                money = moneyTyped.value ?: return null,
                list = list,
                maxOpen = maxOpenTyped.value?.toInt() ?: return null,
                riskPercent = riskTyped.value ?: return null,
                pauseFall = pauseFallTyped.value ?: return null,
                trial = trial,
            )
        }

        companion object {
            fun of(s: AutoSettings) = Form(number(s.money), "${s.maxOpen}", number(s.riskPercent), number(s.pauseFall))
        }
    }

    val CANNOT_TELL = listOf(
        "The stock list is today's index members, or stocks you already like. Companies that failed are missing, so results look better than they would have been.",
        "Each time it learns again, you reset it or you change the list, it gets another try at being lucky. Only the strategies within one learning are allowed for.",
        "Someone chose these ${Strategy.entries.size} rules knowing the past, and the few years tested are mostly one kind of market.",
        "It assumes you could buy or sell at the opening price, give or take 0.05%. Your own orders moving the price, and income tax on gains, are left out.",
        "Dividends and interest on unused cash are left out, both for the pot and for the Nifty.",
    )

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val DAY_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    fun date(day: Long): String = DAY.format(LocalDate.ofEpochDay(day))
    fun fullDate(day: Long): String = DAY_YEAR.format(LocalDate.ofEpochDay(day))

    /** Up to two decimals, none that are zero. */
    fun number(v: Double): String = java.math.BigDecimal.valueOf(v).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    private fun grouped(v: Double): String = if (v >= 1000) String.format(Locale.US, "%,.0f", v) else number(v)

    /** A change with its sign, so it reads without colour. */
    fun percent(v: Double): String = String.format(Locale.US, "%+.1f%%", v)

    /** Rupees and paise, so itemised charges visibly add up. */
    fun paise(v: Double): String = (if (v < 0) "−₹" else "₹") + String.format(Locale.US, "%,.2f", abs(v))

    fun gain(v: Double): String = (if (v > 0) "+" else "") + PaperBook.rupees(v)
}
