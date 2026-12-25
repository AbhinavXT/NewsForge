package com.abhinavxt.newsforge.core.plan

/**
 * What a closed NSE equity trade costs at a discount broker, in rupees.
 *
 * Rates as published for 2026: Zerodha's charge list for brokerage, STT, stamp duty and the
 * depository fee, and NSE circular FA/73061 (from 1 March 2026) for the exchange's own.
 */
object PaperCosts {
    private const val EXCHANGE = 307.0 / 1e7
    private const val SEBI = 10.0 / 1e7
    private const val GST = 0.18
    private const val DEPOSITORY = 15.34

    fun of(t: PaperTrade): Double = parts(t).sumOf { it.second }

    /** Each charge on a closed trade by name; empty while it is open. */
    fun parts(t: PaperTrade): List<Pair<String, Double>> {
        val exit = t.exit?.takeIf { !t.pending } ?: return emptyList()
        // Nothing was sold: the money only came back.
        if (t.exitReason == PaperBook.TOO_FEW_SHARES) return emptyList()
        val buy = (if (t.long) t.entry else exit) * t.quantity
        val sell = (if (t.long) exit else t.entry) * t.quantity
        // In and out on one day is intraday whatever it was meant to be, and is taxed as such.
        val sameDay = t.intraday || t.closedAtMillis?.let { PaperBook.istDay(it) == PaperBook.istDay(t.openedAtMillis) } == true
        val brokerage = if (sameDay) minOf(20.0, buy * 0.0003) + minOf(20.0, sell * 0.0003) else 0.0
        val stt = if (sameDay) sell * 0.00025 else (buy + sell) * 0.001
        val stamp = buy * if (sameDay) 0.00003 else 0.00015
        val fees = (buy + sell) * (EXCHANGE + SEBI)
        return listOf(
            "Brokerage" to brokerage, "Securities transaction tax" to stt, "Stamp duty" to stamp, "Exchange and SEBI fees" to fees,
            "GST" to (brokerage + fees) * GST, "Depository fee" to if (sameDay) 0.0 else DEPOSITORY,
        )
    }

    /** What closing an open trade, or a waiting order once filled, at [price] on a later day would be charged. */
    fun toClose(t: PaperTrade, price: Double = t.entry): Double = of(t.copy(pending = false, exit = price, closedAtMillis = t.openedAtMillis + DAY_MS))

    /** One side of a delivery trade of [position] rupees, charges and slippage together, in basis points. */
    fun sideBps(position: Double): Double =
        (toClose(PaperTrade(0, "", true, 1, position, null, null, 0L)) / 2 / position + PaperBook.SLIPPAGE) * 10_000

    private const val DAY_MS = 86_400_000L
}
