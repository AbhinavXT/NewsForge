package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.filings.InsiderTrade
import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.market.DeliveryHistory
import java.time.LocalDate
import java.util.Locale

/** Insider trades and delivery spikes on the reader's own stocks, as Desk notices. */
object Notables {

    /** Insider filings older than this are not news; well inside the log's keep window, so none is logged twice. */
    const val INSIDER_DAYS = 7L

    /** NSE is asked about one stock at a time, so a session's check stops here. */
    const val INSIDER_STOCKS = 30

    /** And one pass over the Portfolio's missing filings stops here. */
    const val HOLDING_READS = 10

    /** [days] is how far back this session must look so a stock waiting its turn misses nothing. */
    data class InsiderBatch(val symbols: List<String>, val nextCursor: Int, val days: Long, val notice: DeskNotice?)

    /**
     * Held stocks every session, then the followed ones in turn from [cursor]. Held stocks
     * only take turns too when they alone fill the session.
     */
    fun insiderBatch(held: Collection<String>, followed: Collection<String>, cursor: Int, max: Int = INSIDER_STOCKS): InsiderBatch {
        val first = held.map { it.uppercase() }.distinct().sorted()
        val others = followed.map { it.uppercase() }.distinct().sorted() - first.toSet()
        val total = first.size + others.size
        if (total <= max) return InsiderBatch(first + others, 0, INSIDER_DAYS, null)
        val always = if (first.size < max) first else emptyList()
        val queue = if (first.size < max) others else first + others
        val slots = max - always.size
        val start = cursor.mod(queue.size)
        val turn = List(minOf(slots, queue.size)) { queue[(start + it) % queue.size] }
        val sessions = (queue.size + slots - 1) / slots
        val notice = DeskNotice(
            key = "insider-turns#$total#$sessions",
            tag = DeskTag.INSIDER,
            title = "Insider checks take turns",
            body = "NSE is asked about $max stocks a session. All $total are covered over $sessions sessions" +
                if (always.isEmpty()) "." else ", held ones every time.",
        )
        // Twice the sessions in calendar days allows for weekends; capped inside the log's 30 days.
        val days = (sessions * 2L).coerceIn(INSIDER_DAYS, 28L)
        return InsiderBatch(always + turn, (start + slots) % queue.size, days, notice)
    }

    fun insiders(trades: List<InsiderTrade>, followed: Set<String>, sinceMillis: Long): List<DeskNotice> =
        trades.filter { it.symbol in followed && (it.filedAtMillis ?: 0L) >= sinceMillis }.map { t ->
            val side = when (t.buy) {
                true -> "buy"
                false -> "sell"
                null -> t.transaction.lowercase(Locale.US).ifBlank { "filing" }
            }
            DeskNotice(
                key = "insider#${t.symbol}#${t.person}#${t.tradeDate}#${t.shares}#${t.transaction}",
                tag = DeskTag.INSIDER,
                title = "${t.symbol} insider $side",
                symbols = listOf(t.symbol),
                body = listOfNotNull(
                    "${t.person} (${t.category})",
                    t.shares?.let { String.format(Locale.US, "%,d shares", it) },
                    t.valueRupees?.let { String.format(Locale.US, "₹%,.2f Cr", it / 1e7) },
                    t.tradeDate?.toString(),
                ).joinToString(" · "),
            )
        }.distinctBy { it.key }

    /**
     * Spikes on the session [on], by TickerForge's rule (`app/delivery.py`): delivered shares at
     * least twice their 20-session average, on a day the price rose.
     */
    fun delivery(history: Map<String, List<DeliveryDay>>, on: LocalDate): List<DeskNotice> =
        history.mapNotNull { (symbol, days) -> DeliveryHistory.spike(symbol, days) }
            .filter { it.latest.day == on && it.times >= DeliveryHistory.SPIKE && it.latest.changePercent > 0 }
            .sortedByDescending { it.times }
            .map {
                DeskNotice(
                    key = "delivery#${it.symbol}#$on",
                    tag = DeskTag.DELIVERY,
                    title = "${it.symbol} delivery spike",
                    symbols = listOf(it.symbol),
                    body = String.format(Locale.US, "Delivery %.1f× its average (%.0f%%), price %+.1f%%", it.times, it.latest.percent, it.latest.changePercent),
                )
            }
}
