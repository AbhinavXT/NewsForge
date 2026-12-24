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

    fun of(t: PaperTrade): Double {
        val exit = t.exit ?: return 0.0
        val buy = (if (t.long) t.entry else exit) * t.quantity
        val sell = (if (t.long) exit else t.entry) * t.quantity
        // In and out on one day is intraday whatever it was meant to be, and is taxed as such.
        val sameDay = t.intraday || t.closedAtMillis?.let { PaperBook.istDay(it) == PaperBook.istDay(t.openedAtMillis) } == true
        val brokerage = if (sameDay) minOf(20.0, buy * 0.0003) + minOf(20.0, sell * 0.0003) else 0.0
        val stt = if (sameDay) sell * 0.00025 else (buy + sell) * 0.001
        val stamp = buy * if (sameDay) 0.00003 else 0.00015
        val fees = (buy + sell) * (EXCHANGE + SEBI)
        return brokerage + stt + stamp + fees + (brokerage + fees) * GST + if (sameDay) 0.0 else DEPOSITORY
    }
}
