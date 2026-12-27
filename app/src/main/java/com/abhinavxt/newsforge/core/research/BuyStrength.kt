package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.calendar.CalendarGrouping
import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.filings.InsiderTrade
import com.abhinavxt.newsforge.core.filings.PledgeReading
import com.abhinavxt.newsforge.core.filings.SastDeal
import com.abhinavxt.newsforge.core.market.BulkDeal
import com.abhinavxt.newsforge.core.market.FuturesOi
import com.abhinavxt.newsforge.core.market.OiBuildUp
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.MarketBreadth
import com.abhinavxt.newsforge.core.quote.ResultsEvent
import com.abhinavxt.newsforge.core.quote.SectorBreadth
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ResultsDays
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.ta.OrderBlocks
import com.abhinavxt.newsforge.core.tag.Tone
import com.abhinavxt.newsforge.core.tag.Tones
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * The two speeds a stock is judged at.
 *
 * [TRADE] is what the tape says this week: alignment with sector and market, who is
 * building positions, where the price sits against its zones, and the news. [INVEST] is
 * what the business and its owners say over months: owners, quality, price, growth,
 * trend and how it took its results.
 */
enum class StrengthLayer(val label: String) {
    TRADE("Trade"),
    INVEST("Invest"),
}

/** One family of evidence, scored on its own and weighted within its layer. */
enum class Pillar(val label: String, val layer: StrengthLayer, val weight: Double, val blurb: String) {
    ALIGNMENT(
        "Alignment", StrengthLayer.TRADE, 25.0,
        "Stock, sector and market moving the same way, on the right side of VWAP",
    ),
    FLOW(
        "Flow", StrengthLayer.TRADE, 25.0,
        "Futures open interest, delivery, volume and the order book: who is buying",
    ),
    ZONE(
        "Zone", StrengthLayer.TRADE, 15.0,
        "Where the price sits against its order blocks and resting liquidity",
    ),
    NEWS(
        "News", StrengthLayer.TRADE, 15.0,
        "The tone and weight of the last week's stories, and how the price took them",
    ),
    TREND(
        "Trend", StrengthLayer.TRADE, 20.0,
        "Short and medium averages, RSI and the scans that fire",
    ),
    OWNERSHIP(
        "Owners", StrengthLayer.INVEST, 24.0,
        "Promoters, insiders, big holders and bulk deals: are informed owners adding",
    ),
    QUALITY(
        "Quality", StrengthLayer.INVEST, 20.0,
        "Returns on equity and capital, and how steady they are",
    ),
    VALUE(
        "Value", StrengthLayer.INVEST, 20.0,
        "Price against earnings, book and the sector's own P/E",
    ),
    GROWTH(
        "Growth", StrengthLayer.INVEST, 10.0,
        "The last twelve months and the latest quarter, not the distant past",
    ),
    MOMENTUM(
        "Momentum", StrengthLayer.INVEST, 14.0,
        "Six- and twelve-month returns, the 200-day average and the 52-week high",
    ),
    RESULTS(
        "Results", StrengthLayer.INVEST, 12.0,
        "How the price took the latest numbers: a held gap tends to keep drifting",
    ),
    ;

    companion object {
        fun of(layer: StrengthLayer): List<Pillar> = entries.filter { it.layer == layer }
    }
}

/** A pillar's reading: null [score] when none of its evidence had data. */
data class PillarScore(
    val pillar: Pillar,
    val score: Int?,
    val factors: List<Factor>,
    /** Share of the pillar's own evidence that had data, 0–1. */
    val coverage: Double,
)

/**
 * A fact that marks a stock down whatever the rest says. Multiplies rather than
 * subtracts, so it bites hardest on a score that looks best, and [cap] is a ceiling no
 * evidence can lift the score above.
 */
data class RedFlag(val label: String, val detail: String, val multiplier: Double, val cap: Int? = null)

/** The four checks the alignment pillar counts; null when its data was missing. */
data class Alignment(
    val strongVsNormal: Boolean?,
    val sectorSameWay: Boolean?,
    val marketSameWay: Boolean?,
    val aboveVwap: Boolean?,
) {
    val checks: List<Pair<String, Boolean?>>
        get() = listOf(
            "Moving more than usual" to strongVsNormal,
            "Sector moving the same way" to sectorSameWay,
            "Market moving the same way" to marketSameWay,
            "Above VWAP" to aboveVwap,
        )
    val known: Int get() = checks.count { it.second != null }
    val passed: Int get() = checks.count { it.second == true }
}

data class BuyStrength(
    val symbol: String,
    /** 0–100 after red flags; 50 is no edge. */
    val score: Int,
    val verdict: Verdict,
    /** The blend of [trade] and [invest] before red flags. */
    val rawScore: Int,
    val trade: Int?,
    val invest: Int?,
    val horizon: Horizon,
    val pillars: List<PillarScore>,
    val redFlags: List<RedFlag>,
    val alignment: Alignment?,
    /** Share of the weighted evidence that had data, 0–1. */
    val coverage: Double,
    /** False while the accounts, the live quote or the insider filings are still unread. */
    val complete: Boolean = false,
    /** When the price scored on was taken; 0 when only the daily bars gave one. */
    val pricedAtMillis: Long = 0,
    /** The pillar weights it was scored with, null for the shipped ones. */
    val weights: Map<Pillar, Double>? = null,
    /** The next results meeting on the calendar, today's included. */
    val nextResultsMillis: Long? = null,
) {
    val factors: List<Factor> get() = pillars.flatMap { it.factors }
    val reasonsFor: List<Factor>
        get() = factors.filter { it.points > 0.05 }.sortedByDescending { it.points * it.weight }
    val reasonsAgainst: List<Factor>
        get() = factors.filter { it.points < -0.05 }.sortedBy { it.points * it.weight }

    fun pillar(p: Pillar): PillarScore? = pillars.firstOrNull { it.pillar == p }

    /** One line: the verdict, the strongest reason each way. */
    val summary: String
        get() = buildString {
            append(verdict.label)
            reasonsFor.firstOrNull()?.let { append(" · for: ").append(it.note.lowercaseFirst()) }
            reasonsAgainst.firstOrNull()?.let { append(" · against: ").append(it.note.lowercaseFirst()) }
            redFlags.firstOrNull()?.let { append(" · flag: ").append(it.label.lowercaseFirst()) }
        }
}

