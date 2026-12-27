package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanSide
import com.abhinavxt.newsforge.core.ta.Indicators
import com.abhinavxt.newsforge.core.ta.Studies

/** A rule: its weight, and the factor it produced, or null when its data was missing. */
private typealias Rule = Pair<Double, Factor?>

/** How long the reader means to hold: each weighs different evidence. */
enum class Horizon(val label: String, val blurb: String) {
    INTRADAY("Intraday", "Today's tape: VWAP, volume, order book and the day's move"),
    SWING("Swing", "Days to weeks: trend, momentum, volume and the scans"),
    LONG_TERM("Long term", "Months and more: returns on capital, growth, valuation, owners"),
}

enum class Verdict(val label: String) {
    STRONG("Strong"),
    FAVOURABLE("Favourable"),
    NEUTRAL("Neutral"),
    WEAK("Weak"),
    AVOID("Avoid"),

    /** Too little of the evidence was available to judge. */
    UNKNOWN("Not enough data"),
}

/**
 * One piece of evidence: [points] from -1 (against) to +1 (for), scaled by [weight].
 * [note] is the plain reason shown to the reader.
 */
data class Factor(val label: String, val points: Double, val weight: Double, val note: String)

data class StockScore(
    val symbol: String,
    val horizon: Horizon,
    /** 0–100; 50 is no edge either way. */
    val score: Int,
    val verdict: Verdict,
    val factors: List<Factor>,
    /** Share of the horizon's evidence that had data, 0–1. */
    val coverage: Double,
) {
    val reasonsFor: List<Factor> get() = factors.filter { it.points > 0.05 }.sortedByDescending { it.points * it.weight }
    val reasonsAgainst: List<Factor> get() = factors.filter { it.points < -0.05 }.sortedBy { it.points * it.weight }
}

/** The numbers the scores read off the daily bars, shown in the report too. */
data class Technicals(
    val last: Double,
    val returns: Map<String, Double>,
    val sma20: Double?,
    val sma50: Double?,
    val sma200: Double?,
    val rsi: Double?,
    /** ATR(14) as a share of price, in per cent: the typical day's range. */
    val atrPercent: Double?,
    /** Average volume of the last 5 sessions over the last 50. */
    val volumeRatio: Double?,
    val yearHigh: Double?,
    val yearLow: Double?,
) {
    /** Per cent below the 52-week high; 0 at the high. */
    val belowHighPercent: Double?
        get() = yearHigh?.takeIf { it > 0 }?.let { (it - last) / it * 100.0 }

    companion object {
        val PERIODS = listOf("1W" to 5, "1M" to 21, "3M" to 63, "6M" to 126, "1Y" to 250)

        fun from(daily: List<Candle>, live: Double? = null): Technicals? {
            if (daily.size < 2) return null
            val closes = daily.map { it.close }.toMutableList()
            // A live price replaces today's close so the numbers move with the session.
            if (live != null && live > 0) closes[closes.lastIndex] = live
            val last = closes.last()
            val returns = PERIODS.mapNotNull { (label, n) ->
                if (closes.size <= n) return@mapNotNull null
                val then = closes[closes.size - 1 - n]
                if (then <= 0) null else label to (last - then) / then * 100.0
            }.toMap()
            val year = daily.takeLast(250)
            val volumes = daily.map { it.volume }
            val volumeRatio = if (volumes.size >= 50) {
                val recent = volumes.takeLast(5).average()
                val base = volumes.takeLast(50).average()
                if (base > 0) recent / base else null
            } else {
                null
            }
            return Technicals(
                last = last,
                returns = returns,
                sma20 = Studies.sma(closes, 20).lastOrNull(),
                sma50 = Studies.sma(closes, 50).lastOrNull(),
                sma200 = Studies.sma(closes, 200).lastOrNull(),
                rsi = Indicators.rsi(closes).lastOrNull(),
                atrPercent = Studies.atr(daily).lastOrNull()?.let { it / last * 100.0 },
                volumeRatio = volumeRatio,
                yearHigh = maxOf(year.maxOf { it.high }, last),
                yearLow = minOf(year.minOf { it.low }, last),
            )
        }
    }
}

/** Everything known about one stock, from whichever sources answered. */
data class ScoreInputs(
    val symbol: String,
    val technicals: Technicals?,
    val snapshot: SymbolSnapshot? = null,
    val quote: DeskPayload? = null,
    val fundamentals: Fundamentals? = null,
    val scanHits: List<ScanHit> = emptyList(),
)

