package com.abhinavxt.newsforge.core.quote

import kotlin.math.abs

/**
 * One leg of an options position.
 *
 * @param lots signed: positive is bought, negative is written.
 * @param premium paid or received per unit, at entry.
 */
data class OptionLeg(
    val call: Boolean,
    val strike: Double,
    val premium: Double,
    val lots: Int,
) {
    val bought: Boolean get() = lots > 0

    /** Value per unit at expiry with the underlying at [price]. */
    fun intrinsic(price: Double): Double =
        if (call) maxOf(0.0, price - strike) else maxOf(0.0, strike - price)

    fun label(): String =
        "${if (bought) "Buy" else "Sell"} ${abs(lots)} × ${"%,.0f".format(java.util.Locale.US, strike)} ${if (call) "CE" else "PE"}"
}

/** A point on the expiry payoff line. */
data class PayoffPoint(val price: Double, val profit: Double)

/** What a position pays at expiry, in rupees. Null profit or loss means unlimited. */
data class PayoffSummary(
    /** Premium paid, negative when the position takes in more than it pays. */
    val netDebit: Double,
    val maxProfit: Double?,
    val maxLoss: Double?,
    val breakevens: List<Double>,
    /** Profit at expiry with the underlying where it is now. */
    val atSpot: Double?,
)

/**
 * Expiry payoff for a set of option legs.
 *
 * At expiry a position's profit is piecewise linear in the underlying, with corners only
 * at the strikes. So everything can be found exactly rather than by sampling: the extremes
 * are at zero, at a strike, or off to infinity on the right — where the slope past the
 * last strike says whether that end is unlimited.
 */
object OptionPayoff {

    fun profitAt(price: Double, legs: List<OptionLeg>, lotSize: Int): Double =
        legs.sumOf { leg -> leg.lots * lotSize * (leg.intrinsic(price) - leg.premium) }

    /** Rupees that change hands at entry: positive is paid out. */
    fun netDebit(legs: List<OptionLeg>, lotSize: Int): Double =
        legs.sumOf { it.lots * lotSize * it.premium }

    fun curve(legs: List<OptionLeg>, lotSize: Int, from: Double, to: Double, steps: Int = 120): List<PayoffPoint> {
        if (steps < 1 || to <= from) return emptyList()
        val corners = legs.map { it.strike }.filter { it > from && it < to }
        val xs = (0..steps).map { from + (to - from) * it / steps } + corners
        return xs.distinct().sorted().map { PayoffPoint(it, profitAt(it, legs, lotSize)) }
    }

    fun summary(legs: List<OptionLeg>, lotSize: Int, spot: Double?): PayoffSummary? {
        if (legs.isEmpty() || lotSize <= 0) return null
        val strikes = legs.map { it.strike }.distinct().sorted()
        val corners = listOf(0.0) + strikes
        val values = corners.map { profitAt(it, legs, lotSize) }
        // Slope past the last strike: calls bought add, calls written subtract.
        val rightSlope = legs.filter { it.call }.sumOf { it.lots * lotSize.toDouble() }
        val maxProfit = if (rightSlope > EPS) null else values.max()
        val maxLoss = if (rightSlope < -EPS) null else values.min()
        return PayoffSummary(
            netDebit = netDebit(legs, lotSize),
            maxProfit = maxProfit,
            maxLoss = maxLoss,
            breakevens = breakevens(corners, values, rightSlope),
            atSpot = spot?.let { profitAt(it, legs, lotSize) },
        )
    }

    /** Where the line crosses zero, interpolated between corners and extended past the last. */
    private fun breakevens(xs: List<Double>, ys: List<Double>, rightSlope: Double): List<Double> {
        val out = ArrayList<Double>()
        for (i in 0 until xs.size - 1) {
            val (x0, x1, y0, y1) = listOf(xs[i], xs[i + 1], ys[i], ys[i + 1])
            if (abs(y0) < EPS && i > 0) out += x0
            if (y0 * y1 < 0) out += x0 + (x1 - x0) * (-y0) / (y1 - y0)
        }
        val lastX = xs.last()
        val lastY = ys.last()
        if (abs(lastY) < EPS && xs.size > 1) out += lastX
        else if (abs(rightSlope) > EPS && lastY * rightSlope < 0) out += lastX - lastY / rightSlope
        return out.map { Math.round(it * 100) / 100.0 }.distinct()
    }

    private const val EPS = 1e-9
}
