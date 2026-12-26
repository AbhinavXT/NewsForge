package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.plan.StrategyTrades
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.strategy.Backtester
import com.abhinavxt.newsforge.core.strategy.Batch
import com.abhinavxt.newsforge.core.strategy.HeatCell
import com.abhinavxt.newsforge.core.strategy.Heatmap
import com.abhinavxt.newsforge.core.strategy.MonteCarlo
import com.abhinavxt.newsforge.core.strategy.Param
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.WalkForward
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the strategy tests are asked, read from the words, and what they answer. */
object TestAnswers {

    /** [axes] are the values a heatmap tries for its two settings; null for the usual spread. */
    data class Ask(val strategy: Strategy, val params: List<Double>, val axes: List<List<Double>?> = listOf(null, null)) {
        val title: String get() = strategy.title(params)
    }

    /** [stocks] is "followed", "held", tickers as typed, or nothing. */
    data class BatchAsk(val rule: Ask, val stocks: List<String>)

    private const val SHOWN = 5
    private val DAY = DateTimeFormatter.ofPattern("d MMM yy", Locale.ENGLISH).withZone(MarketClock.ZONE)

    // ---- Reading what was typed ---------------------------------------------------------

    val COMMANDS = setOf(DeskCommand.BATCH, DeskCommand.WF, DeskCommand.HEATMAP, DeskCommand.MC)

    /** Each strategy [command] can run, as typed, with its settings as typed. */
    fun strategies(command: DeskCommand): String = "Strategies (settings): " +
        Strategy.entries.filter { command != DeskCommand.HEATMAP || it.params.size >= 2 }
            .joinToString("; ") { s -> "${s.label.lowercase(Locale.ROOT)} (${s.params.joinToString(", ") { key(it) }})" } + "."

    fun batchAsk(args: List<String>): BatchAsk {
        val (set, words) = args.partition { it.indexOf('=') > 0 }
        // The longest run of words that names a strategy; what follows are the stocks.
        val used = (words.size downTo 1).firstOrNull { found(words.take(it)) != null } ?: throw DeskProblem(noStrategy(DeskCommand.BATCH))
        val stocks = words.drop(used).map { if (it.lowercase(Locale.ROOT) in setOf("followed", "held")) it.lowercase(Locale.ROOT) else it }
        if (stocks.size > 1 && stocks.any { it == "followed" || it == "held" }) {
            throw DeskProblem("Say `followed`, `held` or the stocks, not a mix. ${DeskCommand.BATCH.usage}")
        }
        return BatchAsk(withSettings(found(words.take(used))!!, set, DeskCommand.BATCH), stocks)
    }

    /** The words after the stock. */
    fun ask(args: List<String>, command: DeskCommand): Ask {
        val (set, words) = args.partition { it.indexOf('=') > 0 }
        val strategy = found(words) ?: throw DeskProblem(noStrategy(command))
        if (command == DeskCommand.HEATMAP && strategy.params.size < 2) {
            throw DeskProblem("${strategy.label} has one setting, and a heatmap needs two.")
        }
        return withSettings(strategy, set, command)
    }

    private fun plain(text: String) = text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    /** By its name or label, or for one word the only strategy that starts with it. */
    private fun found(words: List<String>): Strategy? {
        val asked = plain(words.joinToString(""))
        if (asked.isEmpty()) return null
        fun names(s: Strategy) = listOf(plain(s.name), plain(s.label))
        return Strategy.entries.firstOrNull { asked in names(it) }
            ?: Strategy.entries.singleOrNull { s -> words.size == 1 && names(s).any { it.startsWith(asked) } }
    }

    private fun noStrategy(command: DeskCommand) =
        "Which strategy? ${command.usage}\nStrategies: ${Strategy.entries.joinToString(", ") { it.label.lowercase(Locale.ROOT) }}."

