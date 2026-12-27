package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/**
 * Something to screen for: one [Scan], or several chained so each narrows the last.
 *
 * PKScreener calls the chained form a piped scan — volume gainers, then of those the ones
 * with momentum, then of those the ones breaking out. On one bar that is simply every
 * step holding at once, so a single scan is a pipe of one and nothing downstream has to
 * tell the two apart.
 */
data class ScanRule(
    val id: String,
    val name: String,
    val steps: List<Scan>,
    /** Built by the reader rather than shipped; only these can be deleted. */
    val custom: Boolean = false,
    /** A typed formula, which must hold as well as every step. */
    val formula: Formula.Query? = null,
    /** Which way a typed formula leans, since conditions alone cannot say. */
    val bias: ScanSide = ScanSide.NEUTRAL,
    /** A ready-made screen in plain words. */
    val note: String = "",
    /** A saved formula this build cannot parse, kept so the scan is not lost; such a scan matches nothing. */
    val unreadable: String? = null,
) {
    /** Whether [other] matches what this does: name, "sort by" and "top" aside. */
    fun sameConditions(other: ScanRule): Boolean = steps.toSet() == other.steps.toSet() && side == other.side &&
        formula?.root == other.formula?.root && unreadable == other.unreadable

    /** Needs the company's accounts, which the phone fetches one at a time. */
    val needsAccounts: Boolean get() = formula?.facts.orEmpty().any(::fromAccounts) || formula?.readsPage == true

    /** Reads nothing but the accounts, so a company can be judged before its price history arrives. */
    val accountsOnly: Boolean
        get() = needsAccounts && steps.isEmpty() && formula!!.operands.all {
            it is Formula.Operand.Const || it is Formula.Operand.Line || it is Formula.Operand.Known && offTheBars(it.fact) ||
                it is Formula.Operand.Of && it.series == Formula.Series.CAGR
        }

    /** Known without price history: all but the comparisons with the Nifty. */
    private fun offTheBars(fact: Formula.Fact) = fact != Formula.Fact.STRENGTH && fact != Formula.Fact.LEAD

    private fun fromAccounts(fact: Formula.Fact) = offTheBars(fact) && fact !in Formula.DATE_FACTS

    /** Asks about the company as it is today, so past days cannot be judged by it. */
    val onlyToday: Boolean get() = formula?.facts.orEmpty().isNotEmpty() || noStreak

    /** Reads company lines, delivery, beta or cagr, so no count of sessions running can be claimed. */
    val noStreak: Boolean get() = formula?.todayOnly == true

    /** Every condition reads only figures that are the same on every bar, so it never newly holds during a session. */
    val neverRings: Boolean get() = steps.isEmpty() && (formula?.conditions.orEmpty().isNotEmpty() || formula?.members.orEmpty().isNotEmpty()) &&
        formula!!.conditionOperands.all {
            it is Formula.Operand.Const || it is Formula.Operand.Line || it is Formula.Operand.Known && offTheBars(it.fact) ||
                it is Formula.Operand.Of && it.series in Formula.TODAY_ONLY
        }

    /** A typed condition on prices speaks of the latest session, so an older last bar is not judged by it. */
    val wantsLatest: Boolean get() = formula != null && !needsAccounts

    val isPipe: Boolean get() = steps.size > 1

    /** The first step with an opinion decides; all-neutral reads as neutral. */
    val side: ScanSide get() = steps.firstOrNull { it.side != ScanSide.NEUTRAL }?.side ?: bias

    val minBars: Int get() = maxOf(steps.maxOfOrNull { it.minBars } ?: 1, formula?.let { Formula.minBars(it.root) } ?: 1)

    val isEmpty: Boolean get() = steps.isEmpty() && formula == null && unreadable == null

    val description: String
        get() {
            val pipe = if (isPipe) steps.joinToString(" → ") { it.label } else steps.firstOrNull()?.blurb.orEmpty()
            val typed = unreadable?.let { "Can't be read: $it" } ?: formula?.let(Formula::format) ?: return pipe
            return if (steps.isEmpty()) typed else "$pipe → $typed"
        }

    companion object {
        const val CUSTOM_PREFIX = "custom:"
        const val PIPE_PREFIX = "pipe:"
        const val SCREEN_PREFIX = "screen:"
        const val MOVE_PREFIX = "move:"

        fun single(scan: Scan) = ScanRule(scan.name, scan.label, listOf(scan))

        /**
         * Ready-made pipes, after PKScreener's predefined ones that fit daily bars.
         *
         * Its intraday and fundamental pipes are left out: this runs on the daily bars the
         * phone holds, with no order book and no shareholding data.
         */
        val PRESETS: List<ScanRule> = listOf(
            ScanRule("${PIPE_PREFIX}volume-breakout", "Volume breakout", listOf(Scan.VOLUME_SURGE, Scan.BREAKOUT)),
            ScanRule("${PIPE_PREFIX}trend-momentum", "Trend + momentum", listOf(Scan.UPTREND, Scan.MOMENTUM)),
            ScanRule("${PIPE_PREFIX}coiled", "Coiled spring", listOf(Scan.CONSOLIDATING, Scan.NR7)),
            ScanRule("${PIPE_PREFIX}vcp-trend", "VCP in an uptrend", listOf(Scan.UPTREND, Scan.VCP)),
            ScanRule("${PIPE_PREFIX}squeeze-trend", "Squeeze in an uptrend", listOf(Scan.UPTREND, Scan.SQUEEZE_FIRED)),
            ScanRule("${PIPE_PREFIX}high-volume", "52-week high on volume", listOf(Scan.YEAR_HIGH, Scan.VOLUME_SURGE)),
        )

        private fun screen(id: String, name: String, note: String, formula: String) =
            ScanRule("$SCREEN_PREFIX$id", name, emptyList(), formula = (Formula.parse(formula) as Formula.Parsed.Ok).query, bias = ScanSide.BULL, note = note)

        /** Screens on several years or quarters of the accounts. No golden crossover: [Scan.GOLDEN_CROSS] is that already. */
        val RECORD_SCREENS: List<ScanRule> = listOf(
            screen("coffee-can", "Coffee Can", "Sales up over 10% last year and over 10% a year for ten years, return on equity over 15%, return on capital averaging over 15% for ten years, and market value over ₹1,000 crore.", "growth(sales, 1) > 10 and growth(sales, 10) > 10 and roe > 15 and avg(roce, 10) > 15 and mcap > 1000 sort by avg(roce, 10)"),
            screen("ten-year-earnings", "Low on 10-year earnings", "Market value under 15 times the ten-year average profit, which must not be a loss, over 20% of profit paid as dividends on average for three years, debt under 0.2 times shareholders' money, and return on capital averaging over 20% for seven years.", "avg(profit, 10) > 0 and mcap / avg(profit, 10) < 15 and avg(payout, 3) > 20 and debtequity < 0.2 and avg(roce, 7) > 20 sort by mcap / avg(profit, 10) asc"),
            screen("quarterly-growers", "Quarterly growers", "Net profit rose in each of the newest three quarters on the company's page, and the quarter before them must be a profit. The newest can be up to nine months old.", "quarterly(profit) > ago(quarterly(profit), 1) and ago(quarterly(profit), 1) > ago(quarterly(profit), 2) and ago(quarterly(profit), 2) > ago(quarterly(profit), 3) and ago(quarterly(profit), 3) > 0 sort by growth(quarterly(profit), 3)"),
            screen("fii-buying", "FII buying", "Foreign institutions' share rose by more than 1 point, from under 5%, between the newest two quarters on the company's page. The newest can be up to nine months old.", "quarterly(fii) - ago(quarterly(fii), 1) > 1 and ago(quarterly(fii), 1) < 5 sort by quarterly(fii) - ago(quarterly(fii), 1)"),
            screen("returns-price", "High returns, low price", "Return on capital over 25%, last year's profit before interest and tax over 15% of market value plus debt, and book value above zero. Unlike the Magic Formula, it uses return on capital employed, does not take cash off the price and has no minimum size.", "roce > 25 and (pbt + interest) / (mcap + debt) * 100 > 15 and pb > 0 sort by roce"),
            screen("growth-per-share", "Growth kept per share", "Sales up over 10% a year and return on capital averaging over 10% for ten years, profit per share growing at most 1 point a year slower than total profit, and market value over ₹100 crore. It compares profit per share with total profit, where Growth without dilution counts the shares.", "growth(sales, 10) > 10 and avg(roce, 10) > 10 and growth(eps, 10) >= growth(profit, 10) - 1 and mcap > 100 sort by growth(eps, 10)"),
            screen("less-debt", "Less debt, more assets", "Debt lower than three years ago, and fixed assets more than 20% above a year ago.", "debt < ago(debt, 3) and fixedassets > 1.2 * ago(fixedassets, 1) sort by fixedassets / ago(fixedassets, 1)"),
        )

        /** Questions about the business, not only the price. Kept out of [BUILT_IN]: each needs every company's accounts, so only the one chosen runs. */
        val SCREENS: List<ScanRule> = listOf(
            screen("debt-free", "Debt-free and growing", "Almost no borrowing, with sales and profit up more than 10% a year for three years.", "debtequity < 0.1 and salesgrowth > 10 and profitgrowth > 10 and roce > 15 sort by profitgrowth"),
            screen("quality-price", "Quality at a fair price", "High returns, little debt, and a price below our fair value.", "roe > 18 and roce > 18 and debtequity < 0.5 and margin > 0 sort by margin"),
            screen("cash", "Real cash earners", "Most of the profit arrives as cash, with money left after investing.", "cashprofit > 90 and fcf > 0 and roce > 20 sort by roce"),
            screen("dividends", "Steady dividends", "Pays more than 2.5% a year out of growing profit, without paying out all of it.", "divyield > 2.5 and payout < 80 and profitgrowth > 0 and debtequity < 0.5 sort by divyield"),
            screen("cheap-sector", "Cheaper than its sector", "A P/E at least a fifth below its sector's middle, with good returns and spare cash.", "pe < 0.8 * sectorpe and roe > 15 and fcf > 0 sort by roe"),
            screen("picking-up", "Profits picking up", "Last quarter's (or half year's) sales up over 15% and profit up over 25% on a year ago.", "salesyoy > 15 and profityoy > 25 and opm > 10 sort by profityoy"),
            screen("owner-run", "Owner-run and growing", "Promoters hold more than half, and sales and profit grow over 15% a year.", "promoter > 50 and salesgrowth > 15 and profitgrowth > 15 and debtequity < 1 sort by profitgrowth"),
            screen("leaders", "Strong business, strong share", "Good returns and growth, and the share is beating most others.", "roce > 18 and profitgrowth > 10 and rs > 75 and close > sma(200) sort by rs"),
            screen("dip", "Good company on a dip", "A sound business in a long uptrend whose share has fallen back lately.", "roce > 18 and debtequity < 0.5 and close > sma(200) and rsi(14) < 45 sort by roce"),
        ) + RECORD_SCREENS

        private fun move(id: String, name: String, bias: ScanSide, formula: String, note: String) =
            ScanRule("$MOVE_PREFIX$id", name, emptyList(), formula = (Formula.parse(formula) as Formula.Parsed.Ok).query, bias = bias, note = note)

        private fun rose(id: String, name: String, formula: String, note: String) = move(id, name, ScanSide.BULL, formula, note)

        private fun fell(id: String, name: String, formula: String, note: String) = move(id, name, ScanSide.BEAR, formula, note)

        /**
         * Stocks that rose or fell a lot, biggest first. Kept out of [BUILT_IN], which the buy score and
         * rankings count: these say a stock has moved, not that it is set up.
         */
        val MOVES: List<ScanRule> = listOf(
            rose("rose-1d", "Rose in 1 day", "change > 5 sort by change", "Up more than 5% on the latest session."),
            rose("rose-1w", "Rose in 1 week", "ret(5) > 10 sort by ret(5)", "Up more than 10% over 5 sessions."),
            rose("rose-1m", "Rose in 1 month", "ret(21) > 20 sort by ret(21)", "Up more than 20% over 21 sessions."),
            rose("rose-3m", "Rose in 3 months", "ret(63) > 30 sort by ret(63)", "Up more than 30% over 63 sessions."),
            rose("rose-unusual", "Unusual rise today", "unusual(20) > 3 sort by unusual(20)", "Rose more than 3 times as much as it usually moves in a day."),
            rose("beat-nifty", "Beating the Nifty", "lead > 15 sort by lead", "More than 15 points ahead of the Nifty, blended over 3, 6 and 12 months. A stock with a shorter price history is compared over only the periods it covers."),
            rose("above-50d", "Far above 50-day average", "fromsma(50) > 15 sort by fromsma(50)", "More than 15% above its 50-day average."),
            rose("up-days", "Up days in a row", "streak(change > 0) >= 4 sort by streak(change > 0)", "Closed higher 4 or more sessions running."),
            fell("fell-1d", "Fell in 1 day", "change < -5 sort by change asc", "Down more than 5% on the latest session."),
            fell("fell-1w", "Fell in 1 week", "ret(5) < -10 sort by ret(5) asc", "Down more than 10% over 5 sessions."),
            fell("fell-1m", "Fell in 1 month", "ret(21) < -20 sort by ret(21) asc", "Down more than 20% over 21 sessions."),
            fell("fell-3m", "Fell in 3 months", "ret(63) < -30 sort by ret(63) asc", "Down more than 30% over 63 sessions."),
            fell("fell-unusual", "Unusual fall today", "unusual(20) < -3 sort by unusual(20) asc", "Fell more than 3 times as much as it usually moves in a day."),
            fell("lag-nifty", "Lagging the Nifty", "lead < -15 sort by lead asc", "More than 15 points behind the Nifty, blended over 3, 6 and 12 months. A stock with a shorter price history is compared over only the periods it covers."),
            fell("below-50d", "Far below 50-day average", "fromsma(50) < -15 sort by fromsma(50) asc", "More than 15% below its 50-day average."),
            fell("down-days", "Down days in a row", "streak(change < 0) >= 4 sort by streak(change < 0)", "Closed lower 4 or more sessions running."),
            // The ago() only asks for about a year of history (240 sessions): a "year's high" over less says nothing.
            fell("off-high", "Far off 52-week high", "from52h < -30 and ago(close, 240) > 0 sort by from52h asc", "More than 30% below its highest price of the past year. A stock with under a year of history is not judged."),
        )

        /** Pipes first — they are the sharper question — then every single scan. */
        val BUILT_IN: List<ScanRule> = PRESETS + Scan.entries.map(::single)
    }
}