private fun String.lowercaseFirst(): String =
    if (length > 1 && this[1].isLowerCase()) replaceFirstChar { it.lowercase(Locale.US) } else this

/** One story as the news pillar reads it. */
data class StoryFact(
    val publishedAt: Long,
    val title: String,
    val category: Category,
    val outlets: Int = 1,
    /** The ranking model's chance this story moves the stock beyond the market, if any. */
    val moveProbability: Double? = null,
)

/** Everything known about one stock, from whichever sources answered. */
data class StrengthInputs(
    val symbol: String,
    val nowMillis: Long,
    val bars: List<Candle> = emptyList(),
    val technicals: Technicals? = null,
    val snapshot: SymbolSnapshot? = null,
    /** NSE answered that it has no quote for this symbol, so none is missing. */
    val noQuote: Boolean = false,
    val quote: DeskPayload? = null,
    val fundamentals: Fundamentals? = null,
    /** The source answered that there are no accounts, as for an ETF, so none are missing. */
    val noAccounts: Boolean = false,
    val scanHits: List<ScanHit> = emptyList(),
    val stories: List<StoryFact> = emptyList(),
    val results: List<ResultsEvent> = emptyList(),
    val futures: FuturesOi? = null,
    /** Last session's delivery share from the exchange's file, when the live quote lacks it. */
    val deliveryPercent: Double? = null,
    val market: MarketBreadth? = null,
    /** NIFTY 50's move, for when the constituent breadth has not been read. */
    val indexChangePercent: Double? = null,
    /** The Nifty's own return over the five months ending a month ago, per cent. */
    val indexEarlierReturn: Double? = null,
    val sector: SectorBreadth? = null,
    val insiderTrades: List<InsiderTrade> = emptyList(),
    val sast: List<SastDeal> = emptyList(),
    val pledge: PledgeReading? = null,
    /** True when [insiderTrades], [sast] and [pledge] come from a fully answered read. */
    val insidersRead: Boolean = false,
    val bulkDeals: List<BulkDeal> = emptyList(),
    val events: List<UpcomingEvent> = emptyList(),
    /** This stock's results meetings with when each was seen, to tell a moved or called-off one. */
    val meetings: List<ResultsMeeting> = emptyList(),
    val fnoBan: Boolean = false,
    /** Open interest as a share of the market-wide limit, per cent. */
    val limitUse: Double? = null,
    val surveillance: String? = null,
    val priceBand: Double? = null,
)

/**
 * One score for "how strong is this stock if I buy it now", built from every signal the
 * app reads, in the open.
 *
 * Each pillar is 50 plus half the weighted mean of its rules' points (each −1 to +1),
 * over only the rules that had data. Each layer is the weighted mean of its pillars that
 * had data, judged only when at least [MIN_LAYER_COVERAGE] of its weight was there. The
 * layers blend by [Horizon]: a day trade leans on the tape, a long hold on the business.
 * Red flags then multiply the blend, never below [FLOOR], and may cap it.
 *
 * The design borrows from published methods: TipRanks' Smart Score (many unrelated
 * signals, missing data neutral), Tapetide's score (owners weighted heavily, recent
 * growth over old, red flags that multiply and cap) and order-block.com's alignment rule
 * (a move counts when the stock, its sector and the market agree and the price holds
 * above VWAP). It is a screen, not a forecast: it says how much evidence lines up.
 */
object BuyStrengthScorer {

    const val MIN_LAYER_COVERAGE = 0.4
    const val FLOOR = 0.5

    private const val DAY_MS = 24L * 60 * 60 * 1000
    private val US = Locale.US

    /** Trade-layer share of the blend for each horizon. */
    fun tradeShare(horizon: Horizon): Double = when (horizon) {
        Horizon.INTRADAY -> 0.85
        Horizon.SWING -> 0.6
        Horizon.LONG_TERM -> 0.2
    }

    /**
     * Pillar weights tuned by the backtest and switched on by the reader, adjusted by what
     * past scores got right, or null for the shipped ones. Read by every caller that does not pass weights of its own.
     */
    @Volatile
    var activeWeights: Map<Pillar, Double>? = null

    /**
     * How much each kind of news is trusted, learned from what stocks did after it; null
     * or missing means the shipped 1.
     */
    @Volatile
    var newsTrust: Map<Category, Double>? = null

    /** The weight [p] carries under [weights], the shipped one where they say nothing. */
    fun weightOf(p: Pillar, weights: Map<Pillar, Double>?): Double = weights?.get(p) ?: p.weight

    fun score(
        i: StrengthInputs,
        horizon: Horizon = Horizon.SWING,
        weights: Map<Pillar, Double>? = activeWeights,
    ): BuyStrength {
        val alignment = alignment(i)
        val pillars = Pillar.entries.map { p -> pillar(p, rules(p, i, alignment)) }
        val flags = redFlags(i)
        val t = tally(pillars, flags, horizon, weights)
        return BuyStrength(
            symbol = i.symbol,
            score = t.score,
            verdict = t.verdict,
            rawScore = t.raw.toInt(),
            trade = t.trade,
            invest = t.invest,
            horizon = horizon,
            pillars = pillars,
            redFlags = flags,
            alignment = alignment,
            coverage = t.coverage,
            weights = weights,
            nextResultsMillis = ResultsDays.of(i.meetings, i.nowMillis)[Formula.Fact.RESULTS_IN]
                ?.let { i.nowMillis + it.toLong() * DAY_MS },
            pricedAtMillis = i.snapshot?.fetchedAtMillis ?: i.quote?.timestampMillis ?: 0L,
            complete = i.insidersRead && (i.snapshot != null || i.noQuote) &&
                (i.noAccounts || i.fundamentals?.let { i.nowMillis - it.fetchedAtMillis <= DAY_MS } == true),
        )
    }

    /** What [tally] makes of one set of parts and red flags. */
    data class Tally(val trade: Int?, val invest: Int?, val raw: Double, val score: Int, val coverage: Double, val verdict: Verdict)