    private fun withSettings(strategy: Strategy, set: List<String>, command: DeskCommand): Ask {
        val params = strategy.defaults.toMutableList()
        val axes = mutableListOf<List<Double>?>(null, null)
        for (word in set) {
            val key = word.substringBefore('=')
            val typed = word.substringAfter('=')
            val i = strategy.params.indexOfFirst { plain(it.name) == plain(key) }
            if (i < 0) throw DeskProblem("${strategy.label} has no setting \"$key\". It takes ${strategy.params.joinToString(", ") { key(it) }}.")
            val p = strategy.params[i]
            if (command == DeskCommand.HEATMAP && (',' in typed || ':' in typed)) {
                if (i > 1) throw DeskProblem("Only ${key(strategy.params[0])} and ${key(strategy.params[1])} can take several values.")
                axes[i] = Heatmap.values(typed, p)
                    ?: throw DeskProblem("$word: give 2 to ${Heatmap.MAX_SIDE} values, as 5,10,20 or 5:20:5.")
            } else {
                params[i] = deskNumber(typed)?.takeIf { !p.whole || it % 1.0 == 0.0 } ?: throw DeskProblem("$word is not a value for ${p.name}.")
            }
        }
        strategy.problem(params)?.let { throw DeskProblem("$it.") }
        return Ask(strategy, params, axes)
    }

    /** A setting as it is typed: "Buy below" is `buy_below`. */
    private fun key(p: Param) = p.name.lowercase(Locale.ROOT).replace(' ', '_').replace('-', '_')