/** A symbol a rule fired for on its newest bar. */
data class ScanHit(
    val symbol: String,
    val rule: ScanRule,
    /** Sessions running the rule has held, today included; 1 is a fresh entry. */
    val streak: Int,
    val close: Double,
    val changePercent: Double?,
    val barMillis: Long,
    /** What the rule's "sort by" came to for this stock. */
    val sortValue: Double? = null,
    /** A fall it rests on may have been a bonus: the list of those does not cover that day. */
    val bonusUnchecked: Boolean = false,
) {
    val fresh: Boolean get() = streak == 1

    /** The figure the list is ordered by, in words; null when there is none or the row already shows it. */
    val figure: String?
        get() {
            val by = rule.formula?.sort ?: return null
            val v = sortValue ?: return null
            fun say(format: String, vararg args: Any) = String.format(Locale.US, format, *args)
            val plain = by is Formula.Operand.Of && by.factor == 1.0 && by.back == 0 && by.frame == Timeframe.DAY
            return when {
                by is Formula.Operand.Count && by.streak && by.factor == 1.0 -> say("%.0f sessions running", v)
                by == Formula.Operand.Known(Formula.Fact.LEAD) -> say("%+.1f points against the Nifty", v)
                !plain -> say("%s: %,.2f", Formula.format(by), v)
                else -> when ((by as Formula.Operand.Of).series) {
                    Formula.Series.CHANGE -> null
                    Formula.Series.RETURN -> say("%+.1f%% in %d sessions", v, by.period!!)
                    Formula.Series.UNUSUAL -> say("%+.1f× its usual daily move", v)
                    Formula.Series.FROM_SMA -> say("%+.1f%% from its %d-day average", v, by.period!!)
                    Formula.Series.FROM_HIGH -> say("%+.1f%% from its 52-week high", v)
                    else -> say("%s: %,.2f", Formula.format(by), v)
                }
            }
        }
}