    /** The second half of [score]: parts and flags in, score out. Also answers "what would change this". */
    fun tally(pillars: List<PillarScore>, flags: List<RedFlag>, horizon: Horizon, weights: Map<Pillar, Double>?): Tally {
        val trade = layer(pillars, StrengthLayer.TRADE, weights)
        val invest = layer(pillars, StrengthLayer.INVEST, weights)
        val share = tradeShare(horizon)
        val raw = blend(trade, invest, share)
        val multiplier = flags.fold(1.0) { m, f -> m * f.multiplier }.coerceAtLeast(FLOOR)
        val cap = flags.mapNotNull { it.cap }.minOrNull() ?: 100
        val final = (raw * multiplier).coerceAtMost(cap.toDouble()).toInt().coerceIn(0, 100)

        val possible = Pillar.entries.sumOf { weightOf(it, weights) * if (it.layer == StrengthLayer.TRADE) share else 1 - share }
        val had = pillars.sumOf { ps ->
            ps.coverage * weightOf(ps.pillar, weights) * if (ps.pillar.layer == StrengthLayer.TRADE) share else 1 - share
        }
        val coverage = if (possible > 0) had / possible else 0.0
        val verdict = when {
            trade == null && invest == null -> Verdict.UNKNOWN
            coverage < 0.3 -> Verdict.UNKNOWN
            else -> verdict(final)
        }
        return Tally(trade, invest, raw, final, coverage, verdict)
    }

    /**
     * The score band-change alerts compare: never with insider filings, which are read only for
     * stocks the reader happens to look at, so that looking cannot move a band.
     */
    fun alertScore(i: StrengthInputs): BuyStrength =
        score(i.copy(insiderTrades = emptyList(), sast = emptyList(), pledge = null, insidersRead = false))

    /** Bands set so that a plain stock with nothing going for or against it reads neutral. */
    fun verdict(score: Int): Verdict = when {
        score >= 70 -> Verdict.STRONG
        score >= 58 -> Verdict.FAVOURABLE
        score > 42 -> Verdict.NEUTRAL
        score > 30 -> Verdict.WEAK
        else -> Verdict.AVOID
    }

    // ---- Assembly -----------------------------------------------------------------------

    private class Rule(val label: String, val weight: Double, val factor: Factor?)

    private fun rule(label: String, weight: Double, judge: () -> Pair<Double, String>?): Rule =
        Rule(label, weight, judge()?.let { (p, note) -> Factor(label, p.coerceIn(-1.0, 1.0), weight, note) })

    private fun pillar(p: Pillar, rules: List<Rule>): PillarScore {
        val possible = rules.sumOf { it.weight }
        val factors = rules.mapNotNull { it.factor }
        val had = factors.sumOf { it.weight }
        val score = if (had > 0) {
            (50 + 50 * factors.sumOf { it.points * it.weight } / had).toInt().coerceIn(0, 100)
        } else {
            null
        }
        return PillarScore(p, score, factors, if (possible > 0) had / possible else 0.0)
    }

    /** The two layers blended at [share] for the trade layer; 50 when neither was judged. */
    fun blend(trade: Int?, invest: Int?, share: Double): Double = when {
        trade != null && invest != null -> trade * share + invest * (1 - share)
        trade != null -> trade.toDouble()
        invest != null -> invest.toDouble()
        else -> 50.0
    }

    /**
     * One layer's score from its pillars: their weighted mean, or null when less than
     * [MIN_LAYER_COVERAGE] of the layer's weight had data. Public so the backtest can
     * re-weigh stored pillar scores without re-running every rule.
     */
    fun layer(pillars: List<PillarScore>, layer: StrengthLayer, weights: Map<Pillar, Double>? = null): Int? {
        val mine = pillars.filter { it.pillar.layer == layer }
        val possible = mine.sumOf { weightOf(it.pillar, weights) }
        // A pillar with half its rules counts for half its weight.
        val share = mine.associateWith { weightOf(it.pillar, weights) * it.coverage }
        val had = share.values.sum()
        if (possible <= 0 || had <= 0 || had / possible < MIN_LAYER_COVERAGE) return null
        return (mine.sumOf { (it.score ?: 0) * share.getValue(it) } / had).toInt()
    }

    private fun rules(p: Pillar, i: StrengthInputs, a: Alignment?): List<Rule> = when (p) {
        Pillar.ALIGNMENT -> alignmentRules(i, a)
        Pillar.FLOW -> flowRules(i)
        Pillar.ZONE -> zoneRules(i)
        Pillar.NEWS -> newsRules(i)
        Pillar.TREND -> trendRules(i)
        Pillar.OWNERSHIP -> ownershipRules(i)
        Pillar.QUALITY -> qualityRules(i)
        Pillar.VALUE -> valueRules(i)
        Pillar.GROWTH -> growthRules(i)
        Pillar.MOMENTUM -> momentumRules(i)
        Pillar.RESULTS -> resultsRules(i)
    }

    // ---- Shared readings ----------------------------------------------------------------

    private fun last(i: StrengthInputs): Double? = i.snapshot?.ltp ?: i.quote?.ltp ?: i.technicals?.last

    private fun vwap(i: StrengthInputs): Double? = i.snapshot?.vwap ?: i.quote?.vwap

    private fun dayChange(i: StrengthInputs): Double? = i.quote?.changePercent ?: i.snapshot?.let { s ->
        s.previousClose?.takeIf { it > 0 }?.let { (s.ltp - it) / it * 100.0 }
    }

    private fun lender(f: Fundamentals?): Boolean =
        f?.broadIndustry?.let { b -> listOf("Bank", "Finance", "NBFC").any { b.contains(it, true) } } == true

    fun alignment(i: StrengthInputs): Alignment? {
        val change = dayChange(i)
        val atr = i.technicals?.atrPercent?.takeIf { it > 0 }
        val up = change?.let { it >= 0 }
        val strong = if (change != null && atr != null) change / atr >= 0.5 else null
        val sector = i.sector?.takeIf { up != null }?.let { s -> (s.medianChangePercent >= 0) == up }
        val marketMove = i.market?.medianChangePercent ?: i.indexChangePercent
        val market = marketMove?.takeIf { up != null }?.let { m -> (m >= 0) == up }
        val price = last(i)
        val v = vwap(i)
        val above = if (price != null && v != null && v > 0) price > v else null
        val a = Alignment(strong, sector, market, above)
        return a.takeIf { it.known > 0 }
    }

