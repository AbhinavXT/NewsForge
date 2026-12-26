package com.abhinavxt.newsforge.core.market

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Shares taken home rather than sold the same day. */
data class DeliveryDay(val day: LocalDate, val shares: Double, val percent: Double, val close: Double, val previousClose: Double) {
    val changePercent: Double get() = if (previousClose > 0) (close / previousClose - 1) * 100 else 0.0
}

/** The newest day against the days before it. Judged on shares, since a quiet day can have a high per cent of very little. */
data class DeliverySpike(val symbol: String, val latest: DeliveryDay, val times: Double, val usualPercent: Double) {
    val read: String
        get() = when {
            times < DeliveryHistory.SPIKE -> "about usual"
            // More shares kept, but lost in a crowd of day traders.
            latest.percent < usualPercent / 2 -> "mostly day trading; do not read it as buying to hold"
            latest.changePercent > 0 -> "heavy buying to hold"
            latest.changePercent < 0 -> "heavy selling by holders, or a big buyer on a down day"
            else -> "unusually heavy"
        }
}

object DeliveryHistory {

    const val SESSIONS = 20
    const val SPIKE = 2.0
    private const val MIN_DAYS = 5

    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH)

    /** The session the file says it is of. Asked for a holiday, NSE sends the session before it under the holiday's name. */
    fun dateOf(csv: String): LocalDate? {
        val (header, first) = csv.lineSequence().take(2).toList().takeIf { it.size == 2 } ?: return null
        val at = header.split(',').indexOfFirst { it.trim() == "DATE1" }
        return first.split(',').getOrNull(at)?.trim()?.let { runCatching { LocalDate.parse(it, DATE) }.getOrNull() }
    }

    /** NSE's full daily price file, ordinary shares only; empty when it is of another day than [day]. */
    fun parse(csv: String, day: LocalDate): Map<String, DeliveryDay> {
        val lines = csv.lineSequence().iterator()
        if (!lines.hasNext()) return emptyMap()
        val header = lines.next().split(',').map { it.trim() }
        val at = listOf("SYMBOL", "SERIES", "DELIV_QTY", "DELIV_PER", "CLOSE_PRICE", "PREV_CLOSE").map(header::indexOf)
        if (at.any { it < 0 } || (dateOf(csv) ?: day) != day) return emptyMap()
        val out = HashMap<String, DeliveryDay>()
        for (line in lines) {
            val f = line.split(',').map { it.trim() }
            if (f.size < header.size || f[at[1]] !in SERIES) continue
            val n = at.drop(2).map { f[it].toDoubleOrNull() }
            if (n.any { it == null }) continue
            out[f[at[0]]] = DeliveryDay(day, n[0]!!, n[1]!!, n[2]!!, n[3]!!)
        }
        return out
    }

    /** @param days one stock's days, oldest first. */
    fun spike(symbol: String, days: List<DeliveryDay>): DeliverySpike? {
        val before = days.dropLast(1).takeLast(SESSIONS)
        val usual = before.map { it.shares }.average()
        if (before.size < MIN_DAYS || usual <= 0) return null
        return DeliverySpike(symbol, days.last(), days.last().shares / usual, before.map { it.percent }.average())
    }

    private val SERIES = setOf("EQ", "BE")
}