    private fun pct(v: Double, digits: Int = 1) = "%+.${digits}f%%".format(Locale.US, v)
    private fun whole(v: Double) = "%.0f%%".format(Locale.US, v)
    private fun two(v: Double) = "%.2f".format(Locale.US, v)
    private fun number(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else v.toString()
    private fun day(millis: Long) = DAY.format(Instant.ofEpochMilli(millis))
    private fun span(bars: List<Candle>) = "${day(bars.first().openTimeMillis)} to ${day(bars.last().openTimeMillis)}"
    private const val COSTS = "Bought and sold at the next open, after charges."

    /** Whether a list of stocks gives away a holding: one that is held and that the reader did not follow by hand. */
    fun namesHoldings(symbols: List<String>, held: Set<String>, followed: Set<String>): Boolean =
        symbols.any { it in held && it !in followed }

    fun shortHistory(symbol: String, bars: Int): DeskAnswer? = when {
        bars >= Batch.MIN_BARS -> null
        bars == 0 -> DeskAnswer("No price history for $symbol could be read.", listOf(symbol))
        else -> DeskAnswer("$symbol has only ${counted(bars, "day")} of history; a test needs ${Batch.MIN_BARS}.", listOf(symbol))
    }

    /** [unread] are the stocks the time limit was reached before. */
    fun batch(title: String, universe: String, b: Batch, leftOut: Int, unread: Int = 0): DeskAnswer {
        val asked = b.rows.size + b.skippedCount + unread
        val partial = listOfNotNull(
            "Time limit reached: ${asked - unread} of $asked read. This is for what was read; send it again for the rest.".takeIf { unread > 0 },
        )
        val skipped = b.skipped.map { (why, who) -> "Skipped ${who.size}, $why: ${some(who)}." } +
            listOfNotNull("$leftOut more ${if (leftOut == 1) "was" else "were"} left out: one run takes 100.".takeIf { leftOut > 0 })
        if (b.scoredCount == 0) {
            val none = if (b.rows.isEmpty()) "None of these stocks could be tested." else b.verdict
            return DeskAnswer((partial + "$title, $universe: $none" + skipped + listOfNotNull(cutNote(b))).joinToString("\n"), b.skipped.values.flatten())
        }
        val ranked = b.rows.take(SHOWN).map { r ->
            val each = r.stats.expectancyPercent?.let { "${pct(it, 2)} a trade, ${counted(r.stats.trades, "trade")}" } ?: "no completed trade"
            "${r.symbol}: $each, ${pct(r.stats.totalPercent)} in all"
        }
        val lines = partial + listOf(
            "$title on ${counted(b.rows.size, "$universe stock")}",
            "Middle stock ${pct(b.medianExpectancy!!, 2)} a trade. Made money on ${b.profitable} of ${b.scoredCount} (${whole(b.profitablePercent!!)}).",
            b.verdict,
            "Middle total ${pct(b.medianTotal!!)}; beat holding on ${b.beatHolding} of ${b.scoredCount}.",
        ) + ranked +
            listOfNotNull("and ${b.rows.size - SHOWN} more".takeIf { b.rows.size > SHOWN }) +
            listOfNotNull((b.rows.size - b.scoredCount).let { n -> "$n completed no trade and ${if (n == 1) "is" else "are"} not counted.".takeIf { n > 0 } }) +
            b.notes + skipped + listOfNotNull(cutNote(b)) + "${covered(b)} $COSTS"
        return DeskAnswer(lines.joinToString("\n"), b.rows.take(SHOWN).map { it.symbol } + b.skipped.values.flatten())
    }

    /** The dates a batch read, for the Desk and the tester alike. */
    fun covered(b: Batch): String = "Up to two years each, ${day(b.fromMillis!!)} to ${day(b.toMillis!!)}."

    fun cutNote(b: Batch): String? = b.cutShort.takeIf { it > 0 }?.let {
        "${counted(it, "stock")} ${if (it == 1) "was" else "were"} tested on less history, as part of it could not be read."
    }

    private fun some(who: List<String>) =
        who.take(SHOWN).joinToString(", ") + if (who.size > SHOWN) " and ${who.size - SHOWN} more" else ""

    // ---- The tests, on the same bars and charges as the tester's one-stock page ----------

    private val exits = StrategyTrades.TESTER

    fun walkOn(symbol: String, ask: Ask, bars: List<Candle>, step: (Int, Int) -> Unit = { _, _ -> }): DeskAnswer =
        walk(symbol, ask, bars, WalkForward.run(bars, ask.strategy, ask.params, exits, step))

    fun heatmapOn(symbol: String, ask: Ask, bars: List<Candle>, step: (Int, Int) -> Unit = { _, _ -> }): DeskAnswer {
        shortHistory(symbol, bars.size)?.let { return it }
        // A second setting is certain: the parser turns away a rule with one.
        val x = ask.strategy.params[0]
        val y = ask.strategy.params[1]
        val result = Heatmap.run(
            bars, ask.strategy, ask.params, exits,
            ask.axes[0] ?: Heatmap.around(x, ask.params[0]),
            ask.axes[1] ?: Heatmap.around(y, ask.params[1]),
            step,
        )!!
        return heatmap(symbol, ask, bars, result)
    }

    fun shuffledOn(symbol: String, ask: Ask, bars: List<Candle>): DeskAnswer {
        shortHistory(symbol, bars.size)?.let { return it }
        val test = Backtester.simulate(bars, ask.strategy.positions(bars, ask.params), exits)
        if (test.closed.isEmpty()) {
            return DeskAnswer("$symbol, ${ask.title}, ${span(bars)}\nThe strategy completed no trade with this setting.", listOf(symbol))
        }
        val nets = test.closed.map { it.accountPercent }
        return shuffled(symbol, ask, bars, nets.size, MonteCarlo.run(nets))
    }

    // ---- Answers ------------------------------------------------------------------------

    fun walk(symbol: String, ask: Ask, bars: List<Candle>, w: WalkForward?): DeskAnswer {
        fun say(text: String) = DeskAnswer(text, listOf(symbol))
        val needed = WalkForward.TRAIN + WalkForward.TEST
        val period = if (bars.isEmpty()) "" else ", ${span(bars)}"
        if (w == null) {
            return say(
                if (bars.size < needed) "Walk-forward needs $needed days of $symbol$period; the phone could get ${bars.size}."
                else "${ask.title} made no trade on $symbol in any training window$period, so there is nothing to carry forward.",
            )
        }
        val trained = w.trained ?: return say("${ask.strategy.label} on $symbol$period: ${w.verdict}")
        val lines = listOf(
            "$symbol, ${ask.strategy.label}$period: ${counted(w.windows.size + w.untrained, "window")} of ${WalkForward.TEST} days",
            w.verdict,
            "Return for the bumps (Sharpe): ${two(trained)} trained, ${two(w.tested!!)} unseen.",
            "Unseen bars made ${pct(w.stats.totalPercent)} against ${pct(w.holdPercent)} holding; ${whole(w.positivePercent!!)} of windows were positive.",
            w.stability,
        ) + listOfNotNull(
            "${counted(w.untrained, "window")} had no trained pick, as nothing completed a trade in training, and counted as out of the market."
                .takeIf { w.untrained > 0 },
        ) + w.windows.takeLast(SHOWN).map { x ->
            "${day(x.fromMillis)}: ${x.params.take(2).joinToString("/", transform = ::number)} made ${pct(x.testedPercent)}"
        } + COSTS
        return say(lines.joinToString("\n"))
    }

    /** How many characters the row labels of a heatmap's [grid] take, so that they can be held still beside it. */
    fun labelWidth(grid: List<String>): Int {
        val row = grid[1]
        return row.indexOf(' ', row.indexOfFirst { it != ' ' }) + 1
    }

    /** Cells are five characters, so that the usual seven across fit a phone. */
    fun heatmap(symbol: String, ask: Ask, bars: List<Candle>, h: Heatmap): DeskAnswer {
        fun say(text: String) = DeskAnswer(text, listOf(symbol))
        val head = "$symbol, ${ask.strategy.label}, ${span(bars)}"
        if (h.cells.maxOf { it.trades } < MonteCarlo.MIN_TRADES) return say("$head\n${h.verdict}")
        val x = ask.params[0]
        val y = ask.params[1]
        val width = maxOf(3, h.ys.maxOf { number(it).length })
        val grid = listOf(" ".repeat(width + 1) + h.xs.joinToString("") { number(it).padStart(4) + " " }) + h.ys.map { down ->
            number(down).padStart(width) + " " + h.xs.joinToString("") { across ->
                val cell = h.at(across, down)!!
                (cell.score?.let { "%.1f".format(Locale.US, it) } ?: cell.mark).padStart(4) + if (across == x && down == y) "*" else " "
            }
        }.map { it.trimEnd() }
        // The blank lines set the grid apart: the Desk scrolls that part sideways and wraps the rest.
        val lines = listOf(head, "Yours (${number(x)}, ${number(y)}): ${h.chosen(x, y)}", "Whole grid: ${h.verdict}", "") + grid +
            listOf("", "Across ${h.xName}, down ${h.yName}; * is yours. Each figure is Sharpe.", HeatCell.MARKS)
        return say(lines.joinToString("\n"))
    }

    fun shuffled(symbol: String, ask: Ask, bars: List<Candle>, closed: Int, m: MonteCarlo?): DeskAnswer {
        val head = "$symbol, ${ask.title}, ${span(bars)}"
        if (m == null) {
            return DeskAnswer("$head\nOnly ${counted(closed, "trade")} closed; reshuffling needs ${MonteCarlo.MIN_TRADES} to mean anything.", listOf(symbol))
        }
        val lines = listOf(
            head,
            "Bad case, 1 in 20: a fall of ${whole(-m.worstDrawdown)} from a high.",
            "Same trades in a new order: usual fall ${whole(-m.medianDrawdown)}, 1 in 20 past ${whole(-m.badDrawdown)}; what happened ${whole(-m.actualDrawdown)}.",
            "Trades drawn again at random: 1 in 20 falls past ${whole(-m.redrawnBadDrawdown)}.",
            "Their end results: 1 in 20 below ${pct(m.lowReturn)}, the middle ${pct(m.medianReturn)}, 1 in 20 above ${pct(m.highReturn)}.",
            "Chance of ending with a loss: ${whole(m.lossChancePercent)}.",
            m.verdict,
            "Falls are measured at trade closes, so dips during a trade are not counted.",
            "$closed trades, 2,000 runs each way. $COSTS",
        )
        return DeskAnswer(lines.joinToString("\n"), listOf(symbol))
    }
}
