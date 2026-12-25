package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.plan.PaperCosts
import com.abhinavxt.newsforge.core.plan.StrategyRecord
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Backtester
import com.abhinavxt.newsforge.core.strategy.Exits
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.WalkForward
import com.abhinavxt.newsforge.core.strategy.Watched
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlin.random.Random

/** Settings are chosen on the sessions from [trainFrom] up to [testFrom], and tried on [testFrom] to [testTo]. Epoch days. */
data class Window(val trainFrom: Long, val testFrom: Long, val testTo: Long)

/**
 * One strategy's best settings for each window, and for the latest year ([now]); null where no
 * setting traded. One of these is a unit of learning that can be saved and picked up again;
 * [key] says what it was tuned on, see [AutoLearner.fits].
 */
data class Tuned(val strategy: Strategy, val perWindow: List<List<Double>?>, val now: List<Double>?, val key: String = "") {

    fun encode(): String {
        val body = buildString {
            append("tuned=1\n").append(strategy.name).append('\n').append(key).append('\n')
            (perWindow + listOf(now)).forEach { append(it?.joinToString(",").orEmpty()).append('\n') }
        }
        return body + END + body.hashCode()
    }

    companion object {
        private const val END = "end="

        /** Null for text that is damaged or cut short, so the unit is worked out again. */
        fun decode(raw: String?): Tuned? = runCatching {
            val body = raw!!.substringBeforeLast(END)
            require(raw == body + END + body.hashCode())
            val lines = body.removeSuffix("\n").split('\n')
            require(lines[0] == "tuned=1")
            val strategy = Strategy.valueOf(lines[1])
            val settings = lines.drop(3).map { line ->
                if (line.isEmpty()) null else line.split(',').map(String::toDouble)
                    .also { require(it.size == strategy.params.size && strategy.problem(it) == null) }
            }
            Tuned(strategy, settings.dropLast(1), settings.last(), lines[2])
        }.getOrNull()
    }
}

/** What judging came to. */
sealed interface Judgement {
    data class Done(val report: LearnReport) : Judgement

    /** Nothing is wrong that waiting will not mend: tune [retune] again, or wait for the prices [why] names. */
    data class NotYet(val why: String, val retune: Set<Strategy> = emptySet()) : Judgement
}

/**
 * Tests the strategies on past prices and says which to trade. A strategy's settings are chosen on
 * a year and then traded, by [AutoTrader] itself, on the sessions that followed; only those
 * results are judged.
 *
 * Every series passed in must already be restated for splits and bonuses, and must end at the last
 * session the live trader has worked through: what is learned here never sees a later bar.
 */
object AutoLearner {
    /** Sessions that only warm the averages up. */
    const val WARM_UP = 200
    const val MAX_PICKS = 3
    /** The highest luck chance, in per cent, that still passes. */
    const val LUCK_LIMIT = 10.0
    /** A verdict with this reason has no settings to trade today, so it is not even a trial. */
    const val NO_SETTING = "No setting traded in the latest year"
    const val NO_HISTORY = "Not enough price history to test"
    /** How stale an index close may be and still stand for a day. */
    private const val INDEX_GAP = 7

    /** Whole test windows only, ending on the latest session so the newest prices are tested. */
    fun windows(sessions: List<Long>): List<Window> {
        val n = ((sessions.size - WARM_UP - WalkForward.TRAIN) / WalkForward.TEST).coerceAtLeast(0)
        val first = sessions.size - n * WalkForward.TEST - WalkForward.TRAIN
        return List(n) {
            val from = first + it * WalkForward.TEST
            val split = from + WalkForward.TRAIN
            Window(sessions[from], sessions[split], sessions[split + WalkForward.TEST - 1])
        }
    }

    /** What tuning assumes a trade costs: a delivery trade of the size the settings lead to. */
    fun exits(settings: AutoSettings): Exits {
        val position = settings.money * minOf(1.0, settings.riskPercent / AutoTrader.STOP_PERCENT)
        return Exits(stopPercent = AutoTrader.STOP_PERCENT, costBps = PaperCosts.sideBps(position), nextOpen = true)
    }