    // ---- Trade layer --------------------------------------------------------------------

    private fun alignmentRules(i: StrengthInputs, a: Alignment?): List<Rule> {
        val change = dayChange(i)
        return listOf(
            rule("Four-point check", 3.0) {
                a?.takeIf { it.known >= 3 }?.let { al ->
                    val up = (change ?: 0.0) >= 0
                    // Agreement only helps a buyer when everything agrees upward.
                    val points = if (up) {
                        when (al.passed) {
                            4 -> 1.0
                            3 -> 0.6
                            2 -> 0.1
                            1 -> -0.3
                            else -> -0.6
                        }
                    } else {
                        // A falling stock in a falling sector and market: everything agrees, down.
                        -0.4 - 0.15 * al.checks.count { (label, ok) -> ok == true && label != "Above VWAP" }
                    }
                    points to "%d of %d checks line up%s".format(US, al.passed, al.known, if (up) "" else " on a down day")
                }
            },
            rule("Against the market", 1.5) {
                val c = change ?: return@rule null
                val m = i.market
                val base = m?.medianChangePercent ?: i.indexChangePercent ?: return@rule null
                val rel = c - base
                val what = if (m != null) "the market's median" else "the Nifty"
                (rel / 2.0) to "%+.1f points against %s (%+.2f%%)".format(US, rel, what, base)
            },
            rule("Against its sector", 1.0) {
                val s = i.sector ?: return@rule null
                val c = change ?: return@rule null
                val rel = c - s.medianChangePercent
                (rel / 2.0) to "%+.1f points against %s's median".format(US, rel, s.sector.label)
            },
            rule("VWAP", 1.5) {
                val price = last(i) ?: return@rule null
                val v = vwap(i)?.takeIf { it > 0 } ?: return@rule null
                val gap = (price - v) / v * 100
                when {
                    gap > 0.15 -> 1.0 to "%.2f%% above VWAP: the day's buyers are in profit".format(US, gap)
                    gap < -0.15 -> -1.0 to "%.2f%% below VWAP: the day's buyers are under water".format(US, -gap)
                    else -> 0.0 to "On VWAP"
                }
            },
        )
    }

    private fun flowRules(i: StrengthInputs): List<Rule> = listOf(
        rule("Futures OI", 2.0) {
            val f = i.futures ?: return@rule null
            val oi = f.oiChangePercent
            when (f.buildUp) {
                OiBuildUp.LONG_BUILD_UP -> 1.0 to "Long build-up: price up, open interest %+.1f%%".format(US, oi ?: 0.0)
                OiBuildUp.SHORT_COVERING -> 0.35 to "Short covering: price up as shorts close, often short-lived"
                OiBuildUp.SHORT_BUILD_UP -> -1.0 to "Short build-up: price down, open interest %+.1f%%".format(US, oi ?: 0.0)
                OiBuildUp.LONG_UNWINDING -> -0.5 to "Long unwinding: buyers leaving"
                null -> 0.0 to "Futures: no clear build-up yesterday"
            }
        },
        rule("Delivery", 1.5) {
            // In BE all is delivered by rule, which says nothing of the buyers.
            if (i.snapshot?.series == com.abhinavxt.newsforge.core.quote.NseSeries.BE) return@rule null
            val d = i.snapshot?.deliveryPercent ?: i.deliveryPercent ?: return@rule null
            val up = (dayChange(i) ?: i.technicals?.returns?.get("1W") ?: 0.0) >= 0
            when {
                d >= 60 && up -> 1.0 to "%.0f%% delivered on a rising day: buyers taking stock home".format(US, d)
                d >= 60 -> -0.6 to "%.0f%% delivered on a falling day: holders selling".format(US, d)
                d >= 40 -> (if (up) 0.3 else -0.2) to "%.0f%% delivered".format(US, d)
                else -> -0.3 to "Only %.0f%% delivered: mostly day trading".format(US, d)
            }
        },
        rule("Volume", 1.5) {
            val rv = i.quote?.relativeVolume
            val up = (dayChange(i) ?: 0.0) >= 0
            if (rv != null) {
                when {
                    rv >= 1.5 -> (if (up) 1.0 else -1.0) to "%.1f× normal volume on a %s day".format(US, rv, if (up) "rising" else "falling")
                    rv < 0.6 -> -0.2 to "%.1f× normal volume: little interest".format(US, rv)
                    else -> 0.0 to "%.1f× normal volume".format(US, rv)
                }
            } else {
                val t = i.technicals ?: return@rule null
                val ratio = t.volumeRatio ?: return@rule null
                val week = t.returns["1W"] ?: 0.0
                when {
                    ratio >= 1.5 -> (if (week >= 0) 1.0 else -1.0) to "Week's volume %.1f× normal, price %+.1f%%".format(US, ratio, week)
                    ratio < 0.6 -> -0.2 to "Week's volume %.1f× normal".format(US, ratio)
                    else -> 0.0 to "Week's volume %.1f× normal".format(US, ratio)
                }
            }
        },
        rule("Order book", 0.75) {
            i.snapshot?.buyShare?.let { s -> ((s - 0.5) * 4) to "%.0f%% of the resting book is bids".format(US, s * 100) }
        },
    )

