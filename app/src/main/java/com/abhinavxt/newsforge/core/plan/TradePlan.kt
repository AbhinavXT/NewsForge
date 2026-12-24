package com.abhinavxt.newsforge.core.plan

import kotlin.math.abs
import kotlin.math.floor

/** Where the stop goes, as the planner offers it. */
enum class StopBasis(val label: String) {
    VWAP("VWAP"),
    DAY_LOW("Day low"),
    PREVIOUS_LOW("Prev. low"),
    ORDER_BLOCK("Order block"),
    ATR("1.5 × ATR"),
    CUSTOM("Custom"),
}

data class PlanInputs(
    val entry: Double,
    val stop: Double,
    /** The most the reader is willing to lose on this trade, ₹. */
    val riskRupees: Double,
    /** Cap on capital for one trade, ₹; null for none. */
    val maxCapital: Double? = null,
    /** Fourteen-day average true range, for judging whether the stop is sane. */
    val atr: Double? = null,
)

data class TradePlan(
    val long: Boolean,
    val entry: Double,
    val stop: Double,
    val riskPerShare: Double,
    val quantity: Int,
    val capital: Double,
    /** The rupees actually at risk once quantity is rounded down. */
    val riskRupees: Double,
    /** 1R, 2R and 3R. */
    val targets: List<Double>,
    val warnings: List<String>,
) {
    /** The same levels with the reader's own number of shares. */
    fun withQuantity(shares: Int): TradePlan = copy(quantity = shares, capital = shares * entry, riskRupees = shares * riskPerShare)
}

/**
 * Position sizing from risk: how many shares, so that being wrong costs what you chose.
 *
 * The one calculation every short-term trader should do and most skip. Quantity is the
 * rupees at risk over the distance to the stop, rounded down — never up, or the loss on
 * a stopped trade is larger than the reader agreed to. Targets are multiples of that
 * distance. A long when the stop is below the entry, a short when above.
 */
object TradePlans {

    /** A stop tighter than this share of ATR is inside the noise. */
    const val MIN_ATR_SHARE = 0.25

    /** Wider than this many ATRs and the stop is a hope, not a level. */
    const val MAX_ATR_MULTIPLE = 2.0

    fun plan(inputs: PlanInputs): TradePlan? {
        val entry = inputs.entry
        val stop = inputs.stop
        if (entry <= 0.0 || stop <= 0.0 || inputs.riskRupees <= 0.0) return null
        val perShare = abs(entry - stop)
        if (perShare < 1e-9) return null
        val long = stop < entry

        var quantity = floor(inputs.riskRupees / perShare).toInt()
        val warnings = ArrayList<String>()
        inputs.maxCapital?.takeIf { it > 0 }?.let { cap ->
            val byCapital = floor(cap / entry).toInt()
            if (byCapital < quantity) {
                quantity = byCapital
                warnings += "Capped by your ₹${"%,.0f".format(java.util.Locale.US, cap)} per-trade limit."
            }
        }
        if (quantity < 1) warnings += "The stop is too far for this risk: not even one share fits."
        inputs.atr?.takeIf { it > 0 }?.let { atr ->
            when {
                perShare < MIN_ATR_SHARE * atr ->
                    warnings += "Stop is inside normal noise (under a quarter of a day's range)."
                perShare > MAX_ATR_MULTIPLE * atr ->
                    warnings += "Stop is over two days' average range away."
            }
        }
        val direction = if (long) 1.0 else -1.0
        return TradePlan(
            long = long,
            entry = entry,
            stop = stop,
            riskPerShare = perShare,
            quantity = quantity.coerceAtLeast(0),
            capital = quantity.coerceAtLeast(0) * entry,
            riskRupees = quantity.coerceAtLeast(0) * perShare,
            targets = (1..3).map { entry + direction * it * perShare },
            warnings = warnings,
        )
    }

    /** A long's stop from a basis, or null when the basis has no level to offer. */
    fun stopFor(
        basis: StopBasis,
        entry: Double,
        vwap: Double?,
        dayLow: Double?,
        previousLow: Double?,
        blockBottom: Double?,
        atr: Double?,
    ): Double? {
        val level = when (basis) {
            StopBasis.VWAP -> vwap
            StopBasis.DAY_LOW -> dayLow
            StopBasis.PREVIOUS_LOW -> previousLow
            StopBasis.ORDER_BLOCK -> blockBottom
            StopBasis.ATR -> atr?.let { entry - 1.5 * it }
            StopBasis.CUSTOM -> null
        }
        // A "stop" at or above the entry is not a stop for a long.
        return level?.takeIf { it > 0 && it < entry }
    }
}