/** How a rule's past signals went, at one horizon. */
data class ForwardStats(
    /** Sessions after the signal. */
    val horizon: Int,
    val signals: Int,
    val averagePercent: Double,
    val medianPercent: Double,
    /** Share of signals that moved the rule's way: up for bullish and neutral, down for bearish. */
    val hitRate: Double,
)

data class Backtest(
    val rule: ScanRule,
    /** Fresh entries found across the history held. */
    val signals: Int,
    val symbols: Int,
    val stats: List<ForwardStats>,
) {
    fun at(horizon: Int): ForwardStats? = stats.firstOrNull { it.horizon == horizon }
}

object ScanEngine {

    /** The horizons PKScreener reports its backtests at, in sessions. */
    val HORIZONS: List<Int> = listOf(1, 2, 3, 5, 10, 22)

    /** Longest streak counted; past this "for months" is all a reader needs. */
    const val MAX_STREAK = 99

    /** Whether every step of [rule] held on bar [i]. */
    fun fires(rule: ScanRule, input: ScanInput, i: Int): Boolean = judge(rule, input, i) == true

    /** Null when a part that decides it is unknown. */
    private fun judge(rule: ScanRule, input: ScanInput, i: Int): Boolean? {
        if (rule.isEmpty || rule.unreadable != null || i < 0 || i >= input.size) return false
        if (i < rule.minBars - 1) return false
        var unknown = false
        for (step in rule.steps) if (input.crosses(i - step.compares, i)) unknown = true else if (!step.at(input, i)) return false
        val typed = if (rule.formula == null) true else Formula.judge(rule.formula, input, i)
        return if (typed == false) false else if (unknown) null else typed
    }

