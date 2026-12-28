package com.abhinavxt.newsforge.core.portfolio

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
    /** Holdings left out of [yieldOnCost]: no buy price, or income not known. */
    val yieldLeftOut: Int,
    /** Held symbols with no dividend data: shown as not known, never as ₹0. */
    val notKnown: List<String>,
    /** Held symbols whose last year has dividends of unstated amount, so their figure is a floor. */
    val partial: List<String>,
)

/** A portfolio's dividend income from what NSE's corporate actions say. Pure; the caller supplies the data. */
object DividendIncome {

    /**
     * [holdings] maps a symbol to (shares, cost a share or null). [events] are the known companies'
     * actions; [covered] the span of dates the store has read for the whole market, null when none.
     * A symbol absent from [events] is known to pay nothing only when [covered] spans the last year
     * up to [today]; otherwise it is not known.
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
            val trailing = e.payouts.filter { it.exDate.isAfter(yearAgo) && !it.exDate.isAfter(today) }
                .sumOf { Dividends.perShareNow(it, e.factors, today) }
            HoldingIncome(
                symbol = symbol,
                shares = shares,
                costPerShare = cost,
                next = next,
                nextUnpriced = futureUnpriced.firstOrNull()?.takeIf { next == null || it.isBefore(next.exDate) },
                trailingPerShare = trailing,
                expected12m = trailing * shares,
                yieldOnCost = cost?.takeIf { it > 0 }?.let { trailing / it },
                yieldOnPrice = prices[symbol]?.takeIf { it > 0 }?.let { trailing / it },
                unpricedLastYear = e.unpriced.count { it.isAfter(yearAgo) && !it.isAfter(today) },
                demergedLastYear = e.demergers.any { it.isAfter(yearAgo) && !it.isAfter(today) },
                nextFactor = nextFactor,
                nextAfterBonus = nextBonus,
            )
        }
        val known = rows.filter { it.trailingPerShare != null }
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
            yieldLeftOut = rows.size - costed.size,
            notKnown = rows.filter { it.trailingPerShare == null }.map { it.symbol },
            partial = rows.filter { it.unpricedLastYear > 0 }.map { it.symbol },
        )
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
