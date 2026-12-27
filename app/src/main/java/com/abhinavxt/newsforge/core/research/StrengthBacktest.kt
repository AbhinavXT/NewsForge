package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.quote.MarketBreadth
import com.abhinavxt.newsforge.core.quote.SectorBreadth
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanInput
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.tag.Sector
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * How a backtest of the buy-strength score is run.
 *
 * @property holdSessions how long each portfolio is held before it is picked again, and
 *   the horizon the pillar and rule checks are read at.
 * @property costBps one side's cost in basis points: brokerage, STT, stamp duty and
 *   slippage together. Twenty is about what a delivery trade costs a retail account.
 * @property fundamentals today's fundamentals per stock. Used only when given, and then
 *   with look-ahead: a stock's ROE now was not known a year ago. Off by default.
 */
data class BacktestConfig(
    val horizon: Horizon = Horizon.SWING,
    val holdSessions: Int = 10,
    val topN: Int = 5,
    val minScore: Int = 58,
    val costBps: Double = 20.0,
    val entryScore: Int = 66,
    val exitScore: Int = 50,
    val stopAtr: Double = 2.0,
    val maxHoldSessions: Int = 20,
    val minHistory: Int = 120,
    val weights: Map<Pillar, Double>? = null,
    val fundamentals: Map<String, Fundamentals> = emptyMap(),
    val sectors: Map<String, Sector> = emptyMap(),
    /** The Nifty's closes, for the rules that compare a stock with it. */
    val indexCloses: Map<LocalDate, Double> = emptyMap(),
)

/** One replayed score: a stock on a past day, and what it did next. */
class Observation(
    val symbol: String,
    /** Index into [BacktestReport.days]. */
    val day: Int,
    val score: Int,
    val trade: Int?,
    val invest: Int?,
    /** Pillar score per [Pillar.ordinal]; -1 where the pillar had no data. */
    val pillarScores: IntArray,
    val pillarCoverage: DoubleArray,
    /** Each rule that had data, by label, and its points (-1 to +1). */
    val factors: Map<String, Double>,
    /** Close-to-close return per [StrengthBacktest.HORIZONS], per cent; NaN past the data. */
    val forward: DoubleArray,
    /** [forward] less the same day's universe average, per cent. */
    val excess: DoubleArray,
    val close: Double,
    /** Average true range in rupees, for the stop. */
    val atr: Double?,
    val coverage: Double,
) {
    val verdict: Verdict get() = BuyStrengthScorer.verdict(score)
}

/** How one group of observations did at each horizon. */
data class GroupStats(
    val label: String,
    val count: Int,
    /** Per horizon: average return, median, share up, average excess over the universe. */
    val mean: List<Double?>,
    val median: List<Double?>,
    val hitRate: List<Double?>,
    val excess: List<Double?>,
)

/** Rank correlation between a signal and forward returns, day by day. */
data class IcStats(
    val label: String,
    val horizon: Int,
    /** Mean of the daily Spearman correlations. */
    val mean: Double,
    /** Days the correlation was above zero, as a share. */
    val positiveShare: Double,
    /** t-statistic over non-overlapping days only, so long horizons are not flattered. */
    val tStat: Double,
    val days: Int,
)

/** One rule's record: how stocks did when it was clearly for, and clearly against. */
data class RuleStats(
    val label: String,
    val forCount: Int,
    val forExcess: Double?,
    val againstCount: Int,
    val againstExcess: Double?,
) {
    val spread: Double? get() = if (forExcess != null && againstExcess != null) forExcess - againstExcess else null
}

data class CalibrationBucket(
    val from: Int,
    val to: Int,
    val count: Int,
    val mean: Double?,
    val hitRate: Double?,
    val excess: Double?,
)

data class EquityPoint(val day: Int, val strategy: Double, val benchmark: Double, val weakest: Double)

data class PortfolioStats(
    val totalReturn: Double,
    val cagr: Double?,
    val maxDrawdown: Double,
    val sharpe: Double?,
    val volatility: Double?,
    /** Share of days with at least one holding. */
    val exposure: Double,
    val averageHoldings: Double,
    /** Picks that ended their holding period up, as a share. */
    val pickHitRate: Double?,
    val picks: Int,
    val rebalances: Int,
    /** Average one-way turnover per rebalance, 0–1. */
    val turnover: Double,
)

enum class ExitReason(val label: String) { STOP("Stop"), SCORE("Score fell"), TIME("Time"), END("Still open") }

data class SimTrade(
    val symbol: String,
    val entryDay: Int,
    val exitDay: Int,
    val entry: Double,
    val exit: Double,
    val entryScore: Int,
    /** After costs, per cent. */
    val returnPercent: Double,
    val sessions: Int,
    val reason: ExitReason,
)