    /**
     * Whether [rule] holds for one stock in [session], for an alert: null when that is not known, which
     * covers a missing figure, too short a history, a move that may have been a bonus and prices, a lead
     * over the Nifty or delivery figures of another session. With [undatedOut] a stock that cannot be judged
     * only because no results date is known for it does not match, so that one announced later is new.
     */
    fun answer(
        rule: ScanRule,
        candles: List<Candle>,
        session: LocalDate,
        facts: Map<Formula.Fact, Double> = emptyMap(),
        gaps: EventGaps = EventGaps.NONE,
        undatedOut: Boolean = false,
    ): Boolean? {
        val bar = candles.lastOrNull() ?: return null
        if (rule.isEmpty || rule.unreadable != null || candles.size < rule.minBars) return null
        if (Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() != session) return null
        val dated = facts as? DatedFacts
        // The file before is close enough for a list on screen, not for calling a stock new.
        if (rule.formula?.uses(Formula.Series.DELIVERY) == true && session !in dated?.data?.published.orEmpty()) return null
        val leadEnd = dated?.leadSpans?.get(bar.openTimeMillis)?.last
        if (leadEnd != null && leadEnd < bar.openTimeMillis && rule.formula?.facts.orEmpty().any { it in ScanResults.STRENGTH_FACTS }) return null
        val last = candles.lastIndex
        if (last in gaps.doubtful) return null
        fun judged(breaks: Set<Int>): Boolean? {
            val input = ScanInput(candles, facts, breaks)
            return judge(rule, input, last) ?: if (undatedOut && onlyUndated(rule, input, last)) false else null
        }
        val said = judged(gaps.known.keys)
        if (gaps.doubtful.isNotEmpty() && said != judged(gaps.known.keys + gaps.doubtful)) return null
        return said
    }