    private fun zoneRules(i: StrengthInputs): List<Rule> {
        val z = if (i.bars.size >= 30) OrderBlocks.analyze(i.bars, last(i)) else null
        val price = last(i)
        return listOf(
            rule("Order block", 2.0) {
                val zone = z ?: return@rule null
                val ob = zone.active ?: return@rule 0.0 to "No live order block near the price"
                val dist = zone.distanceAtr ?: return@rule null
                when {
                    ob.bullish && dist <= 0.5 -> 1.0 to "At a live demand zone (%.1f ATR away)".format(US, dist)
                    ob.bullish && dist <= 2 -> 0.5 to "Above a live demand zone, %.1f ATR away".format(US, dist)
                    ob.bullish -> 0.1 to "Demand zone %.1f ATR below: far to stop out".format(US, dist)
                    dist <= 0.5 -> -1.0 to "Into a live supply zone: sellers waited here before"
                    dist <= 2 -> -0.5 to "Supply zone %.1f ATR above".format(US, dist)
                    else -> 0.0 to "Supply zone %.1f ATR above".format(US, dist)
                }
            },
            rule("Liquidity sweep", 1.0) {
                val zone = z ?: return@rule null
                when {
                    zone.reversal && zone.active?.bullish == true -> 1.0 to "Swept the lows at a demand zone: a classic turn"
                    zone.recentTrap?.bullish == true -> 0.6 to "Recently ran the lows and closed back above"
                    zone.recentTrap?.bullish == false -> -0.6 to "Recently ran the highs and closed back below"
                    else -> 0.0 to "No recent stop run"
                }
            },
            rule("Room to resistance", 1.0) {
                val zone = z ?: return@rule null
                val r = zone.resistance ?: return@rule null
                val atr = zone.atr?.takeIf { it > 0 } ?: return@rule null
                val p = price ?: return@rule null
                if (r <= p) return@rule 0.7 to "Above its last swing high"
                val room = (r - p) / atr
                when {
                    room >= 3 -> 0.6 to "%.1f ATR to the next swing high".format(US, room)
                    room >= 1 -> 0.0 to "%.1f ATR to the next swing high".format(US, room)
                    else -> -0.6 to "Swing high only %.1f ATR above".format(US, room)
                }
            },
        )
    }

    /** A story's pull fades by half every two days. */
    private fun recency(ageMs: Long): Double = exp(-ln(2.0) * ageMs / (2.0 * DAY_MS))

    private val HEAVY = setOf(Category.ORDER_WIN, Category.MERGER, Category.RESULTS, Category.REGULATORY, Category.RATING, Category.BLOCK_DEAL)

    private fun trust(category: Category): Double = newsTrust?.get(category) ?: 1.0

    private fun newsRules(i: StrengthInputs): List<Rule> {
        val week = i.stories.filter { i.nowMillis - it.publishedAt in 0..7 * DAY_MS }
        var net = 0.0
        var mass = 0.0
        for (s in week) {
            val tone = Tones.of(s.title, s.category)
            val sign = when (tone) {
                Tone.POSITIVE -> 1.0
                Tone.NEGATIVE -> -1.0
                Tone.NEUTRAL -> 0.0
            }
            val w = recency(i.nowMillis - s.publishedAt) *
                (if (s.category in HEAVY) 2.0 else 1.0) *
                (1.0 + 0.25 * (s.outlets - 1).coerceIn(0, 4))
            net += sign * w * trust(s.category)
            mass += w
        }
        // Trust scales the reading, not the mass, so it counts even when all the news is of one kind.
        val tone = if (mass > 0) net / mass else 0.0
        return listOf(
            rule("Tone", 2.0) {
                if (week.isEmpty()) return@rule null
                val pos = week.count { Tones.of(it.title, it.category) == Tone.POSITIVE }
                val neg = week.count { Tones.of(it.title, it.category) == Tone.NEGATIVE }
                tone to "This week: %d good, %d bad, %d neutral %s".format(
                    US, pos, neg, week.size - pos - neg, if (week.size == 1) "story" else "stories",
                )
            },
            rule("News and price", 1.5) {
                if (week.isEmpty() || abs(tone) < 0.25) return@rule null
                val move = dayChange(i) ?: i.technicals?.returns?.get("1W") ?: return@rule null
                when {
                    tone > 0 && move > 0.5 -> 1.0 to "Good news and the price agrees (%+.1f%%)".format(US, move)
                    tone > 0 && move < -0.5 -> -0.8 to "Good news sold (%+.1f%%): the market wanted more".format(US, move)
                    tone < 0 && move > 0.5 -> 0.6 to "Bad news shrugged off (%+.1f%%)".format(US, move)
                    tone < 0 && move < -0.5 -> -1.0 to "Bad news and the price agrees (%+.1f%%)".format(US, move)
                    else -> 0.0 to "The price has not reacted to the news yet"
                }
            },
            rule("Big story", 1.0) {
                val heavy = week.filter { it.category in HEAVY }.maxByOrNull { it.publishedAt } ?: return@rule null
                val t = Tones.of(heavy.title, heavy.category)
                val p = when (t) {
                    Tone.POSITIVE -> 0.8
                    Tone.NEGATIVE -> -0.8
                    Tone.NEUTRAL -> 0.0
                }
                p * trust(heavy.category) to "${heavy.category.label}: ${heavy.title.take(80)}"
            },
        )
    }

    private fun trendRules(i: StrengthInputs): List<Rule> {
        val t = i.technicals
        return listOf(
            rule("Averages", 2.0) {
                val tt = t ?: return@rule null
                val s20 = tt.sma20 ?: return@rule null
                val s50 = tt.sma50
                when {
                    s50 != null && tt.last > s20 && s20 > s50 -> 1.0 to "Above a rising 20-day average, itself above the 50"
                    tt.last > s20 -> 0.4 to "Above its 20-day average"
                    s50 != null && tt.last < s50 -> -1.0 to "Below its 20- and 50-day averages"
                    else -> -0.4 to "Below its 20-day average"
                }
            },
            rule("RSI", 1.0) {
                t?.rsi?.let { r ->
                    when {
                        r > 78 -> -0.5 to "RSI %.0f: stretched, late to chase".format(US, r)
                        r >= 55 -> 1.0 to "RSI %.0f: buyers in charge".format(US, r)
                        r >= 45 -> 0.0 to "RSI %.0f: undecided".format(US, r)
                        r >= 30 -> -0.7 to "RSI %.0f: sellers in charge".format(US, r)
                        else -> -0.3 to "RSI %.0f: oversold, still falling".format(US, r)
                    }
                }
            },
            rule("Scans", 1.5) {
                if (i.bars.isEmpty()) return@rule null
                val bull = i.scanHits.count { it.rule.side == com.abhinavxt.newsforge.core.scan.ScanSide.BULL }
                val bear = i.scanHits.count { it.rule.side == com.abhinavxt.newsforge.core.scan.ScanSide.BEAR }
                if (bull + bear == 0) return@rule 0.0 to "No scan fires"
                (0.4 * bull - 0.4 * bear) to "Scans: " + i.scanHits.take(3).joinToString { it.rule.name }
            },
            // The one price effect the backtest found in both universes and both halves:
            // a big day tends to give a little back over the next sessions.
            rule("Day's stretch", 0.8) {
                val bars = i.bars.takeIf { it.size >= 2 } ?: return@rule null
                val prev = bars[bars.size - 2].close.takeIf { it > 0 } ?: return@rule null
                val last = i.quote?.ltp ?: t?.last ?: bars.last().close
                val day = (last - prev) / prev * 100
                // Falls the whole market shared came back far more than ones the stock had to itself.
                val marketMove = i.market?.medianChangePercent ?: i.indexChangePercent
                when {
                    day <= -4 && marketMove != null && marketMove <= -1 ->
                        0.6 to "Down %.1f%% with the whole market (%+.1f%%): shared falls bounce most often".format(US, -day, marketMove)
                    day <= -4 && marketMove != null && marketMove > 0 ->
                        -0.3 to "Down %.1f%% while the market rose: lone falls tend to drift lower".format(US, -day)
                    day >= 5 -> -0.6 to "Up %.1f%% today: big days tend to give some back".format(US, day)
                    day >= 3 -> -0.3 to "Up %.1f%% today: a little stretched".format(US, day)
                    day <= -5 -> 0.4 to "Down %.1f%% today: big falls tend to bounce a little".format(US, -day)
                    day <= -3 -> 0.2 to "Down %.1f%% today".format(US, -day)
                    else -> null
                }
            },
        )
    }