/**
 * Rule-based scores, one per [Horizon].
 *
 * Each rule turns one fact into points between -1 and +1 with a plain reason. The score is
 * 50 plus half the weighted average of those points, over only the rules that had data,
 * so a missing source narrows the evidence rather than counting against the stock. When
 * under half the evidence was there, the verdict says so instead of guessing.
 *
 * These are screens, not advice: they say which facts line up, not what will happen.
 */
object StockScorer {

    const val MIN_COVERAGE = 0.5

    fun score(inputs: ScoreInputs, horizon: Horizon): StockScore {
        val rules = when (horizon) {
            Horizon.INTRADAY -> intraday(inputs)
            Horizon.SWING -> swing(inputs)
            Horizon.LONG_TERM -> longTerm(inputs)
        }
        val possible = rules.sumOf { it.first }
        val factors = rules.mapNotNull { it.second }
        val had = factors.sumOf { it.weight }
        val coverage = if (possible > 0) had / possible else 0.0
        val mean = if (had > 0) factors.sumOf { it.points.coerceIn(-1.0, 1.0) * it.weight } / had else 0.0
        val score = (50 + 50 * mean).toInt().coerceIn(0, 100)
        return StockScore(inputs.symbol, horizon, score, verdict(score, coverage), factors, coverage)
    }

    fun all(inputs: ScoreInputs): Map<Horizon, StockScore> = Horizon.entries.associateWith { score(inputs, it) }

    fun verdict(score: Int, coverage: Double): Verdict = when {
        coverage < MIN_COVERAGE -> Verdict.UNKNOWN
        score >= 75 -> Verdict.STRONG
        score >= 60 -> Verdict.FAVOURABLE
        score > 40 -> Verdict.NEUTRAL
        score > 25 -> Verdict.WEAK
        else -> Verdict.AVOID
    }

    private fun rule(label: String, weight: Double, judge: () -> Pair<Double, String>?): Rule =
        weight to judge()?.let { (points, note) -> Factor(label, points, weight, note) }

    // ---- Swing --------------------------------------------------------------------------

    private fun swing(i: ScoreInputs): List<Rule> {
        val t = i.technicals
        return listOf(
            rule("Trend", 2.0) { t?.let(::trend) },
            rule("Momentum", 1.5) {
                t?.returns?.get("1M")?.let { r -> (r / 10.0) to "%+.1f%% in a month".format(r) }
            },
            rule("RSI", 1.0) { t?.rsi?.let(::rsiZone) },
            rule("Volume", 1.0) { t?.let(::volume) },
            rule("52-week high", 1.0) { t?.belowHighPercent?.let(::nearHigh) },
            rule("Scans", 1.5) { scans(i.scanHits) },
            rule("Volatility", 0.5) {
                t?.atrPercent?.let { atr ->
                    when {
                        atr > 5 -> -0.6 to "Swings %.1f%% a day: wide stops needed".format(atr)
                        atr < 1 -> -0.2 to "Moves only %.1f%% a day".format(atr)
                        else -> 0.3 to "Moves %.1f%% a day: room to trade".format(atr)
                    }
                }
            },
        )
    }

    private fun trend(t: Technicals): Pair<Double, String>? {
        val s50 = t.sma50 ?: return null
        val above50 = t.last > s50
        val s200 = t.sma200
        return when {
            s200 == null -> (if (above50) 0.5 else -0.5) to (if (above50) "Above" else "Below") + " its 50-day average"
            above50 && s50 > s200 -> 1.0 to "Above its 50-day average, which is above the 200-day: uptrend"
            above50 -> 0.3 to "Above its 50-day average, but the 50 is under the 200"
            t.last < s200 && s50 < s200 -> -1.0 to "Below its 50- and 200-day averages: downtrend"
            else -> -0.4 to "Below its 50-day average"
        }
    }

    private fun rsiZone(rsi: Double): Pair<Double, String> = when {
        rsi > 78 -> -0.5 to "RSI %.0f: overbought, late to chase".format(rsi)
        rsi > 68 -> 0.3 to "RSI %.0f: strong, near overbought".format(rsi)
        rsi >= 50 -> 1.0 to "RSI %.0f: bullish zone".format(rsi)
        rsi >= 40 -> 0.0 to "RSI %.0f: neutral".format(rsi)
        rsi >= 30 -> -0.7 to "RSI %.0f: weak".format(rsi)
        else -> -0.3 to "RSI %.0f: oversold, falling".format(rsi)
    }

