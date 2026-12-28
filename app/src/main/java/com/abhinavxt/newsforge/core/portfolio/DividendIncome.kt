package com.abhinavxt.newsforge.core.portfolio

import com.abhinavxt.newsforge.core.research.Holding
import java.time.LocalDate

/**
 * One holding's dividends. A null figure is not known (no data for the stock, no buy price, no
 * price); 0 is known: the stock paid nothing in the last twelve months.
 */
data class HoldingIncome(
    val symbol: String,
    val shares: Double,
    val costPerShare: Double?,
    /** The next announced dividend with a stated amount. */
    val next: Payout?,
    /** The next announced dividend whose amount is not stated, when it comes before [next] or there is no [next]. */
    val nextUnpriced: LocalDate?,
    /** Rupees paid in the last twelve months on one of today's shares, after splits and bonuses. */
    val trailingPerShare: Double?,
    val expected12m: Double?,
    val yieldOnCost: Double?,
    val yieldOnPrice: Double?,
    /** Dividends in the last twelve months whose amount is not stated: [trailingPerShare] leaves them out. */
    val unpricedLastYear: Int = 0,
    /** A demerger in the last twelve months: last year's payouts may not repeat. */
    val demergedLastYear: Boolean = false,
    /**
     * [expected12m] and the yields are a floor: some of the last year's dividends have no stated
     * amount, or the dates read so far do not reach a year back.
     */
    val floor: Boolean = false,
    /** Shares a split or bonus before [next]'s ex-date turns one of today's into; null when none does. */
    val nextFactor: Double? = null,
    val nextAfterBonus: Boolean = false,
)

data class IncomeSummary(
    val rows: List<HoldingIncome>,
    /** Announced dividends with stated amounts, on the shares that will be held on each ex-date. */
    val announced: List<DividendLine>,
    /** Announced dividends with no stated amount: (symbol, ex-date). */
    val announcedUnpriced: List<Pair<String, LocalDate>>,
    /** Sum over the holdings whose figure is known; null when none is. */
    val expected12m: Double?,
    /** Tradebook dividends with an ex-date in this financial year; null without a tradebook. */
    val receivedThisFy: Double?,
    /** Over the costed holdings with known income only. */
    val yieldOnCost: Double?,
    /** Some holding counted in [yieldOnCost] is a floor, so it is one too. */
    val yieldFloor: Boolean,
    /** Holdings left out of [yieldOnCost]: no buy price, or income not known. */
    val yieldLeftOut: Int,
    /** Held symbols with no dividend data: shown as not known, never as ₹0. */
    val notKnown: List<String>,
    /** Held symbols whose figure is a floor: unstated amounts in the last year, or a short read. */
    val partial: List<String>,
)

/** A portfolio's dividend income from what NSE's corporate actions say. Pure; the caller supplies the data. */
object DividendIncome {