    /** Whether all that keeps [rule] from being judged is a results date that is not known. */
    private fun onlyUndated(rule: ScanRule, input: ScanInput, i: Int): Boolean {
        val query = rule.formula ?: return false
        val missing = Formula.DATE_FACTS - input.facts.keys
        if (query.facts.none { it in missing }) return false
        return listOf(true, false).all { judge(rule.copy(formula = Formula.Query(assuming(query.root, missing, input, i, it))), input, i) != null }
    }

    /** [n] with each condition that lacks only facts of [missing] taken to [hold] or not. */
    private fun assuming(n: Formula.Node, missing: Set<Formula.Fact>, s: ScanInput, i: Int, hold: Boolean): Formula.Node = when (n) {
        is Formula.Node.Test -> {
            val (undated, others) = Formula.Query(n).conditionOperands.partition { it is Formula.Operand.Known && it.fact in missing }
            val zero = Formula.Operand.Const(0.0)
            if (undated.isEmpty() || others.any { Formula.value(it, s, i) == null }) n
            else Formula.Node.Test(Formula.Condition(zero, if (hold) Formula.Op.GE else Formula.Op.LT, zero))
        }
        is Formula.Node.All -> Formula.Node.All(n.parts.map { assuming(it, missing, s, i, hold) })
        is Formula.Node.Either -> Formula.Node.Either(n.parts.map { assuming(it, missing, s, i, hold) })
        is Formula.Node.Not -> Formula.Node.Not(assuming(n.part, missing, s, i, hold))
        // within() cannot hold a results date.
        is Formula.Node.Within, is Formula.Node.Member -> n
    }

