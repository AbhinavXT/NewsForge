package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanInput
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.ScanSide
import java.time.Instant
import java.time.LocalDate

/**
 * The ready-made lists of the home page, in their default order.
 *
 * [id] is what preferences keep, so it must never change. A list with [rules] is judged on saved
 * company figures ([HomeLists.fromPages]); one without, on the day's index rows ([HomeLists.fromRows]).
 */
enum class HomeList(val id: String, val label: String, val about: String, ruleIds: List<String> = emptyList(), formula: String? = null) {
    MOST_ACTIVE("most-active", "Most traded", "Biggest value traded today: shares traded times the last price."),
    BULLISH("intraday-bullish", "Bullish today", "Up on the day, above the open, and in the top fifth of the day's range."),
    BEARISH("intraday-bearish", "Bearish today", "Down on the day, below the open, and in the bottom fifth of the day's range."),
    GAP_UP("gap-up", "Gap up", "Opened at least 1% above the previous day's high, or its close where the high is not known."),
    GAP_DOWN("gap-down", "Gap down", "Opened at least 1% below the previous day's low, or its close where the low is not known."),
    NEAR_LOW("near-52w-low", "Near 52-week low", "Within 5% of the 52-week low, or at it."),
    NEAR_HIGH("near-52w-high", "Near 52-week high", "Within 5% of the 52-week high, or at it."),
    RECOVERY("recovery", "Bouncing back", "Was down 3% or more at the day's low and is now at least 2% above that low."),
    OPEN_HIGH("high-near-open", "Opened at the high", "The day's high is within 0.1% of the open."),
    OPEN_LOW("low-near-open", "Opened at the low", "The day's low is within 0.1% of the open."),
    DEBT_FREE("debt-free", "Debt-free and growing", "Almost no borrowing, with sales and profit growing.", listOf("debt-free")),
    QUALITY_VALUE("quality-value", "Quality at a fair price", "High returns, little debt, and a price below our fair value.", listOf("quality-price")),
    DIVIDEND_CASH("dividend-cash", "Cash-backed dividends", "Steady dividends from a company whose profit arrives as cash.", listOf("dividends", "cash")),
    QUALITY_COMPOUNDERS("quality-compounders", "Coffee Can", "Ten years of sales growth and high returns.", listOf("coffee-can")),
    GROWTH("growth", "Profits picking up", "Latest quarter's sales up over 15% and profit up over 25% on a year ago, with last year's operating margin over 10%.", listOf("picking-up")),
    GROWTH_QUALITY(
        "growth-quality", "Growth with quality", "Sales and profit up over 15% a year, return on capital over 18% and debt under half of equity.",
        formula = "salesgrowth > 15 and profitgrowth > 15 and roce > 18 and debtequity < 0.5 sort by profitgrowth",
    ),
    SMALL_GROWTH(
        "small-cap-growth", "Small cap growth", "Market value under ₹5,000 crore and profit up over 15% a year.",
        formula = "mcap < 5000 and profitgrowth > 15 sort by profitgrowth",
    ),
    LARGE_STABLE(
        "large-cap-stability", "Large cap stability", "Market value over ₹50,000 crore, return on equity over 12% and debt under half of equity.",
        formula = "mcap > 50000 and debtequity < 0.5 and roe > 12 sort by mcap",
    ),
    MARKET_CAP("market-cap", "Biggest companies", "Largest market value first.", formula = "mcap > 0 sort by mcap"),
    LOW_PE("low-pe", "Lowest P/E", "Lowest price to earnings first; loss makers are left out.", formula = "pe > 0 sort by pe asc"),
    ;

    /** All must hold; the first one's "sort by" orders the list. Pass these to FactsRepository for the figures. */
    val rules: List<ScanRule> = ruleIds.map { wanted -> ScanRule.SCREENS.single { it.id == ScanRule.SCREEN_PREFIX + wanted } } +
        listOfNotNull(
            formula?.let {
                ScanRule("home:$id", label, emptyList(), formula = (Formula.parse(it) as Formula.Parsed.Ok).query, bias = ScanSide.BULL, note = about)
            },
        )

    val fromPages: Boolean get() = rules.isNotEmpty()

    companion object {
        fun byId(id: String): HomeList? = entries.firstOrNull { it.id == id }
    }
}

/** The range of the session before a row's, when the phone holds it. Build it with [before]. */
data class PriorDay(val day: LocalDate, val high: Double, val low: Double) {
    companion object {
        /**
         * The latest of [bars] dated before [day], the trading day the live row is of (not the clock's
         * today: at a weekend the row is still Friday's). Bars on or after [day] are never taken.
         */
        fun before(bars: List<Candle>, day: LocalDate): PriorDay? = bars
            .filter { it.day() < day }
            .maxByOrNull { it.openTimeMillis }
            ?.let { PriorDay(it.day(), it.high, it.low) }
    }
}