    // ---- Invest layer -------------------------------------------------------------------

    private fun ownershipRules(i: StrengthInputs): List<Rule> {
        val f = i.fundamentals
        val since = i.nowMillis - 90 * DAY_MS
        val insiders = i.insiderTrades.filter { it.symbol == i.symbol && (it.filedAtMillis ?: 0L) >= since && it.promoter }
        val sast = i.sast.filter { it.symbol == i.symbol }
        val deals = i.bulkDeals.filter { it.symbol == i.symbol }
        return listOf(
            rule("Promoter stake", 2.0) {
                val held = f?.promoterHolding ?: return@rule null
                val change = f.promoterChange ?: 0.0
                val steady = if (f.promoterChange != null) ", steady" else ""
                when {
                    change <= -3 -> -1.0 to "Promoters cut their stake by %.1f points in a year".format(US, -change)
                    change <= -1 -> -0.5 to "Promoters sold %.1f points in a year".format(US, -change)
                    change >= 1 -> 0.9 to "Promoters added %.1f points in a year (now %.1f%%)".format(US, change, held)
                    held >= 50 -> 0.3 to "Promoters hold %.1f%%%s".format(US, held, steady)
                    else -> 0.0 to "Promoters hold %.1f%%%s".format(US, held, steady)
                }
            },
            rule("Insider trades", 2.0) {
                if (insiders.isEmpty()) return@rule null
                val bought = insiders.filter { it.buy == true && it.mode.contains("market", true) }.sumOf { it.valueRupees ?: 0.0 }
                val sold = insiders.filter { it.buy == false }.sumOf { it.valueRupees ?: 0.0 }
                when {
                    bought > 0 && bought >= sold -> 1.0 to "Promoters bought ₹%s on the open market in 90 days".format(US, crore(bought))
                    sold > bought * 3 && sold > 0 -> -0.8 to "Promoters sold ₹%s in 90 days".format(US, crore(sold))
                    else -> 0.0 to "Promoter trades in 90 days, mixed"
                }
            },
            rule("Big holders", 1.5) {
                if (sast.isEmpty()) return@rule null
                val adds = sast.count { it.acquisition }
                val cuts = sast.size - adds
                ((adds - cuts) * 0.5) to "%d stake increase%s and %d cut%s past 5%%".format(
                    US, adds, if (adds == 1) "" else "s", cuts, if (cuts == 1) "" else "s",
                )
            },
            rule("Bulk deals", 1.0) {
                if (deals.isEmpty()) return@rule null
                val net = deals.sumOf { if (it.buy) it.valueRupees else -it.valueRupees }
                val gross = deals.sumOf { it.valueRupees }.takeIf { it > 0 } ?: return@rule null
                (net / gross) to "Bulk and block deals net %s ₹%s".format(US, if (net >= 0) "bought" else "sold", crore(abs(net)))
            },
            rule("Institutions", 1.0) {
                val fii = f?.fiiHolding ?: return@rule null
                val dii = f.diiHolding ?: 0.0
                val inst = fii + dii
                when {
                    inst >= 35 -> 0.3 to "Institutions hold %.0f%%: well researched, well owned".format(US, inst)
                    inst < 5 -> -0.2 to "Institutions hold only %.1f%%".format(US, inst)
                    else -> 0.0 to "Institutions hold %.0f%%".format(US, inst)
                }
            },
        )
    }

    private fun qualityRules(i: StrengthInputs): List<Rule> {
        val f = i.fundamentals
        val lender = lender(f)
        return listOf(
            rule("ROE", 2.0) {
                f?.roe?.let { roe ->
                    when {
                        roe >= 20 -> 1.0 to "ROE %.1f%%".format(US, roe)
                        roe >= 15 -> 0.5 to "ROE %.1f%%".format(US, roe)
                        roe >= 10 -> 0.0 to "ROE %.1f%%: average".format(US, roe)
                        else -> -0.8 to "ROE %.1f%%: low".format(US, roe)
                    }
                }
            },
            rule("ROCE", if (lender) 0.0 else 1.5) {
                f?.roce?.takeIf { !lender }?.let { r ->
                    when {
                        r >= 20 -> 1.0 to "ROCE %.1f%%".format(US, r)
                        r >= 12 -> 0.3 to "ROCE %.1f%%".format(US, r)
                        else -> -0.7 to "ROCE %.1f%%: low".format(US, r)
                    }
                }
            },
            rule("Steady returns", 1.0) {
                val hist = f?.roeHistory?.values?.toList()?.takeIf { it.size >= 2 } ?: return@rule null
                val lo = hist.min()
                when {
                    lo >= 15 -> 0.8 to "ROE above 15%% in every period shown".format(US)
                    lo < 5 -> -0.5 to "ROE fell to %.0f%% in one period".format(US, lo)
                    else -> 0.0 to "ROE between %.0f%% and %.0f%%".format(US, lo, hist.max())
                }
            },
        )
    }

