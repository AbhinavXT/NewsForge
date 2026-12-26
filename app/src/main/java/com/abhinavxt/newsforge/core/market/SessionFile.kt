package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate
import kotlin.math.abs

/** One stock's session as traded; a figure the file does not give is NaN. */
data class SessionRow(
    val symbol: String,
    val series: String,
    val open: Double,
    val high: Double,
    val low: Double,
    /** The official close, not the last trade. */
    val close: Double,
    val volume: Double,
    val delivered: Double,
    val deliveredPercent: Double,
    /** As NSE gives it: not adjusted for a bonus or split. */
    val previousClose: Double,
)

/** The ordinary shares of one day of NSE's full price file. */
class SessionFile(val day: LocalDate, val rows: List<SessionRow>) {

    fun delivery(): Map<String, DeliveryDay> = rows.filter { !it.delivered.isNaN() && !it.deliveredPercent.isNaN() }
        .associate { it.symbol to DeliveryDay(day, it.delivered, it.deliveredPercent, it.close, it.previousClose) }

    /** The trimmed form kept on the phone: the day, then a line a stock. */
    fun write(): String = buildString {
        appendLine(day)
        for (r in rows) {
            append(r.symbol).append(',').append(r.series)
            for (v in doubleArrayOf(r.open, r.high, r.low, r.close, r.volume, r.delivered, r.deliveredPercent, r.previousClose)) {
                append(',')
                if (v == Math.rint(v)) append(v.toLong()) else if (!v.isNaN()) append(v)
            }
            appendLine()
        }
    }

    /**
     * Whether this is the session right after [before]: the previous closes given here are then the closes
     * there. NSE's files agree on every stock over one session and on under 1 in 100 over more.
     * Null when too few stocks are in both to say.
     */
    fun follows(before: SessionFile): Boolean? {
        val closes = before.rows.associate { it.symbol to it.close }
        val both = rows.mapNotNull { r -> closes[r.symbol]?.let { abs(it - r.previousClose) < HALF_A_PAISA } }
        return if (both.size < ENOUGH) null else both.count { it } >= both.size * NEARLY_ALL
    }

    /**
     * Whether this file has so many fewer stocks than [other], of a session near it, that it must have
     * been cut short: from one session to the next NSE's count moves by under 1 in 100.
     */
    fun cutShort(other: SessionFile): Boolean = other.rows.size >= ENOUGH && rows.size < other.rows.size * NEARLY_ALL

    companion object {
        private const val HALF_A_PAISA = 0.005
        private const val ENOUGH = 100
        private const val NEARLY_ALL = 0.9

        /** When a session's bar opens, as in NSE's history. */
        fun openTime(day: LocalDate): Long = day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()

        /** A row's bar; null unless it has all of it. */
        fun bar(at: Long, r: SessionRow): Candle? =
            if (r.open > 0 && r.high > 0 && r.low > 0 && r.volume >= 0) Candle(at, r.open, r.high, r.low, r.close, r.volume) else null

        /** NSE's file asked for [day]; null when it is of another day or has no usable row. */
        fun parse(csv: String, day: LocalDate): SessionFile? {
            val lines = csv.lineSequence().iterator()
            if (!lines.hasNext()) return null
            val header = lines.next().split(',').map { it.trim() }
            val at = listOf("SYMBOL", "SERIES", "OPEN_PRICE", "HIGH_PRICE", "LOW_PRICE", "CLOSE_PRICE", "TTL_TRD_QNTY", "DELIV_QTY", "DELIV_PER", "PREV_CLOSE").map(header::indexOf)
            if (listOf(0, 1, 5, 9).any { at[it] < 0 } || (DeliveryHistory.dateOf(csv) ?: day) != day) return null
            val out = LinkedHashMap<String, SessionRow>()
            for (line in lines) {
                val f = line.split(',')
                if (f.size < header.size) continue
                row(at.map { if (it < 0) "" else f[it].trim() })?.let { add(out, it) }
            }
            return if (out.isEmpty()) null else SessionFile(day, out.values.toList())
        }

        /** What [write] wrote; null when it is not that. */
        fun read(text: String): SessionFile? {
            val lines = text.lineSequence().iterator()
            val day = runCatching { LocalDate.parse(lines.next()) }.getOrNull() ?: return null
            val out = LinkedHashMap<String, SessionRow>()
            for (line in lines) {
                val f = line.split(',')
                if (f.size == 10) row(f)?.let { add(out, it) }
            }
            return if (out.isEmpty()) null else SessionFile(day, out.values.toList())
        }

        /** One row a stock, the EQ one when it has both. */
        private fun add(out: MutableMap<String, SessionRow>, r: SessionRow) {
            if (r.series == "EQ" || r.symbol !in out) out[r.symbol] = r
        }

        /** Fields in the trimmed order; null for another series or without the closes. */
        private fun row(f: List<String>): SessionRow? {
            if (f[0].isEmpty() || f[1] != "EQ" && f[1] != "BE") return null
            fun n(i: Int) = f[i].toDoubleOrNull()?.takeIf { it.isFinite() } ?: Double.NaN
            val close = n(5)
            val previous = n(9)
            if (!(close > 0) || previous.isNaN()) return null
            return SessionRow(f[0], f[1], n(2), n(3), n(4), close, n(6), n(7), n(8), previous)
        }
    }
}