internal fun Candle.day(): LocalDate = Instant.ofEpochMilli(openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()

/**
 * A stock on a list. [figure] is what ordered it: rupees traded for [HomeList.MOST_ACTIVE], the
 * "sort by" value for company lists, and a percentage for the other price lists.
 */
data class HomeEntry(val symbol: String, val figure: Double?)

/** [considered] of the [universe] stocks had what the list needs to be judged: "42 of 500". */
data class HomeListResult(val entries: List<HomeEntry>, val considered: Int, val universe: Int) {
    /**
     * Too few saved company pages for a company list to say much: under 60% of the universe, rounded
     * up, or under [HomeLists.MIN_PAGES] where that is fewer. Not all, since some symbols (an ETF)
     * never have a page.
     */
    val tooFewPages: Boolean get() = considered < minOf(HomeLists.MIN_PAGES, (universe * 3 + 4) / 5)
}

object HomeLists {

    const val TOP = 5
    const val MIN_PAGES = 25

    private const val NEAR_YEAR_PERCENT = 5.0
    /** How far past its 52-week extreme a price may be before the row's year range is taken as stale. */
    private const val YEAR_SLACK_PERCENT = 2.0
    /** How far outside the prior day's range the previous close may be: it is an average of late trades. */
    private const val PRIOR_SLACK = 0.005
    private const val RANGE_EDGE = 0.2
    private const val GAP_PERCENT = 1.0
    private const val FALL_PERCENT = 3.0
    private const val BOUNCE_PERCENT = 2.0
    private const val AT_OPEN_PERCENT = 0.1
    private const val EPSILON = 1e-9

    /**
     * A price list over [universe], best first, ties by symbol. A stock lacking a figure the list
     * reads, zero counting as lacking, is neither listed nor counted as considered.
     * [priorDays] is read by the gap lists only, and one is used only if the row's previous close
     * lies within its range, so that a missing newest file or prices from before a split are not
     * gaps. Give [day], the trading day the rows are of, to also drop one that is not of the session
     * before it. Without a usable one the gap is from the previous close.
     */
    fun fromRows(
        list: HomeList,
        universe: Collection<String>,
        rows: Map<String, DeskPayload>,
        priorDays: Map<String, PriorDay> = emptyMap(),
        top: Int = TOP,
        day: LocalDate? = null,
    ): HomeListResult {
        require(!list.fromPages) { "${list.id} is judged on company figures" }
        val symbols = universe.toSet()
        val session = day?.let { generateSequence(it.minusDays(1)) { d -> d.minusDays(1) }.first(MarketClock::isTradingDay) }
        var considered = 0
        val found = symbols.mapNotNull { symbol ->
            val row = rows[symbol] ?: return@mapNotNull null
            val prior = priorDays[symbol]?.takeIf { (session == null || it.day == session) && fits(it, row) }
            val judged = judge(list, row, prior) ?: return@mapNotNull null
            considered++
            judged.figure?.let { HomeEntry(symbol, it) }
        }
        val ascending = list in setOf(HomeList.NEAR_LOW, HomeList.NEAR_HIGH, HomeList.BEARISH, HomeList.GAP_DOWN, HomeList.OPEN_HIGH)
        return HomeListResult(ordered(found, ascending).take(top), considered, symbols.size)
    }

    /**
     * A company list over [universe]. [figures] is what FactsRepository gives for [HomeList.rules];
     * a stock with no saved page has none there. Only a stock with every figure the list reads is
     * counted as considered.
     */
    fun fromPages(
        list: HomeList,
        universe: Collection<String>,
        figures: Map<String, Map<Formula.Fact, Double>>,
        nowMillis: Long,
        top: Int = TOP,
    ): HomeListResult {
        require(list.fromPages) { "${list.id} is judged on price rows" }
        val symbols = universe.toSet()
        // The screens read no price; a formula still needs a bar to stand on.
        val bar = listOf(Candle(nowMillis, 0.0, 0.0, 0.0, 0.0, 0.0))
        val sort = list.rules.first().formula?.sort
        val needed = list.rules.flatMap { it.formula!!.operands }
        var considered = 0
        val found = symbols.mapNotNull { symbol ->
            val own = figures[symbol] ?: return@mapNotNull null
            val input = ScanInput(bar, own, nowMillis = nowMillis)
            if (needed.any { Formula.value(it, input, 0) == null }) return@mapNotNull null
            considered++
            if (!list.rules.all { Formula.judge(it.formula!!, input, 0) == true }) return@mapNotNull null
            HomeEntry(symbol, sort?.let { Formula.value(it, input, 0) })
        }
        return HomeListResult(ordered(found, list.rules.first().formula?.ascending == true).take(top), considered, symbols.size)
    }

    private fun ordered(entries: List<HomeEntry>, ascending: Boolean): List<HomeEntry> {
        val figure = compareBy<HomeEntry, Double?>(nullsLast(if (ascending) naturalOrder() else reverseOrder())) { it.figure }
        return entries.sortedWith(figure.thenBy { it.symbol })
    }

    /** Null when the row cannot be judged; a null [Judged.figure] when it was and does not match. */
    private class Judged(val figure: Double?)

    private fun fits(prior: PriorDay, row: DeskPayload): Boolean {
        val close = row.previousClose.positive() ?: return false
        val high = prior.high.positive() ?: return false
        val low = prior.low.positive() ?: return false
        return close >= low * (1 - PRIOR_SLACK) && close <= high * (1 + PRIOR_SLACK)
    }

    private fun judge(list: HomeList, row: DeskPayload, prior: PriorDay?): Judged? {
        val last = row.ltp.positive() ?: return null
        return when (list) {
            HomeList.MOST_ACTIVE -> {
                val volume = row.volume?.takeIf { it > 0 } ?: return null
                Judged(volume * last)
            }
            HomeList.BULLISH, HomeList.BEARISH -> {
                val previous = row.previousClose.positive() ?: return null
                val open = row.dayOpen.positive() ?: return null
                val high = row.dayHigh.positive() ?: return null
                val low = row.dayLow.positive() ?: return null
                // No range, as at a circuit or before a second trade: there is no place in it.
                if (high <= low) return Judged(null)
                val place = (last - low) / (high - low)
                val holds = if (list == HomeList.BULLISH) {
                    last > previous && last > open && place >= 1 - RANGE_EDGE - EPSILON
                } else {
                    last < previous && last < open && place <= RANGE_EDGE + EPSILON
                }
                Judged(percent(last, previous).takeIf { holds })
            }
            HomeList.GAP_UP -> {
                val open = row.dayOpen.positive() ?: return null
                val from = prior?.high ?: row.previousClose.positive() ?: return null
                Judged(percent(open, from).takeIf { it >= GAP_PERCENT - EPSILON })
            }
            HomeList.GAP_DOWN -> {
                val open = row.dayOpen.positive() ?: return null
                val from = prior?.low ?: row.previousClose.positive() ?: return null
                Judged(percent(open, from).takeIf { it <= -GAP_PERCENT + EPSILON })
            }
            HomeList.NEAR_LOW -> {
                val year = row.yearLow.positive() ?: return null
                val above = percent(last, year)
                if (above < -YEAR_SLACK_PERCENT - EPSILON) return null
                Judged(above.takeIf { it <= NEAR_YEAR_PERCENT + EPSILON })
            }
            HomeList.NEAR_HIGH -> {
                val year = row.yearHigh.positive() ?: return null
                // How far below; a little under zero when the row's year range lags the price.
                val below = -percent(last, year)
                if (below < -YEAR_SLACK_PERCENT - EPSILON) return null
                Judged(below.takeIf { it <= NEAR_YEAR_PERCENT + EPSILON })
            }
            HomeList.RECOVERY -> {
                val previous = row.previousClose.positive() ?: return null
                val low = row.dayLow.positive() ?: return null
                val bounce = percent(last, low)
                Judged(bounce.takeIf { percent(low, previous) <= -FALL_PERCENT + EPSILON && it >= BOUNCE_PERCENT - EPSILON })
            }
            HomeList.OPEN_HIGH, HomeList.OPEN_LOW -> {
                val open = row.dayOpen.positive() ?: return null
                val high = row.dayHigh.positive() ?: return null
                val low = row.dayLow.positive() ?: return null
                if (high <= low) return Judged(null)
                val gap = if (list == HomeList.OPEN_HIGH) percent(high, open) else -percent(low, open)
                // Ordered by the move away from the open since.
                Judged(percent(last, open).takeIf { gap <= AT_OPEN_PERCENT + EPSILON })
            }
            else -> null
        }
    }

    private fun Double?.positive(): Double? = this?.takeIf { it > 0 && it.isFinite() }

    private fun percent(now: Double, then: Double) = (now - then) / then * 100.0
}