    private fun valueRules(i: StrengthInputs): List<Rule> {
        val f = i.fundamentals
        val pe = f?.pe ?: i.snapshot?.pe
        val sectorPe = i.snapshot?.sectorPe
        return listOf(
            rule("P/E vs sector", 2.0) {
                if (pe == null) return@rule if (f != null) -0.4 to "No P/E: losses, or not reported" else null
                if (pe <= 0) return@rule -0.6 to "Losing money"
                if (sectorPe == null || sectorPe <= 0) return@rule null
                val ratio = pe / sectorPe
                when {
                    ratio < 0.7 -> 0.9 to "P/E %.1f against the sector's %.1f: cheap to peers".format(US, pe, sectorPe)
                    ratio < 0.9 -> 0.4 to "P/E %.1f against the sector's %.1f".format(US, pe, sectorPe)
                    ratio > 1.6 -> -0.8 to "P/E %.1f against the sector's %.1f: dear to peers".format(US, pe, sectorPe)
                    ratio > 1.2 -> -0.3 to "P/E %.1f against the sector's %.1f".format(US, pe, sectorPe)
                    else -> 0.0 to "P/E %.1f, near the sector's %.1f".format(US, pe, sectorPe)
                }
            },
            rule("Earnings yield", 1.0) {
                val p = pe?.takeIf { it > 0 } ?: return@rule null
                val ey = 100.0 / p
                when {
                    ey >= 6 -> 0.8 to "Earnings yield %.1f%%".format(US, ey)
                    ey >= 3 -> 0.0 to "Earnings yield %.1f%%".format(US, ey)
                    ey >= 1.5 -> -0.4 to "Earnings yield %.1f%%: priced for growth".format(US, ey)
                    else -> -0.8 to "Earnings yield %.1f%%: priced for perfection".format(US, ey)
                }
            },
            rule("Price to book", 1.0) {
                val pb = f?.priceToBook ?: return@rule null
                val roe = f.roe ?: return@rule null
                // Book is worth what it earns: P/B over ROE in tens is the honest comparison.
                val fair = roe / 10.0
                when {
                    pb < fair * 0.7 -> 0.7 to "P/B %.1f for %.0f%% ROE: cheap for its returns".format(US, pb, roe)
                    pb > fair * 2.5 -> -0.6 to "P/B %.1f for %.0f%% ROE: rich".format(US, pb, roe)
                    else -> 0.0 to "P/B %.1f for %.0f%% ROE".format(US, pb, roe)
                }
            },
            rule("Dividend", 0.5) {
                f?.dividendYield?.let { y ->
                    if (y >= 2) 0.6 to "Dividend yield %.1f%%".format(US, y) else 0.0 to "Dividend yield %.1f%%".format(US, y)
                }
            },
        )
    }

    private fun growthRules(i: StrengthInputs): List<Rule> {
        val f = i.fundamentals
        return listOf(
            rule("Sales, last 12 months", 1.5) {
                f?.salesGrowth?.get("TTM")?.let { g ->
                    stepped(g, 15.0, 8.0) to "Sales %+.0f%% over the last twelve months".format(US, g)
                }
            },
            rule("Profit, last 12 months", 1.0) {
                f?.profitGrowth?.get("TTM")?.let { g ->
                    stepped(g, 20.0, 8.0) to "Profit %+.0f%% over the last twelve months".format(US, g)
                }
            },
            rule("Latest ${Periods.noun(f?.quarters.orEmpty())}", 1.5) {
                val p = f?.profitYoY ?: return@rule null
                val s = f.salesYoY
                val pts = when {
                    p >= 20 && (s == null || s >= 8) -> 1.0
                    p >= 10 -> 0.5
                    p <= -15 -> -1.0
                    p < 0 -> -0.4
                    else -> 0.0
                }
                val span = Periods.noun(f.quarters).replaceFirstChar(Char::uppercase)
                pts to (if (s != null) "%s: sales %+.0f%%, profit %+.0f%% on a year ago".format(US, span, s, p)
                else "%s: profit %+.0f%% on a year ago".format(US, span, p))
            },
            rule("Profit streak", 1.0) {
                val q = f?.quarters.orEmpty()
                // Each of the last four quarters against the same one a year before; two half years are not four.
                val four = Periods.trailingYear(q)?.takeIf { it.size == 4 } ?: return@rule null
                val up = four.map { now ->
                    val then = Periods.yearBefore(q, now)?.netProfit ?: return@rule null
                    (now.netProfit ?: return@rule null) > then
                }.count { it }
                val points = when (up) {
                    4 -> 1.0
                    3 -> 0.4
                    2 -> 0.0
                    else -> -0.6
                }
                points to "Profit grew on the year in %d of the last 4 quarters".format(US, up)
            },
        )
    }

    /** The return over the five months ending a month ago: the last month tends to reverse, so it is left out. */
    fun earlierReturn(closes: List<Double>): Double? {
        val from = closes.getOrNull(closes.size - 127)?.takeIf { it > 0 } ?: return null
        return (closes[closes.size - 22] / from - 1) * 100
    }

    private fun stepped(v: Double, good: Double, fair: Double): Double = when {
        v >= good -> 1.0
        v >= fair -> 0.5
        v >= 0 -> 0.0
        else -> -0.8
    }

