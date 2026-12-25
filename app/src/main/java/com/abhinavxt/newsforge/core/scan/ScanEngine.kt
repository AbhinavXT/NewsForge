package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle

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
) {
    val isPipe: Boolean get() = steps.size > 1

    /** The first step with an opinion decides; all-neutral reads as neutral. */
    val side: ScanSide get() = steps.firstOrNull { it.side != ScanSide.NEUTRAL }?.side ?: bias

    val minBars: Int get() = maxOf(steps.maxOfOrNull { it.minBars } ?: 1, formula?.let { Formula.minBars(it.root) } ?: 1)

    val isEmpty: Boolean get() = steps.isEmpty() && formula == null

    val description: String
        get() {
            val pipe = if (isPipe) steps.joinToString(" → ") { it.label } else steps.firstOrNull()?.blurb.orEmpty()
            if (formula == null) return pipe
            val typed = Formula.format(formula)
            return if (steps.isEmpty()) typed else "$pipe → $typed"
        }

    companion object {
        const val CUSTOM_PREFIX = "custom:"
        const val PIPE_PREFIX = "pipe:"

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
) {
    val fresh: Boolean get() = streak == 1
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
    fun fires(rule: ScanRule, input: ScanInput, i: Int): Boolean {
        if (rule.isEmpty || i < 0 || i >= input.size) return false
        if (i < rule.minBars - 1) return false
        return rule.steps.all { it.at(input, i) } && (rule.formula == null || Formula.holds(rule.formula, input, i))
    }

    /** Each part of [rule] on the newest bar, so a reader can see what kept a stock off the list. */
    fun explain(rule: ScanRule, input: ScanInput): List<Formula.Reading> {
        val i = input.size - 1
        return rule.steps.map { Formula.Reading(it.label, if (i < it.minBars - 1) null else it.at(input, i), it.blurb) } +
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
    ): List<ScanHit> {
        if (candles.isEmpty() || candles.last().openTimeMillis < newerThanMillis) return emptyList()
        val input = ScanInput(candles, facts)
        val last = input.size - 1
        return rules.mapNotNull { rule ->
            if (!fires(rule, input, last)) return@mapNotNull null
            ScanHit(
                symbol = symbol,
                rule = rule,
                streak = streak(rule, input, last),
                close = input.close(last),
                changePercent = input.changePercent(last),
                barMillis = candles[last].openTimeMillis,
                sortValue = rule.formula?.sort?.let { Formula.value(it, input, last) },
            )
        }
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
    ): Backtest {
        val returns = horizons.associateWith { ArrayList<Double>() }
        var signals = 0
        var symbols = 0
        for ((_, candles) in series) {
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
            val formula = parts.getOrNull(3)?.takeIf { it.isNotBlank() }
                ?.let { (Formula.parse(it) as? Formula.Parsed.Ok)?.query }
            val bias = ScanSide.entries.firstOrNull { it.name == parts.getOrNull(4)?.trim() } ?: ScanSide.NEUTRAL
            val rule = ScanRule(id, name, steps, custom = true, formula = formula, bias = bias)
            if (rule.isEmpty) null else rule
        }.toList()

    fun encodeCustom(rules: List<ScanRule>): String =
        rules.filter { it.custom }.joinToString("\n") { rule ->
            "${rule.id}|${rule.name.replace('|', '/').replace('\n', ' ').trim()}|${rule.steps.joinToString(",") { it.name }}" +
                "|${rule.formula?.let(Formula::format).orEmpty()}|${rule.bias.name}"
        }
}