    private fun volume(t: Technicals): Pair<Double, String>? {
        val ratio = t.volumeRatio ?: return null
        val week = t.returns["1W"] ?: 0.0
        return when {
            ratio >= 1.5 && week > 0 -> 1.0 to "Volume %.1f× normal on a rising week: buying".format(ratio)
            ratio >= 1.5 && week < 0 -> -1.0 to "Volume %.1f× normal on a falling week: selling".format(ratio)
            ratio < 0.6 -> -0.2 to "Volume %.1f× normal: little interest".format(ratio)
            else -> 0.0 to "Volume %.1f× normal".format(ratio)
        }
    }

    private fun nearHigh(below: Double): Pair<Double, String> = when {
        below <= 3 -> 1.0 to "At its 52-week high (%.1f%% below)".format(below)
        below <= 12 -> 0.5 to "%.1f%% below its 52-week high".format(below)
        below <= 30 -> -0.2 to "%.0f%% below its 52-week high".format(below)
        else -> -0.7 to "%.0f%% below its 52-week high".format(below)
    }

    private fun scans(hits: List<ScanHit>): Pair<Double, String>? {
        if (hits.isEmpty()) return 0.0 to "No scan fires today"
        val bull = hits.filter { it.rule.side == ScanSide.BULL }
        val bear = hits.filter { it.rule.side == ScanSide.BEAR }
        val points = 0.4 * bull.size - 0.4 * bear.size
        val names = (bull + bear).take(3).joinToString { it.rule.name }
        return points to "Scans firing: $names"
    }

    // ---- Intraday -----------------------------------------------------------------------

    private fun intraday(i: ScoreInputs): List<Rule> {
        val s = i.snapshot
        val q = i.quote
        val last = s?.ltp ?: q?.ltp
        val vwap = s?.vwap ?: q?.vwap
        val change = q?.changePercent ?: s?.let { snap ->
            snap.previousClose?.takeIf { it > 0 }?.let { (snap.ltp - it) / it * 100.0 }
        }
        return listOf(
            rule("VWAP", 2.0) {
                if (last == null || vwap == null) {
                    null
                } else {
                    val gap = (last - vwap) / vwap * 100.0
                    when {
                        gap > 0.15 -> 1.0 to "%.2f%% above VWAP: buyers in control".format(gap)
                        gap < -0.15 -> -1.0 to "%.2f%% below VWAP: sellers in control".format(-gap)
                        else -> 0.0 to "Sitting on VWAP"
                    }
                }
            },
            rule("Relative volume", 1.5) {
                q?.relativeVolume?.let { rv ->
                    when {
                        rv >= 2 -> 1.0 to "%.1f× normal volume for the time of day".format(rv)
                        rv >= 1.2 -> 0.5 to "%.1f× normal volume".format(rv)
                        rv < 0.7 -> -0.5 to "Only %.1f× normal volume".format(rv)
                        else -> 0.0 to "Normal volume"
                    }
                }
            },
            rule("Order book", 1.0) {
                s?.buyShare?.let { share ->
                    ((share - 0.5) * 4) to "%.0f%% of the resting book is bids".format(share * 100)
                }
            },
            rule("Day's move", 1.0) {
                change?.let { c ->
                    when {
                        c > 6 -> -0.2 to "%+.1f%% today: stretched".format(c)
                        c >= 0.5 -> 1.0 to "%+.1f%% today".format(c)
                        c > -1 -> 0.0 to "%+.1f%% today: flat".format(c)
                        else -> -0.7 to "%+.1f%% today".format(c)
                    }
                }
            },
            rule("Short trend", 1.0) {
                val t = i.technicals ?: return@rule null
                val s20 = t.sma20 ?: return@rule null
                val week = t.returns["1W"] ?: 0.0
                when {
                    t.last > s20 && week > 0 -> 1.0 to "Above its 20-day average, up %.1f%% this week".format(week)
                    t.last > s20 -> 0.3 to "Above its 20-day average"
                    else -> -0.6 to "Below its 20-day average"
                }
            },
            rule("Circuit", 1.0) {
                s?.toUpperCircuitPercent?.let { up ->
                    val down = s.toLowerCircuitPercent
                    when {
                        up < 2 -> -1.0 to "%.1f%% from the upper circuit: may freeze".format(up)
                        down != null && down < 2 -> -1.0 to "%.1f%% from the lower circuit".format(down)
                        else -> 0.0 to "Clear of both circuits"
                    }
                }
            },
            rule("Range", 0.5) {
                i.technicals?.atrPercent?.let { atr ->
                    if (atr in 1.5..5.0) 0.6 to "Moves %.1f%% a day".format(atr) else -0.3 to "Moves %.1f%% a day".format(atr)
                }
            },
        )
    }

    // ---- Long term ----------------------------------------------------------------------