data class TradeStats(
    val trades: Int,
    val winRate: Double?,
    val averageWin: Double?,
    val averageLoss: Double?,
    val profitFactor: Double?,
    /** Average return per trade after costs, per cent. */
    val expectancy: Double?,
    val averageSessions: Double?,
    val best: SimTrade?,
    val worst: SimTrade?,
)

data class HalfStats(val label: String, val ic: Double?, val spread: Double?, val days: Int)

data class SymbolFit(val symbol: String, val observations: Int, val correlation: Double, val highExcess: Double?)

/** Suggested pillar weights, and whether they beat the shipped ones on days they never saw. */
data class TunedWeights(
    val weights: Map<Pillar, Double>,
    val inSampleIc: Map<Pillar, Double>,
    val outOfSampleIcShipped: Double?,
    val outOfSampleIcTuned: Double?,
    val trainDays: Int,
    val testDays: Int,
) {
    val improves: Boolean
        get() = outOfSampleIcTuned != null && outOfSampleIcShipped != null && outOfSampleIcTuned > outOfSampleIcShipped + 0.005
}

data class BacktestReport(
    val config: BacktestConfig,
    val days: List<LocalDate>,
    val symbols: Int,
    val observations: Int,
    val firstDay: LocalDate?,
    val lastDay: LocalDate?,
    /** Average share of the weighted evidence the replay could rebuild. */
    val coverage: Double,
    val pillarsReplayed: List<Pillar>,
    val bands: List<GroupStats>,
    val all: GroupStats,
    val quintiles: List<GroupStats>,
    val ic: List<IcStats>,
    val pillarIc: List<IcStats>,
    val rules: List<RuleStats>,
    val calibration: List<CalibrationBucket>,
    val equity: List<EquityPoint>,
    val portfolio: PortfolioStats?,
    val benchmark: PortfolioStats?,
    val weakest: PortfolioStats?,
    val trades: List<SimTrade>,
    val tradeStats: TradeStats,
    val halves: List<HalfStats>,
    val symbolFits: List<SymbolFit>,
    val tuned: TunedWeights?,
) {
    /** The horizon index the hold period maps to. */
    val mainHorizon: Int get() = StrengthBacktest.horizonIndex(config.holdSessions)

    /** One paragraph on whether the score earned its keep, in plain words. */
    val summary: String
        get() = StrengthBacktest.judge(this)
}

/**
 * Replays the buy-strength score over past daily bars to see whether it would have
 * picked winners.
 *
 * Each stock is scored on every past session from what was known at that close: its bars
 * up to that day (trend, momentum, zones, volume, scans), and the day's cross-section of
 * the universe for alignment (the median stock as "the market", the sector's median as
 * its sector). Evidence that cannot be replayed (news, open interest, delivery, filings,
 * the order book, VWAP) counts as missing, as it does live. Fundamentals are only used
 * when the caller hands them in, and the report then says it has look-ahead.
 *
 * The report then asks the questions a quant would: do higher bands earn more (bands and
 * quintiles), is the ordering reliable day after day (rank IC with an honest t-stat),
 * which pillars and rules carry the edge, what a top-N portfolio and a rules-based trader
 * would have made after costs, whether it held up in both halves of the period, and
 * which pillar weights would have done better on days they never saw.
 */
object StrengthBacktest {

    val HORIZONS: List<Int> = listOf(1, 5, 10, 20)

    /** Bars handed to the scorer per day: enough for a 52-week window and a 200-day average. */
    const val WINDOW = 270

    /** Minimum names on a day for a cross-sectional statistic to mean anything. */
    const val MIN_CROSS_SECTION = 5

    const val TRAIN_SHARE = 0.7

    private val US = Locale.US

    fun horizonIndex(sessions: Int): Int =
        HORIZONS.indices.minByOrNull { abs(HORIZONS[it] - sessions) } ?: 0