    /** A mark of everything a unit is tuned on: every stock and bar, the windows, the exits and their cost. */
    fun key(market: Market, windows: List<Window>, exits: Exits): String {
        require(exits.allowed == null) { "A market filter cannot be told apart from another" }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("$exits $windows".toByteArray())
        val bytes = ByteBuffer.allocate(6 * Long.SIZE_BYTES)
        for (symbol in market.symbols) {
            digest.update("\n$symbol\n".toByteArray())
            for (c in market.bars(symbol)) {
                bytes.clear()
                bytes.putLong(c.openTimeMillis).putDouble(c.open).putDouble(c.high).putDouble(c.low).putDouble(c.close).putDouble(c.volume)
                digest.update(bytes.array())
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Whether [unit] was tuned on exactly these inputs; if not it is to be tuned again. */
    fun fits(unit: Tuned, market: Market, windows: List<Window>, exits: Exits): Boolean =
        unit.perWindow.size == windows.size && unit.key == key(market, windows, exits)

    /**
     * For each window, the setting with the best Sharpe in its training sessions, over all the
     * stocks together. Each setting is run once over the whole history: the rules are causal, so
     * what it did by a date does not depend on what came after.
     */
    fun tune(strategy: Strategy, series: Map<String, List<Candle>>, windows: List<Window>, exits: Exits): Tuned {
        val market = Market(series)
        val sessions = market.sessions
        val stocks = market.symbols.map(market::bars).filter { it.size > 1 }
        val at = stocks.map { bars -> IntArray(bars.size) { sessions.binarySearch(ScanDigest.dayOf(bars[it].openTimeMillis)) } }
        val spans = windows.map { sessions.binarySearch(it.trainFrom) until sessions.binarySearch(it.testFrom) } +
            listOf(if (sessions.size < WalkForward.TRAIN) IntRange.EMPTY else sessions.size - WalkForward.TRAIN until sessions.size)
        val best = arrayOfNulls<List<Double>>(spans.size)
        val top = DoubleArray(spans.size) { Double.NEGATIVE_INFINITY }
        for (params in WalkForward.tries(strategy, strategy.defaults)) {
            val sum = DoubleArray(sessions.size)
            val count = IntArray(sessions.size)
            stocks.forEachIndexed { s, bars ->
                Backtester.simulate(bars, strategy.positions(bars, params), exits).returns.forEachIndexed { i, r ->
                    val day = at[s][i + 1]
                    if (day >= 0) {
                        sum[day] += r
                        count[day]++
                    }
                }
            }
            val average = List(sessions.size) { if (count[it] == 0) 0.0 else sum[it] / count[it] }
            spans.forEachIndexed { w, span ->
                if (span.isEmpty()) return@forEachIndexed
                val returns = average.subList(span.first, span.last + 1)
                val sharpe = Backtester.stats(returns.runningFold(1.0) { a, r -> a * (1 + r) }, returns, emptyList()).sharpe ?: return@forEachIndexed
                if (sharpe > top[w]) {
                    top[w] = sharpe
                    best[w] = params
                }
            }
        }
        return Tuned(strategy, best.dropLast(1), best.last(), key(market, windows, exits))
    }

    /**
     * The test windows as one pot, each window's setting buying only inside it, and a trade leaving
     * by the setting it was bought with. The pause, the drop rule and the lapse are off (limit 100%,
     * no test or report to compare with): they would hide the fall being measured.
     */
    fun replay(tuned: Tuned, market: Market, windows: List<Window>, settings: AutoSettings): AutoState {
        require(tuned.perWindow.size == windows.size) { "Tuned on other windows" }
        val before = windows.firstOrNull()?.let { market.sessions[market.sessions.binarySearch(it.testFrom) - 1] } ?: 0L
        var state = AutoState.start(settings.copy(pauseFall = 100.0), market.symbols, after = before)
        windows.forEachIndexed { w, window ->
            val picks = listOfNotNull(tuned.perWindow[w]?.let { Judged(Watched(tuned.strategy, it), null, null) })
            state = state.copy(picks = picks)
            for (day in market.sessions) if (day in window.testFrom..window.testTo) state = AutoTrader.step(state, market, day)
        }
        return state
    }

    /**
     * The chance, in per cent, that the best of all these tries would look as good as each one by
     * luck. Every series is centred on zero and resampled in blocks, the same blocks for all, and
     * each is compared with the highest t-value any of them reached in that resample.
     */
    fun luck(excess: Map<Strategy, DoubleArray>, runs: Int = 1_000, block: Int = 10, seed: Int = 7): Map<Strategy, Double> {
        val n = excess.values.firstOrNull()?.size ?: 0
        require(excess.values.all { it.size == n }) { "Series must cover the same days" }
        if (n < 2) return excess.mapValues { 100.0 }
        val centred = excess.values.map { x -> x.average().let { mean -> DoubleArray(n) { x[it] - mean } } }
        val random = Random(seed)
        val pick = IntArray(n)
        val sample = DoubleArray(n)
        val best = DoubleArray(runs) {
            var i = 0
            while (i < n) {
                val start = random.nextInt(n)
                var k = 0
                while (k < block && i < n) pick[i++] = (start + k++) % n
            }
            centred.maxOf { x ->
                for (j in 0 until n) sample[j] = x[pick[j]]
                tValue(sample)
            }
        }
        return excess.mapValues { (_, x) -> tValue(x).let { seen -> best.count { it >= seen } * 100.0 / runs } }
    }

    /** The mean in units of its standard error. A series with no spread is certain, unless it is all nothing. */
    private fun tValue(x: DoubleArray): Double {
        val mean = x.average()
        var squares = 0.0
        for (v in x) squares += (v - mean) * (v - mean)
        val error = sqrt(squares / (x.size - 1) / x.size)
        return when {
            error > 1e-12 -> mean / error
            mean > 1e-12 -> Double.POSITIVE_INFINITY
            mean < -1e-12 -> Double.NEGATIVE_INFINITY
            else -> 0.0
        }
    }

    /**
     * A verdict on every strategy, from its replay. [index] is the Nifty's close by epoch day and
     * must reach the end of the test. Every strategy's unit must fit these inputs, with
     * [exits] of [settings]. [Tested.worstFall] is a positive per cent. Only strategies with enough
     * trades to pass take part in [luck]; the others are given 100%.
     *
     * @param runs how many times this trader has learned, this one included.
     */
    fun judge(tuned: List<Tuned>, market: Market, windows: List<Window>, index: Map<Long, Double>, settings: AutoSettings, runs: Int = 1): Judgement {
        val key = key(market, windows, exits(settings))
        val units = tuned.filter { it.key == key && it.perWindow.size == windows.size }.associateBy { it.strategy }
        // A missing strategy would make the luck of the others look smaller.
        val retune = Strategy.entries.filterNot { it in units }.toSet()
        if (retune.isNotEmpty()) return Judgement.NotYet("${retune.size} strategies are still to be tested", retune)
        val ordered = Strategy.entries.map(units::getValue)
        val through = market.sessions.lastOrNull() ?: 0L
        if (windows.isEmpty()) {
            val verdicts = ordered.map { Judged(Watched(it.strategy, it.now ?: it.strategy.defaults), null, NO_HISTORY) }
            return Judgement.Done(LearnReport(through, through, verdicts, runs))
        }
        val start = market.sessions[market.sessions.binarySearch(windows.first().testFrom) - 1]
        val end = windows.last().testTo
        fun indexAt(day: Long): Double? = (day downTo day - INDEX_GAP).firstNotNullOfOrNull { index[it] }
        val indexFrom = indexAt(start)
        // A close from a few days back stands for a holiday, not for days that have yet to arrive.
        val indexTo = indexAt(end).takeIf { index.keys.any { it >= end } }
        if (indexFrom == null || indexTo == null) {
            return Judgement.NotYet("Waiting for the Nifty's prices from ${AutoPage.date(start)} to ${AutoPage.date(end)}")
        }
        val indexPercent = (indexTo / indexFrom - 1) * 100

        val books = ordered.associate { it.strategy to replay(it, market, windows, settings) }
        val days = books.values.first().days.map { it.day }
        val hold = DoubleArray(days.size) { i ->
            market.symbols.mapNotNull { symbol ->
                val now = market.bar(symbol, days[i])?.close ?: return@mapNotNull null
                val last = market.lastBarDay(symbol, days[i] - 1)?.let { market.bar(symbol, it)!!.close } ?: return@mapNotNull null
                if (last > 0 && now > 0) now / last - 1 else null
            }.average().takeUnless { it.isNaN() } ?: 0.0
        }
        fun values(book: AutoState) = listOf(settings.money) + book.days.map { it.value }
        val excess = books.mapValues { (_, book) ->
            val values = values(book)
            // Its average share in the market, so that only its timing and choice of stocks count.
            val share = book.days.map { it.invested / it.value }.average()
            DoubleArray(days.size) { values[it + 1] / values[it] - 1 - share * hold[it] }
        }
        // One that cannot pass must not raise the bar for those that can: a single trade gives wild t-values.
        val closed = books.mapValues { (_, book) -> book.trades.mapNotNull(AutoTrader::percent) }
        val luck = luck(excess.filterKeys { closed.getValue(it).size >= StrategyRecord.ENOUGH })

        val verdicts = ordered.map { unit ->
            val book = books.getValue(unit.strategy)
            val values = values(book)
            val percents = closed.getValue(unit.strategy)
            val average = AutoTrader.record(book, trial = false)?.averagePercent ?: 0.0
            val tested = Tested(
                totalPercent = (values.last() / settings.money - 1) * 100,
                indexPercent = indexPercent,
                worstFall = 0.0 - Backtester.drawdown(values).first,
                trades = percents.size,
                averagePercent = average,
                spreadPercent = if (percents.isEmpty()) 0.0 else sqrt(percents.sumOf { (it - average) * (it - average) } / percents.size),
                luckPercent = luck[unit.strategy] ?: 100.0,
            )
            val failed = if (unit.now == null) NO_SETTING else failure(tested, settings)
            Judged(Watched(unit.strategy, unit.now ?: unit.strategy.defaults), tested, failed)
        }
        return Judgement.Done(LearnReport(through, windows.first().testFrom, verdicts, runs))
    }

    /** The first check [t] does not pass, in words; null when it passes them all. */
    internal fun failure(t: Tested, settings: AutoSettings): String? {
        return when {
            t.trades < StrategyRecord.ENOUGH -> "Only ${t.trades} trade${if (t.trades == 1) "" else "s"}, too few to judge"
            !(t.totalPercent > 0) -> "Lost money after charges"
            !(t.totalPercent > t.indexPercent) -> apart(t.totalPercent, t.indexPercent)?.let { (made, nifty) -> "Made $made%; the Nifty made $nifty%" }
                ?: "Made ${shown(t.totalPercent, 0)}%, no more than the Nifty"
            !(t.worstFall < settings.pauseFall) -> apart(t.worstFall, settings.pauseFall)?.let { (fell, limit) -> "Fell $fell%, past your $limit% limit" }
                ?: "Fell ${shown(t.worstFall, 0)}%, as far as your limit"
            !(t.luckPercent <= LUCK_LIMIT) -> luckWords(t.luckPercent)
            else -> null
        }
    }

    /** Rounded up, or 10.2% would read as the 10% that passes. */
    internal fun luckWords(percent: Double): String = "${ceil(percent).toInt()}% chance this is luck"

    private fun shown(v: Double, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", v)

    /** Two figures with as few decimals as tell them apart; null when they are the same figure. */
    private fun apart(a: Double, b: Double): Pair<String, String>? =
        (0..6).asSequence().map { shown(a, it) to shown(b, it) }.firstOrNull { it.first != it.second }

    /**
     * What to trade: up to [MAX_PICKS] that passed, least likely luck first. With none, and [trial]
     * on, the one failure least likely to be luck among those with enough trades to say anything.
     */
    fun picks(report: LearnReport, trial: Boolean): List<Judged> {
        val ranked = report.verdicts.filter { it.tested != null }
            .sortedWith(compareBy<Judged> { it.tested!!.luckPercent }.thenByDescending { it.tested!!.totalPercent })
        val passed = ranked.filter { it.failed == null }.take(MAX_PICKS)
        if (passed.isNotEmpty() || !trial) return passed
        return listOfNotNull(ranked.firstOrNull { it.failed != NO_SETTING && it.tested!!.trades >= StrategyRecord.ENOUGH })
    }
}