    private fun longTerm(i: ScoreInputs): List<Rule> {
        val f = i.fundamentals
        val t = i.technicals
        val lender = f?.broadIndustry?.let { b -> listOf("Bank", "Finance", "NBFC").any { b.contains(it, true) } } == true
        return listOf(
            rule("ROE", 1.5) {
                f?.roe?.let { roe ->
                    when {
                        roe >= 20 -> 1.0 to "ROE %.1f%%: high return on equity".format(roe)
                        roe >= 15 -> 0.5 to "ROE %.1f%%".format(roe)
                        roe >= 10 -> 0.0 to "ROE %.1f%%: average".format(roe)
                        else -> -0.7 to "ROE %.1f%%: low".format(roe)
                    }
                }
            },
            // A lender's capital is mostly deposits, so its ROCE reads low by construction.
            rule("ROCE", if (lender) 0.0 else 1.0) {
                f?.roce?.takeIf { !lender }?.let { roce ->
                    when {
                        roce >= 20 -> 1.0 to "ROCE %.1f%%".format(roce)
                        roce >= 12 -> 0.3 to "ROCE %.1f%%".format(roce)
                        else -> -0.6 to "ROCE %.1f%%: low".format(roce)
                    }
                }
            },
            rule("Profit growth", 1.5) {
                f?.growth3y(f.profitGrowth)?.let { g -> growth(g, 20.0, 10.0) to "Profit %+.0f%% a year over 3 years".format(g) }
            },
            rule("Sales growth", 1.0) {
                f?.growth3y(f.salesGrowth)?.let { g -> growth(g, 15.0, 8.0) to "Sales %+.0f%% a year over 3 years".format(g) }
            },
            rule("Latest ${Periods.noun(f?.quarters.orEmpty())}", 1.0) {
                f?.profitYoY?.let { y ->
                    val profit = if (Periods.noun(f.quarters) == "quarter") "Quarterly profit" else "Half-year profit"
                    when {
                        y >= 15 -> 0.7 to "%s %+.0f%% on a year ago".format(profit, y)
                        y <= -10 -> -0.7 to "%s %+.0f%% on a year ago".format(profit, y)
                        else -> 0.0 to "%s %+.0f%% on a year ago".format(profit, y)
                    }
                }
            },
            rule("Valuation", 1.0) { valuation(f, i.snapshot) },
            rule("Promoters", 1.0) {
                f?.promoterHolding?.let { held ->
                    val change = f.promoterChange ?: 0.0
                    when {
                        change <= -2 -> -0.8 to "Promoters sold %.1f points in a year (now %.1f%%)".format(-change, held)
                        change >= 1 -> 0.8 to "Promoters added %.1f points in a year (now %.1f%%)".format(change, held)
                        held >= 50 -> 0.4 to "Promoters hold %.1f%%".format(held)
                        held < 25 -> -0.2 to "Promoters hold only %.1f%%".format(held)
                        else -> 0.0 to "Promoters hold %.1f%%".format(held)
                    }
                }
            },
            rule("Long trend", 1.0) {
                t?.sma200?.let { s200 ->
                    if (t.last > s200) 0.8 to "Above its 200-day average" else -0.6 to "Below its 200-day average"
                }
            },
        )
    }

    private fun growth(value: Double, good: Double, fair: Double): Double = when {
        value >= good -> 1.0
        value >= fair -> 0.5
        value >= 0 -> 0.0
        else -> -1.0
    }

    private fun valuation(f: Fundamentals?, s: SymbolSnapshot?): Pair<Double, String>? {
        val pe = f?.pe ?: s?.pe
        val sectorPe = s?.sectorPe
        if (pe == null) return if (f != null) -0.5 to "No P/E: losses, or not reported" else null
        if (pe <= 0) return -0.5 to "Negative earnings"
        if (sectorPe == null || sectorPe <= 0) {
            return when {
                pe > 80 -> -0.6 to "P/E %.0f: expensive".format(pe)
                pe < 15 -> 0.4 to "P/E %.1f: cheap on earnings".format(pe)
                else -> 0.0 to "P/E %.1f".format(pe)
            }
        }
        val ratio = pe / sectorPe
        return when {
            ratio < 0.8 -> 0.7 to "P/E %.1f against the sector's %.1f: cheaper than peers".format(pe, sectorPe)
            ratio > 1.5 -> -0.7 to "P/E %.1f against the sector's %.1f: dearer than peers".format(pe, sectorPe)
            else -> 0.0 to "P/E %.1f, in line with the sector's %.1f".format(pe, sectorPe)
        }
    }
}