    /**
     * [holdings] maps a symbol to (shares, cost a share or null). [events] are the known companies'
     * actions; [covered] the span of dates the store has read for the whole market, null when none.
     * With [covered] null, [events] are taken as complete for the symbols they hold (as when read
     * per company back to the first buy). With [covered] set, only a span reaching from a year ago to
     * [today] settles the last year: a symbol absent from [events] then pays nothing; with a shorter
     * span it is not known, or a floor when what was read already shows a payout. Never 0 unread.
     */
    fun summary(
        holdings: Map<String, Pair<Double, Double?>>,
        events: Map<String, ShareEvents>,
        covered: ClosedRange<LocalDate>?,
        prices: Map<String, Double>,
        received: List<DividendLine>?,
        today: LocalDate,
    ): IncomeSummary {
        val yearAgo = today.minusYears(1)
        val spansYear = covered != null && !covered.start.isAfter(yearAgo) && !covered.endInclusive.isBefore(today)
        val shortRead = covered != null && !spansYear
        val announced = ArrayList<DividendLine>()
        val announcedUnpriced = ArrayList<Pair<String, LocalDate>>()
        val rows = holdings.filterValues { it.first > 1e-9 }.toSortedMap().map { (symbol, held) ->
            val (shares, cost) = held
            val e = events[symbol] ?: if (spansYear) ShareEvents(emptyList(), emptyList()) else null
            if (e == null) return@map HoldingIncome(symbol, shares, cost, null, null, null, null, null, null)
            val future = e.payouts.filter { it.exDate.isAfter(today) }.sortedBy { it.exDate }
            future.forEach { p ->
                val (factor, bonus) = sharesBefore(p.exDate, e, today)
                announced += DividendLine(p, shares * (factor ?: 1.0), factor, bonus)
            }
            val futureUnpriced = e.unpriced.filter { it.isAfter(today) }.sorted()
            futureUnpriced.forEach { announcedUnpriced += symbol to it }
            val next = future.firstOrNull()
            val (nextFactor, nextBonus) = next?.let { sharesBefore(it.exDate, e, today) } ?: (null to false)
            val lastYear = e.payouts.filter { it.exDate.isAfter(yearAgo) && !it.exDate.isAfter(today) }
            val unpricedLastYear = e.unpriced.count { it.isAfter(yearAgo) && !it.isAfter(today) }
            val read = lastYear.sumOf { Dividends.perShareNow(it, e.factors, today) }
            // A short read that shows nothing paid says nothing about the year.
            val trailing = read.takeUnless { shortRead && it <= 0 }
            val floor = shortRead || unpricedLastYear > 0 || lastYear.any { it.partial }
            // What is already announced for the year ahead is a floor too, and can exceed the past's.
            val coming = announced.filter { it.payout.symbol == symbol && !it.payout.exDate.isAfter(today.plusYears(1)) }
                .sumOf { it.rupees }
            val past = trailing?.let { it * shares }
            val expected = if (floor && coming > (past ?: 0.0)) coming else past
            val perShare = expected?.let { it / shares }
            HoldingIncome(
                symbol = symbol,
                shares = shares,
                costPerShare = cost,
                next = next,
                nextUnpriced = futureUnpriced.firstOrNull()?.takeIf { next == null || it.isBefore(next.exDate) },
                trailingPerShare = trailing,
                expected12m = expected,
                yieldOnCost = perShare?.let { p -> cost?.takeIf { it > 0 }?.let { p / it } },
                yieldOnPrice = perShare?.let { p -> prices[symbol]?.takeIf { it > 0 }?.let { p / it } },
                unpricedLastYear = unpricedLastYear,
                floor = expected != null && floor,
                demergedLastYear = e.demergers.any { it.isAfter(yearAgo) && !it.isAfter(today) },
                nextFactor = nextFactor,
                nextAfterBonus = nextBonus,
            )
        }
        val known = rows.filter { it.expected12m != null }
        val costed = known.filter { (it.costPerShare ?: 0.0) > 0 }
        val costSum = costed.sumOf { it.costPerShare!! * it.shares }
        val fy = Portfolio.fyOf(today)
        return IncomeSummary(
            rows = rows,
            announced = announced.sortedWith(compareBy({ it.payout.exDate }, { it.payout.symbol })),
            announcedUnpriced = announcedUnpriced.sortedWith(compareBy({ it.second }, { it.first })),
            expected12m = known.takeIf { it.isNotEmpty() }?.sumOf { it.expected12m!! },
            receivedThisFy = received?.filter { Portfolio.fyOf(it.payout.exDate) == fy }?.sumOf { it.rupees },
            yieldOnCost = costed.takeIf { it.isNotEmpty() && costSum > 0 }?.let { c -> c.sumOf { it.expected12m!! } / costSum },
            yieldFloor = costed.any { it.floor },
            yieldLeftOut = rows.size - costed.size,
            notKnown = rows.filter { it.expected12m == null }.map { it.symbol },
            partial = rows.filter { it.floor }.map { it.symbol },
        )
    }

    /**
     * Typed and Zerodha holdings as (shares, cost a share) by symbol: rows of one symbol are summed,
     * and the cost is the share-weighted average of the rows that have one.
     */
    fun positions(holdings: List<Holding>): Map<String, Pair<Double, Double?>> = holdings
        .filter { (it.quantity ?: 0.0) > 0 }
        .groupBy { it.symbol }
        .mapValues { (_, rows) ->
            val costed = rows.filter { it.averagePrice != null }
            val cost = if (costed.isEmpty()) null else costed.sumOf { it.quantity!! * it.averagePrice!! } / costed.sumOf { it.quantity!! }
            rows.sumOf { it.quantity!! } to cost
        }

    /**
     * Shares one of today's becomes through splits and bonuses after [today] and before [exDate]
     * (one on the ex-date itself pays on the old shares), and whether a bonus is among them.
     * NSE states such a payout on the new shares. Null factor when none falls between.
     */
    private fun sharesBefore(exDate: LocalDate, e: ShareEvents, today: LocalDate): Pair<Double?, Boolean> {
        val between: (Pair<LocalDate, Double>) -> Boolean = { it.first.isAfter(today) && it.first.isBefore(exDate) }
        val f = e.factors.filter(between)
        if (f.isEmpty()) return null to false
        return f.fold(1.0) { a, x -> a * x.second } to e.bonuses.any(between)
    }

    /** Held companies' dividends with a stated amount and an ex-date from [from] to [to], soonest first. */
    fun upcoming(held: Set<String>, events: Map<String, ShareEvents>, from: LocalDate, to: LocalDate): List<Pair<String, Payout>> =
        held.flatMap { s -> events[s]?.payouts.orEmpty().filter { !it.exDate.isBefore(from) && !it.exDate.isAfter(to) }.map { s to it } }
            .sortedWith(compareBy({ it.second.exDate }, { it.first }))

    /** As [upcoming], for dividends whose amount is not stated: (symbol, ex-date). */
    fun upcomingUnpriced(held: Set<String>, events: Map<String, ShareEvents>, from: LocalDate, to: LocalDate): List<Pair<String, LocalDate>> =
        held.flatMap { s -> events[s]?.unpriced.orEmpty().filter { !it.isBefore(from) && !it.isAfter(to) }.map { s to it } }
            .sortedWith(compareBy({ it.second }, { it.first }))
}