    /**
     * @param progress called after each stock is scored with (done, total). May throw to
     *   cancel; nothing is held open.
     */
    fun run(
        series: Map<String, List<Candle>>,
        config: BacktestConfig = BacktestConfig(),
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): BacktestReport {
        val clean = series.mapValues { (_, bars) -> CorporateActions.adjust(bars.filter { it.close > 0 && it.open > 0 }) }
            .filterValues { it.size >= max(config.minHistory, 30) + 1 }
        val dayOf = HashMap<Long, LocalDate>()
        fun date(c: Candle): LocalDate = dayOf.getOrPut(c.openTimeMillis) {
            Instant.ofEpochMilli(c.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
        }
        val days = clean.values.flatMap { bars -> bars.map(::date) }.distinct().sorted()
        val dayIndex = days.withIndex().associate { (i, d) -> d to i }
        // Per stock, the global day of each bar.
        val barDays = clean.mapValues { (_, bars) -> IntArray(bars.size) { dayIndex.getValue(date(bars[it])) } }

        // The cross-section each day: every name's move, and each sector's median.
        val moves = Array(days.size) { ArrayList<Pair<String, Double>>() }
        for ((symbol, bars) in clean) {
            val bd = barDays.getValue(symbol)
            for (i in 1 until bars.size) {
                val prev = bars[i - 1].close
                moves[bd[i]] += symbol to (bars[i].close - prev) / prev * 100.0
            }
        }
        val markets = arrayOfNulls<MarketBreadth>(days.size)
        val sectorsByDay = Array(days.size) { HashMap<Sector, SectorBreadth>() }
        for (d in days.indices) {
            val m = moves[d]
            if (m.size < MIN_CROSS_SECTION) continue
            val changes = m.map { it.second }
            markets[d] = MarketBreadth(
                "Backtest universe", median(changes), changes.count { it > 0 }, changes.count { it < 0 },
                changes.count { it == 0.0 }, 0L,
            )
            m.groupBy { config.sectors[it.first] }.forEach { (sector, list) ->
                if (sector == null || list.size < 3) return@forEach
                val c = list.map { it.second }
                sectorsByDay[d][sector] = SectorBreadth(sector, median(c), c.count { it > 0 }, c.count { it < 0 }, c.count { it == 0.0 }, c.size, 0L)
            }
        }

        // As of each day's close, so no replayed score sees the index's future.
        val indexDays = config.indexCloses.toSortedMap()
        val indexEarlier = days.map { d -> BuyStrengthScorer.earlierReturn(indexDays.headMap(d.plusDays(1)).values.toList()) }

        val observations = ArrayList<Observation>()
        val rules = ScanRule.BUILT_IN
        var done = 0
        for ((symbol, bars) in clean) {
            val bd = barDays.getValue(symbol)
            val input = ScanInput(bars)
            val volumes = bars.map { it.volume }
            for (i in (config.minHistory - 1).coerceAtLeast(1) until bars.size) {
                val bar = bars[i]
                val prev = bars[i - 1].close
                val window = bars.subList(max(0, i - WINDOW + 1), i + 1)
                val technicals = Technicals.from(window) ?: continue
                val volBase = if (i >= 20) volumes.subList(i - 20, i).average() else null
                val quote = DeskPayload(
                    symbol = symbol, kind = "quote", timestampMillis = bar.openTimeMillis,
                    ltp = bar.close, previousClose = prev, dayOpen = bar.open, dayHigh = bar.high, dayLow = bar.low,
                    volume = bar.volume.toLong(),
                    relativeVolume = volBase?.takeIf { it > 0 }?.let { bar.volume / it },
                )
                val hits = rules.mapNotNull { rule ->
                    if (!ScanEngine.fires(rule, input, i)) return@mapNotNull null
                    ScanHit(symbol, rule, 1, bar.close, input.changePercent(i), bar.openTimeMillis)
                }
                val d = bd[i]
                // No events or meetings: the calendar of past days is not kept, so "Results due" never fires in a replay.
                val inputs = StrengthInputs(
                    symbol = symbol,
                    nowMillis = bar.openTimeMillis + CLOSE_OFFSET_MS,
                    bars = window,
                    technicals = technicals,
                    quote = quote,
                    fundamentals = config.fundamentals[symbol],
                    scanHits = hits,
                    market = markets[d],
                    indexEarlierReturn = indexEarlier[d],
                    sector = config.sectors[symbol]?.let { sectorsByDay[d][it] },
                )
                val s = BuyStrengthScorer.score(inputs, config.horizon, config.weights)
                val forward = DoubleArray(HORIZONS.size) { h ->
                    val j = i + HORIZONS[h]
                    if (j < bars.size) (bars[j].close - bar.close) / bar.close * 100.0 else Double.NaN
                }
                val pillarScores = IntArray(Pillar.entries.size) { -1 }
                val pillarCoverage = DoubleArray(Pillar.entries.size)
                val factors = HashMap<String, Double>()
                for (ps in s.pillars) {
                    pillarScores[ps.pillar.ordinal] = ps.score ?: -1
                    pillarCoverage[ps.pillar.ordinal] = ps.coverage
                    for (f in ps.factors) factors["${ps.pillar.label} · ${f.label}"] = f.points
                }
                observations += Observation(
                    symbol = symbol, day = d, score = s.score, trade = s.trade, invest = s.invest,
                    pillarScores = pillarScores, pillarCoverage = pillarCoverage, factors = factors,
                    forward = forward, excess = DoubleArray(HORIZONS.size), close = bar.close,
                    atr = technicals.atrPercent?.let { it / 100.0 * bar.close }, coverage = s.coverage,
                )
            }
            done++
            progress(done, clean.size)
        }

        // Excess over the same day's universe average, so a rising market does not flatter.
        val byDay = observations.groupBy { it.day }
        for ((_, list) in byDay) {
            for (h in HORIZONS.indices) {
                val valid = list.map { it.forward[h] }.filter { !it.isNaN() }
                val avg = if (valid.isEmpty()) Double.NaN else valid.average()
                for (o in list) o.excess[h] = if (o.forward[h].isNaN() || avg.isNaN()) Double.NaN else o.forward[h] - avg
            }
        }
        return analyse(config, days, clean, barDays, observations)
    }

    // ---- Analysis -----------------------------------------------------------------------

    private fun analyse(
        config: BacktestConfig,
        days: List<LocalDate>,
        series: Map<String, List<Candle>>,
        barDays: Map<String, IntArray>,
        obs: List<Observation>,
    ): BacktestReport {
        val main = horizonIndex(config.holdSessions)
        val bands = listOf(Verdict.STRONG, Verdict.FAVOURABLE, Verdict.NEUTRAL, Verdict.WEAK, Verdict.AVOID)
            .map { v -> group(v.label, obs.filter { it.verdict == v }) }
        val quintiles = quintiles(obs)
        val ic = HORIZONS.indices.mapNotNull { h -> ic("Score", obs, h) { it.score.toDouble() } }
        val replayed = Pillar.entries.filter { p -> obs.count { it.pillarScores[p.ordinal] >= 0 } >= obs.size / 10 && obs.isNotEmpty() }
        val pillarIc = replayed.mapNotNull { p ->
            ic(p.label, obs.filter { it.pillarScores[p.ordinal] >= 0 }, main) { it.pillarScores[p.ordinal].toDouble() }
        }
        val firstScored = obs.minOfOrNull { it.day }
        val lastScored = obs.maxOfOrNull { it.day }
        val sim = portfolio(config, days, series, barDays, obs)
        val trades = trades(config, series, barDays, obs)
        return BacktestReport(
            config = config,
            days = days,
            symbols = obs.map { it.symbol }.distinct().size,
            observations = obs.size,
            firstDay = firstScored?.let { days[it] },
            lastDay = lastScored?.let { days[it] },
            coverage = if (obs.isEmpty()) 0.0 else obs.sumOf { it.coverage } / obs.size,
            pillarsReplayed = replayed,
            bands = bands,
            all = group("All scored", obs),
            quintiles = quintiles,
            ic = ic,
            pillarIc = pillarIc.sortedByDescending { it.mean },
            rules = rules(obs, main),
            calibration = calibration(obs, main),
            equity = sim?.equity.orEmpty(),
            portfolio = sim?.strategy,
            benchmark = sim?.benchmark,
            weakest = sim?.weakest,
            trades = trades,
            tradeStats = tradeStats(trades.filter { it.reason != ExitReason.END }),
            halves = halves(obs, main),
            symbolFits = symbolFits(obs, main),
            tuned = tune(config, obs, replayed, main),
        )
    }

    fun group(label: String, of: List<Observation>): GroupStats {
        val mean = ArrayList<Double?>()
        val med = ArrayList<Double?>()
        val hit = ArrayList<Double?>()
        val ex = ArrayList<Double?>()
        for (h in HORIZONS.indices) {
            val r = of.map { it.forward[h] }.filter { !it.isNaN() }
            val e = of.map { it.excess[h] }.filter { !it.isNaN() }
            mean += r.takeIf { it.isNotEmpty() }?.average()
            med += r.takeIf { it.isNotEmpty() }?.let(::median)
            hit += r.takeIf { it.isNotEmpty() }?.let { l -> l.count { it > 0 }.toDouble() / l.size }
            ex += e.takeIf { it.isNotEmpty() }?.average()
        }
        return GroupStats(label, of.size, mean, med, hit, ex)
    }

    /** Each day's names split into fifths by score, pooled across days. Q5 is the highest. */
    private fun quintiles(obs: List<Observation>): List<GroupStats> {
        val buckets = Array(5) { ArrayList<Observation>() }
        for ((_, list) in obs.groupBy { it.day }) {
            if (list.size < MIN_CROSS_SECTION) continue
            val sorted = list.sortedBy { it.score }
            sorted.forEachIndexed { rank, o -> buckets[min(4, rank * 5 / sorted.size)] += o }
        }
        val names = listOf("Lowest fifth", "Second", "Middle", "Fourth", "Highest fifth")
        return buckets.mapIndexed { i, b -> group(names[i], b) }
    }

    private fun ic(label: String, obs: List<Observation>, h: Int, signal: (Observation) -> Double): IcStats? {
        val daily = ArrayList<Pair<Int, Double>>()
        for ((day, list) in obs.groupBy { it.day }) {
            val valid = list.filter { !it.forward[h].isNaN() }
            if (valid.size < MIN_CROSS_SECTION) continue
            val rho = spearman(valid.map(signal), valid.map { it.forward[h] }) ?: continue
            daily += day to rho
        }
        if (daily.isEmpty()) return null
        val values = daily.map { it.second }
        // Overlapping windows share returns: only every h-th day is an independent draw.
        val step = HORIZONS[h]
        val sorted = daily.sortedBy { it.first }
        val independent = sorted.filterIndexed { i, _ -> i % step == 0 }.map { it.second }
        val t = if (independent.size >= 3) {
            val sd = stdev(independent)
            if (sd > 0) independent.average() / (sd / sqrt(independent.size.toDouble())) else 0.0
        } else {
            0.0
        }
        return IcStats(label, HORIZONS[h], values.average(), values.count { it > 0 }.toDouble() / values.size, t, values.size)
    }

    private fun rules(obs: List<Observation>, h: Int): List<RuleStats> {
        val labels = obs.flatMap { it.factors.keys }.toSet()
        return labels.map { label ->
            val pro = ArrayList<Double>()
            val con = ArrayList<Double>()
            for (o in obs) {
                val p = o.factors[label] ?: continue
                val e = o.excess[h]
                if (e.isNaN()) continue
                if (p >= 0.3) pro += e else if (p <= -0.3) con += e
            }
            RuleStats(label, pro.size, pro.takeIf { it.isNotEmpty() }?.average(), con.size, con.takeIf { it.isNotEmpty() }?.average())
        }.filter { it.forCount + it.againstCount >= 20 }
            .sortedByDescending { it.spread ?: Double.NEGATIVE_INFINITY }
    }

    private fun calibration(obs: List<Observation>, h: Int): List<CalibrationBucket> =
        (0 until 100 step 5).mapNotNull { from ->
            val to = from + 4
            val inside = obs.filter { it.score in from..(if (to == 99) 100 else to) && !it.forward[h].isNaN() }
            if (inside.isEmpty()) return@mapNotNull null
            val r = inside.map { it.forward[h] }
            CalibrationBucket(
                from, if (to == 99) 100 else to, inside.size, r.average(),
                r.count { it > 0 }.toDouble() / r.size,
                inside.map { it.excess[h] }.filter { !it.isNaN() }.takeIf { it.isNotEmpty() }?.average(),
            )
        }

    private fun halves(obs: List<Observation>, h: Int): List<HalfStats> {
        val days = obs.map { it.day }.distinct().sorted()
        if (days.size < 20) return emptyList()
        val cut = days[days.size / 2]
        return listOf("First half" to obs.filter { it.day < cut }, "Second half" to obs.filter { it.day >= cut }).map { (label, part) ->
            val q = quintiles(part)
            val spread = q.last().excess[h]?.let { hi -> q.first().excess[h]?.let { lo -> hi - lo } }
            HalfStats(label, ic(label, part, h) { it.score.toDouble() }?.mean, spread, part.map { it.day }.distinct().size)
        }
    }

    private fun symbolFits(obs: List<Observation>, h: Int): List<SymbolFit> =
        obs.groupBy { it.symbol }.mapNotNull { (symbol, list) ->
            val valid = list.filter { !it.forward[h].isNaN() }
            if (valid.size < 30) return@mapNotNull null
            val rho = spearman(valid.map { it.score.toDouble() }, valid.map { it.forward[h] }) ?: return@mapNotNull null
            val high = valid.filter { it.score >= 58 }.map { it.excess[h] }.filter { !it.isNaN() }
            SymbolFit(symbol, valid.size, rho, high.takeIf { it.isNotEmpty() }?.average())
        }.sortedByDescending { it.correlation }

    // ---- Portfolio ----------------------------------------------------------------------

    private class Sim(val equity: List<EquityPoint>, val strategy: PortfolioStats, val benchmark: PortfolioStats, val weakest: PortfolioStats)

    private fun portfolio(
        config: BacktestConfig,
        days: List<LocalDate>,
        series: Map<String, List<Candle>>,
        barDays: Map<String, IntArray>,
        obs: List<Observation>,
    ): Sim? {
        if (obs.isEmpty()) return null
        // Each stock's return on each global day it traded.
        val dailyReturn = HashMap<String, HashMap<Int, Double>>()
        for ((symbol, bars) in series) {
            val bd = barDays.getValue(symbol)
            val m = HashMap<Int, Double>()
            for (i in 1 until bars.size) m[bd[i]] = (bars[i].close - bars[i - 1].close) / bars[i - 1].close
            dailyReturn[symbol] = m
        }
        val byDay = obs.groupBy { it.day }
        val first = obs.minOf { it.day }
        val last = days.lastIndex
        val hold = config.holdSessions.coerceAtLeast(1)
        val cost = config.costBps / 10_000.0

        var top = emptyList<String>()
        var bottom = emptyList<String>()
        var eq = 1.0
        var eqB = 1.0
        var eqW = 1.0
        val curve = ArrayList<EquityPoint>()
        val rs = ArrayList<Double>()
        val rb = ArrayList<Double>()
        val rw = ArrayList<Double>()
        var held = 0
        var holdingsSum = 0
        var rebalances = 0
        var turnoverSum = 0.0
        val pickOutcomes = ArrayList<Double>()
        curve += EquityPoint(first, 1.0, 1.0, 1.0)
        for (d in (first + 1)..last) {
            // Positions taken at the close of d-1 earn day d.
            val r = top.map { dailyReturn[it]?.get(d) ?: 0.0 }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
            val w = bottom.map { dailyReturn[it]?.get(d) ?: 0.0 }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
            val universe = byDay[d - 1].orEmpty().mapNotNull { dailyReturn[it.symbol]?.get(d) }
            val b = universe.takeIf { it.isNotEmpty() }?.average() ?: 0.0
            var rr = r
            var ww = w
            if ((d - first - 1) % hold == 0) {
                val today = byDay[d].orEmpty()
                val next = today.filter { it.score >= config.minScore }.sortedByDescending { it.score }.take(config.topN).map { it.symbol }
                val nextBottom = today.sortedBy { it.score }.take(config.topN).map { it.symbol }
                val sold = if (top.isEmpty()) 0.0 else top.count { it !in next }.toDouble() / top.size
                val bought = if (next.isEmpty()) 0.0 else next.count { it !in top }.toDouble() / next.size
                rr -= (sold + bought) * cost
                val soldW = if (bottom.isEmpty()) 0.0 else bottom.count { it !in nextBottom }.toDouble() / bottom.size
                val boughtW = if (nextBottom.isEmpty()) 0.0 else nextBottom.count { it !in bottom }.toDouble() / nextBottom.size
                ww -= (soldW + boughtW) * cost
                turnoverSum += (sold + bought) / 2
                rebalances++
                for (s in next) {
                    val o = today.first { it.symbol == s }
                    val f = o.forward[horizonIndex(hold)]
                    if (!f.isNaN()) pickOutcomes += f
                }
                top = next
                bottom = nextBottom
            }
            eq *= 1 + rr
            eqB *= 1 + b
            eqW *= 1 + ww
            rs += rr
            rb += b
            rw += ww
            if (top.isNotEmpty()) held++
            holdingsSum += top.size
            curve += EquityPoint(d, eq, eqB, eqW)
        }
        val n = (last - first).coerceAtLeast(1)
        fun stats(r: List<Double>, curveOf: (EquityPoint) -> Double, exposure: Double, holdings: Double, hits: List<Double>, rebal: Int, turnover: Double): PortfolioStats {
            val total = curveOf(curve.last()) - 1
            val years = r.size / 252.0
            var peak = 1.0
            var dd = 0.0
            for (p in curve) {
                val v = curveOf(p)
                peak = max(peak, v)
                dd = min(dd, v / peak - 1)
            }
            val sd = if (r.size > 2) stdev(r) else 0.0
            return PortfolioStats(
                totalReturn = total * 100,
                cagr = if (years >= 0.25 && 1 + total > 0) ((1 + total).pow(1 / years) - 1) * 100 else null,
                maxDrawdown = dd * 100,
                sharpe = if (sd > 0) r.average() / sd * sqrt(252.0) else null,
                volatility = if (sd > 0) sd * sqrt(252.0) * 100 else null,
                exposure = exposure,
                averageHoldings = holdings,
                pickHitRate = hits.takeIf { it.isNotEmpty() }?.let { l -> l.count { it > 0 }.toDouble() / l.size },
                picks = hits.size,
                rebalances = rebal,
                turnover = turnover,
            )
        }
        return Sim(
            equity = curve,
            strategy = stats(rs, { it.strategy }, held.toDouble() / n, holdingsSum.toDouble() / n, pickOutcomes, rebalances, if (rebalances > 0) turnoverSum / rebalances else 0.0),
            benchmark = stats(rb, { it.benchmark }, 1.0, byDay.values.map { it.size }.average(), emptyList(), 0, 0.0),
            weakest = stats(rw, { it.weakest }, 1.0, config.topN.toDouble(), emptyList(), rebalances, 0.0),
        )
    }

    // ---- Signal trades ------------------------------------------------------------------

    private fun trades(
        config: BacktestConfig,
        series: Map<String, List<Candle>>,
        barDays: Map<String, IntArray>,
        obs: List<Observation>,
    ): List<SimTrade> {
        val cost = 2 * config.costBps / 100.0
        val out = ArrayList<SimTrade>()
        for ((symbol, list) in obs.groupBy { it.symbol }) {
            val bars = series[symbol] ?: continue
            val bd = barDays.getValue(symbol)
            val barOf = HashMap<Int, Int>()
            bd.forEachIndexed { i, d -> barOf[d] = i }
            val scoreAt = list.associateBy { it.day }
            var k = 0
            val sorted = list.sortedBy { it.day }
            while (k < sorted.size) {
                val o = sorted[k]
                if (o.score < config.entryScore) { k++; continue }
                val entryBar = barOf[o.day]
                if (entryBar == null) { k++; continue }
                val entry = o.close
                val stop = o.atr?.let { entry - config.stopAtr * it }
                var exitBar = -1
                var exit = entry
                var reason = ExitReason.END
                var j = entryBar + 1
                while (j < bars.size) {
                    val b = bars[j]
                    if (stop != null && b.low <= stop) {
                        exit = min(b.open, stop)
                        reason = ExitReason.STOP
                        exitBar = j
                        break
                    }
                    val s = scoreAt[bd[j]]
                    if (s != null && s.score <= config.exitScore) {
                        exit = b.close; reason = ExitReason.SCORE; exitBar = j; break
                    }
                    if (j - entryBar >= config.maxHoldSessions) {
                        exit = b.close; reason = ExitReason.TIME; exitBar = j; break
                    }
                    j++
                }
                if (exitBar < 0) {
                    exitBar = bars.lastIndex
                    exit = bars.last().close
                }
                out += SimTrade(
                    symbol, o.day, bd[exitBar], entry, exit, o.score,
                    (exit - entry) / entry * 100 - cost, exitBar - entryBar, reason,
                )
                // Next entry only after this trade is out.
                val exitDay = bd[exitBar]
                while (k < sorted.size && sorted[k].day <= exitDay) k++
            }
        }
        return out.sortedBy { it.entryDay }
    }

    fun tradeStats(trades: List<SimTrade>): TradeStats {
        if (trades.isEmpty()) return TradeStats(0, null, null, null, null, null, null, null, null)
        val wins = trades.filter { it.returnPercent > 0 }
        val losses = trades.filter { it.returnPercent <= 0 }
        val gross = wins.sumOf { it.returnPercent }
        val lost = -losses.sumOf { it.returnPercent }
        return TradeStats(
            trades = trades.size,
            winRate = wins.size.toDouble() / trades.size,
            averageWin = wins.takeIf { it.isNotEmpty() }?.map { it.returnPercent }?.average(),
            averageLoss = losses.takeIf { it.isNotEmpty() }?.map { it.returnPercent }?.average(),
            profitFactor = if (lost > 0) gross / lost else null,
            expectancy = trades.map { it.returnPercent }.average(),
            averageSessions = trades.map { it.sessions.toDouble() }.average(),
            best = trades.maxByOrNull { it.returnPercent },
            worst = trades.minByOrNull { it.returnPercent },
        )
    }

    // ---- Weight tuning ------------------------------------------------------------------

    /**
     * Pillar weights from the first [TRAIN_SHARE] of days, judged on the rest.
     *
     * Each replayed pillar's weight moves halfway from the shipped one toward a share in
     * proportion to its own rank IC there (a pillar that did not help gets none of that
     * half). Halfway, because a year of one market teaches less than it seems to; the
     * test days say whether even that much was learned or only fitted.
     */
    fun tune(config: BacktestConfig, obs: List<Observation>, replayed: List<Pillar>, h: Int): TunedWeights? {
        if (replayed.size < 2) return null
        val days = obs.map { it.day }.distinct().sorted()
        if (days.size < 40) return null
        val cut = days[(days.size * TRAIN_SHARE).toInt()]
        val train = obs.filter { it.day < cut }
        val test = obs.filter { it.day >= cut + HORIZONS[h] }
        if (test.isEmpty()) return null
        val ics = replayed.associateWith { p ->
            ic(p.label, train.filter { it.pillarScores[p.ordinal] >= 0 }, h) { it.pillarScores[p.ordinal].toDouble() }?.mean ?: 0.0
        }
        val tuned = HashMap<Pillar, Double>()
        for (layer in StrengthLayer.entries) {
            val mine = replayed.filter { it.layer == layer }
            if (mine.isEmpty()) continue
            val shipped = mine.sumOf { BuyStrengthScorer.weightOf(it, config.weights) }
            val positive = mine.sumOf { max(0.0, ics.getValue(it)) }
            for (p in mine) {
                val base = BuyStrengthScorer.weightOf(p, config.weights)
                val learned = if (positive > 0) max(0.0, ics.getValue(p)) / positive * shipped else base
                tuned[p] = round1(0.5 * base + 0.5 * learned)
            }
        }
        val share = BuyStrengthScorer.tradeShare(config.horizon)
        fun rescore(o: Observation, weights: Map<Pillar, Double>?): Double {
            val pillars = Pillar.entries.map { p ->
                PillarScore(p, o.pillarScores[p.ordinal].takeIf { it >= 0 }, emptyList(), o.pillarCoverage[p.ordinal])
            }
            return BuyStrengthScorer.blend(
                BuyStrengthScorer.layer(pillars, StrengthLayer.TRADE, weights),
                BuyStrengthScorer.layer(pillars, StrengthLayer.INVEST, weights),
                share,
            )
        }
        val merged = (config.weights.orEmpty() + tuned)
        return TunedWeights(
            weights = merged,
            inSampleIc = ics,
            outOfSampleIcShipped = ic("Shipped", test, h) { rescore(it, config.weights) }?.mean,
            outOfSampleIcTuned = ic("Tuned", test, h) { rescore(it, merged) }?.mean,
            trainDays = train.map { it.day }.distinct().size,
            testDays = test.map { it.day }.distinct().size,
        )
    }

    // ---- Verdict ------------------------------------------------------------------------

    fun judge(r: BacktestReport): String {
        if (r.observations == 0) return "Nothing could be scored: each stock needs at least ${r.config.minHistory} sessions of history."
        val h = r.mainHorizon
        val ic = r.ic.firstOrNull { it.horizon == HORIZONS[h] }
        val q = r.quintiles
        val spread = q.lastOrNull()?.excess?.get(h)?.let { hi -> q.firstOrNull()?.excess?.get(h)?.let { lo -> hi - lo } }
        val sessions = HORIZONS[h]
        val edge = when {
            ic == null || spread == null -> "There was too little history to judge the ordering."
            ic.tStat >= 2 && spread > 0 ->
                "The score had a real edge: over %d sessions the highest-scored fifth beat the lowest by %.2f points, and the day-by-day rank correlation (%.3f, t = %.1f) is unlikely to be luck."
                    .format(US, sessions, spread, ic.mean, ic.tStat)
            ic.mean > 0 && spread > 0 ->
                "The score leaned the right way (top fifth beat bottom by %.2f points over %d sessions, rank correlation %.3f) but not strongly enough to rule out luck (t = %.1f)."
                    .format(US, spread, sessions, ic.mean, ic.tStat)
            ic.tStat <= -2 ->
                "The score worked backwards on these stocks: low scores did better than high ones (rank correlation %.3f, t = %.1f). Treat high scores here as a warning, not a buy."
                    .format(US, ic.mean, ic.tStat)
            else ->
                "The score did not separate winners from losers here (rank correlation %.3f, top-minus-bottom %.2f points)."
                    .format(US, ic.mean, spread)
        }
        val p = r.portfolio
        val b = r.benchmark
        val money = if (p != null && b != null) {
            " Holding its top %d, re-picked every %d sessions after %.0f bp costs a side, made %+.1f%% against %+.1f%% for the whole list (max drawdown %.1f%% vs %.1f%%)."
                .format(US, r.config.topN, r.config.holdSessions, r.config.costBps, p.totalReturn, b.totalReturn, p.maxDrawdown, b.maxDrawdown)
        } else {
            ""
        }
        val halves = r.halves.takeIf { it.size == 2 }?.let { (a, z) ->
            when {
                (a.ic ?: 0.0) > 0 && (z.ic ?: 0.0) > 0 -> " It held up in both halves of the period."
                (a.ic ?: 0.0) > 0 != (z.ic ?: 0.0) > 0 -> " It worked in only one half of the period, so the edge may be a phase of the market."
                else -> ""
            }
        }.orEmpty()
        val caveat = if (r.config.fundamentals.isNotEmpty()) " Fundamentals used are today's, so the invest layer has look-ahead." else ""
        return edge + money + halves + caveat
    }

    // ---- Maths --------------------------------------------------------------------------

    fun median(values: List<Double>): Double {
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    }

    fun stdev(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val m = values.average()
        return sqrt(values.sumOf { (it - m) * (it - m) } / (values.size - 1))
    }

    /** Ranks with ties sharing their average rank. */
    fun ranks(values: List<Double>): DoubleArray {
        val order = values.indices.sortedBy { values[it] }
        val out = DoubleArray(values.size)
        var i = 0
        while (i < order.size) {
            var j = i
            while (j + 1 < order.size && values[order[j + 1]] == values[order[i]]) j++
            val rank = (i + j) / 2.0
            for (k in i..j) out[order[k]] = rank
            i = j + 1
        }
        return out
    }

    fun pearson(x: DoubleArray, y: DoubleArray): Double? {
        if (x.size != y.size || x.size < 3) return null
        val mx = x.average()
        val my = y.average()
        var sxy = 0.0
        var sxx = 0.0
        var syy = 0.0
        for (i in x.indices) {
            sxy += (x[i] - mx) * (y[i] - my)
            sxx += (x[i] - mx) * (x[i] - mx)
            syy += (y[i] - my) * (y[i] - my)
        }
        if (sxx == 0.0 || syy == 0.0) return null
        return sxy / sqrt(sxx * syy)
    }

    fun spearman(x: List<Double>, y: List<Double>): Double? = pearson(ranks(x), ranks(y))

    private fun round1(v: Double): Double = Math.round(v * 10) / 10.0

    /** A daily bar opens at midnight IST in storage; the score is as of that day's close. */
    private const val CLOSE_OFFSET_MS = (15L * 60 + 30) * 60 * 1000
}