    /** Each part of [rule] on the newest bar, so a reader can see what kept a stock off the list. */
    fun explain(rule: ScanRule, input: ScanInput): List<Formula.Reading> {
        if (rule.unreadable != null) return emptyList()
        val i = input.size - 1
        return rule.steps.map { Formula.Reading(it.label, if (i < it.minBars - 1 || input.crosses(i - it.compares, i)) null else it.at(input, i), it.blurb) } +
            rule.formula?.let { Formula.explain(it, input, i) }.orEmpty()
    }

    /** Sessions in a row, ending at bar [end], that [rule] has fired. */
    fun streak(rule: ScanRule, input: ScanInput, end: Int = input.size - 1): Int {
        var n = 0
        var i = end
        while (i >= 0 && n < MAX_STREAK && fires(rule, input, i)) {
            n++
            i--
        }
        return n
    }

    /**
     * Every rule that fired on the newest bar for one symbol.
     *
     * @param newerThanMillis ignore a series whose newest bar is older than this — a name
     *   whose history stopped topping up last month would otherwise report last month's
     *   breakout as today's.
     */
    fun run(
        symbol: String,
        candles: List<Candle>,
        rules: List<ScanRule>,
        newerThanMillis: Long = Long.MIN_VALUE,
        facts: Map<Formula.Fact, Double> = emptyMap(),
        gaps: EventGaps = EventGaps.NONE,
    ): List<ScanHit> {
        if (candles.isEmpty() || candles.last().openTimeMillis < newerThanMillis) return emptyList()
        val input = ScanInput(candles, facts, gaps.known.keys)
        // What would still be known if every doubtful move were a bonus.
        val sure = if (gaps.doubtful.isEmpty()) input else ScanInput(candles, facts, gaps.known.keys + gaps.doubtful)
        val last = input.size - 1
        return rules.mapNotNull { rule ->
            if (!fires(rule, input, last)) return@mapNotNull null
            val sort = rule.formula?.sort
            val sortValue = sort?.let { Formula.value(it, input, last) }
            ScanHit(
                symbol = symbol,
                rule = rule,
                streak = streak(rule, input, last),
                close = input.close(last),
                changePercent = input.changePercent(last),
                barMillis = candles[last].openTimeMillis,
                sortValue = sortValue,
                bonusUnchecked = sure !== input &&
                    (last in gaps.doubtful || !fires(rule, sure, last) || sortValue != null && Formula.value(sort, sure, last) == null),
            )
        }
    }

    /** The [rules], by id, that a bonus or the like keeps from being judged on the newest bar; the arguments are those of [run]. */
    fun leftOut(
        symbol: String,
        candles: List<Candle>,
        rules: List<ScanRule>,
        newerThanMillis: Long,
        facts: Map<Formula.Fact, Double>,
        gaps: EventGaps,
    ): Map<String, LeftOut> {
        if (gaps.known.isEmpty() || candles.last().openTimeMillis < newerThanMillis) return emptyMap()
        val input = ScanInput(candles, facts, gaps.known.keys)
        val last = input.size - 1
        val why = LeftOut(symbol, gaps.known.getValue(gaps.known.keys.max()))
        return rules.filter { judge(it, input, last) == null && judge(it, input.unguarded, last) != null }.associate { it.id to why }
    }

    /** One rule's hits in its own order and cut to its "top"; freshest first when it names neither. */
    fun ranked(hits: List<ScanHit>): List<ScanHit> {
        val query = hits.firstOrNull()?.rule?.formula
        val ordered = if (query?.sort == null) {
            hits.sortedWith(compareBy({ it.streak }, { -(it.changePercent ?: 0.0) }))
        } else {
            hits.sortedBy { hit -> hit.sortValue?.let { if (query.ascending) it else -it } ?: Double.MAX_VALUE }
        }
        return query?.top?.let(ordered::take) ?: ordered
    }

