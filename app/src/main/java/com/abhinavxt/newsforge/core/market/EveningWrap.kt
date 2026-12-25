package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.research.Holding
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

/** A stock's session: its close and its move, per cent. */
data class DayMove(val last: Double, val change: Double)

/** How the day went, against what the morning brief said to watch. */
data class EveningWrap(
    val day: LocalDate,
    val indexChange: Double?,
    /** The morning's focus stocks, the biggest move first. */
    val focus: List<Pair<String, Double>>,
    /** Holdings, the biggest move first. */
    val held: List<Pair<String, Double>>,
    /** Rupees made or lost today on holdings with a quantity. */
    val dayProfit: Double?,
    /** Holdings with a quantity that had no price, so are not in [dayProfit]. */
    val unpriced: List<String>,
    /** What the reader's own stocks have due by the next session. */
    val next: List<UpcomingEvent>,
) {
    val empty: Boolean get() = focus.isEmpty() && held.isEmpty() && next.isEmpty()

    fun lines(): List<String> = buildList {
        indexChange?.let { add("Nifty 500 %+.2f%%".format(Locale.US, it)) }
        dayProfit?.let { add("Your holdings: ${if (it >= 0) "up" else "down"} ₹%,.0f".format(Locale.US, abs(it))) }
        if (focus.isNotEmpty()) add("This morning's focus: " + moves(focus))
        if (held.isNotEmpty()) add("Biggest moves you hold: " + moves(held))
        next.take(2).forEach { add("Next: ${it.symbol} · ${it.title}") }
    }

    private fun moves(list: List<Pair<String, Double>>) = list.take(3).joinToString { (s, c) -> "$s %+.1f%%".format(Locale.US, c) }

    companion object {
        fun of(day: LocalDate, indexChange: Double?, morning: List<String>, holdings: List<Holding>, moves: Map<String, DayMove>, next: List<UpcomingEvent>): EveningWrap {
            fun ranked(symbols: List<String>) = symbols.distinct().mapNotNull { s -> moves[s]?.let { s to it.change } }.sortedByDescending { abs(it.second) }
            val sized = holdings.filter { (it.quantity ?: 0.0) > 0 }
            val (priced, unpriced) = sized.partition { it.symbol in moves }
            val profit = priced.takeIf { it.isNotEmpty() }?.sumOf { h ->
                val m = moves.getValue(h.symbol)
                h.quantity!! * (m.last - m.last / (1 + m.change / 100))
            }
            return EveningWrap(day, indexChange, ranked(morning), ranked(holdings.map { it.symbol }), profit, unpriced.map { it.symbol }, next)
        }

        // ---- The morning's picks, kept until the evening: `2026-12-24=INFY,TCS` a line. ----

        private const val KEEP_DAYS = 5

        /** The newest list for a day wins: the 08:30 brief replaces the one built the evening before. */
        fun keepFocus(raw: String?, day: LocalDate, symbols: List<String>): String {
            if (symbols.isEmpty()) return raw.orEmpty()
            val lines = raw.orEmpty().lines().filter { it.isNotBlank() && !it.startsWith("$day=") }
            return (lines + "$day=${symbols.joinToString(",")}").takeLast(KEEP_DAYS).joinToString("\n")
        }

        fun focusOf(raw: String?, day: LocalDate): List<String> =
            raw.orEmpty().lines().firstOrNull { it.startsWith("$day=") }?.substringAfter('=')?.split(',').orEmpty().filter { it.isNotBlank() }
    }
}