    private fun momentumRules(i: StrengthInputs): List<Rule> {
        val t = i.technicals
        return listOf(
            rule("Six months", 1.5) {
                t?.returns?.get("6M")?.let { r -> (r / 25.0) to "%+.0f%% in six months".format(US, r) }
            },
            // The past month is left out: it tends to reverse, while 2–12 months tends to persist.
            rule("Twelve months", 1.0) {
                val y = t?.returns?.get("1Y") ?: return@rule null
                val m = t.returns["1M"] ?: 0.0
                val r = (1 + y / 100) / (1 + m / 100) * 100 - 100
                (r / 40.0) to "%+.0f%% over the year before last month".format(US, r)
            },
            rule("Lead over the Nifty", 1.5) {
                val nifty = i.indexEarlierReturn ?: return@rule null
                val lead = (earlierReturn(i.bars.map { it.close }) ?: return@rule null) - nifty
                (lead / 25.0) to "%+.0f points against the Nifty over five months, before the last one".format(US, lead)
            },
            rule("200-day average", 1.5) {
                val s = t?.sma200 ?: return@rule null
                val gap = (t.last - s) / s * 100
                when {
                    gap > 35 -> 0.2 to "%.0f%% above its 200-day average: stretched".format(US, gap)
                    gap > 0 -> 1.0 to "%.0f%% above its 200-day average".format(US, gap)
                    gap > -10 -> -0.4 to "%.0f%% below its 200-day average".format(US, -gap)
                    else -> -1.0 to "%.0f%% below its 200-day average".format(US, -gap)
                }
            },
            // Calmer stocks have paid better for their risk than wild ones (the low-volatility effect).
            rule("Volatility", 0.8) {
                t?.atrPercent?.let { a ->
                    when {
                        a <= 1.8 -> 0.6 to "Calm: a typical day moves %.1f%%".format(US, a)
                        a <= 3.0 -> 0.0 to "A typical day moves %.1f%%".format(US, a)
                        a <= 4.5 -> -0.4 to "Volatile: a typical day moves %.1f%%".format(US, a)
                        else -> -0.8 to "Very volatile: a typical day moves %.1f%%".format(US, a)
                    }
                }
            },
            rule("52-week high", 1.0) {
                t?.belowHighPercent?.let { b ->
                    when {
                        b <= 5 -> 1.0 to "Within %.1f%% of its 52-week high".format(US, b)
                        b <= 15 -> 0.4 to "%.0f%% below its 52-week high".format(US, b)
                        b <= 35 -> -0.3 to "%.0f%% below its 52-week high".format(US, b)
                        else -> -0.8 to "%.0f%% below its 52-week high".format(US, b)
                    }
                }
            },
        )
    }

    private fun resultsRules(i: StrengthInputs): List<Rule> {
        val latest = i.results.maxByOrNull { it.publishedAt }?.takeIf { i.nowMillis - it.publishedAt <= 75 * DAY_MS }
        val past = i.results.filter { it.dayMovePercent != null }
        return listOf(
            rule("Last results", 2.0) {
                val r = latest ?: return@rule null
                val day = r.dayMovePercent ?: return@rule null
                val week = r.weekMovePercent
                val held = week != null && (week >= day * 0.5) == (day > 0)
                when {
                    day >= 3 && held -> 1.0 to "Rose %+.1f%% on results and held it (%+.1f%% a week on)".format(US, day, week)
                    day >= 3 -> 0.3 to "Rose %+.1f%% on results, then gave some back".format(US, day)
                    day <= -3 && week != null && week <= day * 0.5 -> -1.0 to "Fell %.1f%% on results and stayed down".format(US, -day)
                    day <= -3 -> -0.4 to "Fell %.1f%% on results, partly recovered".format(US, -day)
                    else -> 0.0 to "Results moved it %+.1f%%".format(US, day)
                }
            },
            rule("Results record", 1.0) {
                if (past.size < 2) return@rule null
                val ups = past.count { (it.dayMovePercent ?: 0.0) > 0 }
                ((ups.toDouble() / past.size - 0.5) * 1.6) to "Rose after %d of its last %d results".format(US, ups, past.size)
            },
        )
    }

    // ---- Red flags ----------------------------------------------------------------------

    fun redFlags(i: StrengthInputs): List<RedFlag> {
        val out = ArrayList<RedFlag>()
        i.surveillance?.let {
            out += RedFlag("Surveillance", "$it: higher margins, often a thinly bought run-up", 0.7, cap = 40)
        }
        i.pledge?.pledgedPercent?.let { p ->
            when {
                p >= 50 -> out += RedFlag("Heavy pledge", "%.0f%% of promoter shares pledged: a fall can force sales".format(US, p), 0.75, cap = 45)
                p >= 20 -> out += RedFlag("Pledged shares", "%.0f%% of promoter shares pledged".format(US, p), 0.9)
                else -> Unit
            }
        }
        if (i.fnoBan) out += RedFlag("F&O ban", "Open interest past 95% of its limit: no fresh derivative positions", 0.85)
        else i.limitUse?.takeIf { it >= 80 }?.let {
            out += RedFlag("Near F&O ban", "Open interest at %.0f%% of its limit".format(US, it), 0.95)
        }
        i.snapshot?.toUpperCircuitPercent?.takeIf { it < 2 }?.let {
            out += RedFlag("Near upper circuit", "%.1f%% from the limit: buyers can be locked in".format(US, it), 0.85)
        }
        i.priceBand?.takeIf { it <= 5 }?.let {
            out += RedFlag("%.0f%% circuit band".format(US, it), "A tight band can freeze the stock with you in it", 0.92)
        }
        val promoterChange = i.fundamentals?.promoterChange
        val since = i.nowMillis - 90 * DAY_MS
        val sold = i.insiderTrades.filter { it.symbol == i.symbol && it.promoter && it.buy == false && (it.filedAtMillis ?: 0L) >= since }
            .sumOf { it.valueRupees ?: 0.0 }
        if ((promoterChange != null && promoterChange <= -5) || sold >= 50 * 1e7) {
            out += RedFlag("Promoters selling", "Heavy promoter selling", 0.85)
        }
        // [events] are the same calendar rows, read only where no meetings were passed.
        val meetings = i.meetings.ifEmpty {
            i.events.filter { it.symbol == i.symbol && it.type == EventType.RESULTS }.map { ResultsMeeting(it.dateMillis, i.nowMillis, it.title) }
        }
        ResultsDays.of(meetings, i.nowMillis)[Formula.Fact.RESULTS_IN]?.takeIf { it <= 2 }?.let { days ->
            val title = meetings.first { CalendarGrouping.daysAway(it.dateMillis, i.nowMillis) == days.toLong() }.title
            out += RedFlag("Results due", "$title: a gap either way if held across it", 0.92)
        }
        return out
    }

    private fun crore(rupees: Double): String {
        val cr = rupees / 1e7
        return when {
            cr >= 100 -> "%,.0f Cr".format(US, cr)
            cr >= 1 -> "%.1f Cr".format(US, cr)
            else -> "%.0f L".format(US, rupees / 1e5)
        }
    }
}