    /** Bars where [rule] fired and had not fired the bar before — fresh entries only. */
    fun entries(rule: ScanRule, input: ScanInput): List<Int> {
        val out = ArrayList<Int>()
        var previous = false
        for (i in 0 until input.size) {
            val now = fires(rule, input, i)
            if (now && !previous) out += i
            previous = now
        }
        return out
    }

    /**
     * How [rule]'s past entries went, across every series given.
     *
     * Fresh entries only, the way a list that announces new names would have shown them: a
     * breakout that held for six sessions is one signal, not six overlapping ones. Close
     * to close from the signal bar, so it is what someone acting at that close would have
     * seen. A horizon counts only the signals with that many sessions after them.
     */
    fun backtest(
        rule: ScanRule,
        series: Map<String, List<Candle>>,
        horizons: List<Int> = HORIZONS,
        /** Called between stocks, so that a long run can be stopped. */
        checkpoint: () -> Unit = {},
    ): Backtest {
        val returns = horizons.associateWith { ArrayList<Double>() }
        var signals = 0
        var symbols = 0
        for ((_, candles) in series) {
            checkpoint()
            if (candles.size < rule.minBars) continue
            val input = ScanInput(candles)
            val found = entries(rule, input)
            if (found.isEmpty()) continue
            symbols++
            signals += found.size
            for (i in found) {
                val base = input.close(i)
                if (base <= 0.0) continue
                for (h in horizons) {
                    val j = i + h
                    if (j >= input.size) continue
                    returns.getValue(h) += (input.close(j) - base) / base * 100.0
                }
            }
        }
        val bearish = rule.side == ScanSide.BEAR
        val stats = horizons.mapNotNull { h ->
            val values = returns.getValue(h)
            if (values.isEmpty()) return@mapNotNull null
            val sorted = values.sorted()
            val median = if (sorted.size % 2 == 1) {
                sorted[sorted.size / 2]
            } else {
                (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
            }
            val right = values.count { if (bearish) it < 0.0 else it > 0.0 }
            ForwardStats(
                horizon = h,
                signals = values.size,
                averagePercent = values.average(),
                medianPercent = median,
                hitRate = right.toDouble() / values.size,
            )
        }
        return Backtest(rule, signals, symbols, stats)
    }

    /**
     * A reader's pipes, stored as `id|name|STEP,STEP|formula|BIAS` lines.
     *
     * Plain text so a backup can carry it without a schema. Unknown step names are dropped
     * and a pipe left with nothing is dropped with them: a scan renamed in a later build
     * should cost that step, not the reader's whole list. Older lines have three fields.
     */
    fun decodeCustom(raw: String?): List<ScanRule> =
        raw.orEmpty().lineSequence().mapNotNull { line ->
            val parts = line.split('|')
            if (parts.size < 3) return@mapNotNull null
            val id = parts[0].trim().takeIf { it.startsWith(ScanRule.CUSTOM_PREFIX) } ?: return@mapNotNull null
            val name = parts[1].trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val steps = parts[2].split(',').mapNotNull { Scan.parse(it.trim()) }.distinct()
            val text = parts.getOrNull(3)?.takeIf { it.isNotBlank() }
            val formula = text?.let { (Formula.parse(it) as? Formula.Parsed.Ok)?.query }
            val bias = ScanSide.entries.firstOrNull { it.name == parts.getOrNull(4)?.trim() } ?: ScanSide.NEUTRAL
            val rule = ScanRule(id, name, steps, custom = true, formula = formula, bias = bias, unreadable = text.takeIf { formula == null })
            if (rule.isEmpty) null else rule
        }.toList()

    fun encodeCustom(rules: List<ScanRule>): String =
        rules.filter { it.custom }.joinToString("\n") { rule ->
            "${rule.id}|${rule.name.replace('|', '/').replace('\n', ' ').trim()}|${rule.steps.joinToString(",") { it.name }}" +
                "|${rule.unreadable ?: rule.formula?.let(Formula::format).orEmpty()}|${rule.bias.name}"
        }
}
