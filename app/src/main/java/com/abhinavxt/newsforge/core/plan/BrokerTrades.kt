package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.kite.KiteFill

/** Turns the broker's fills into journal trades, so real results fill in by themselves. */
object BrokerTrades {

    /** @param skipped sells of shares bought before the journal knew of them: their cost is not in the fills. */
    data class Result(val entries: List<JournalEntry>, val opened: Int, val closed: Int, val skipped: Int)

    /**
     * Oldest first, each fill closes what is open the other way, then opens a trade with the rest.
     * A trade logged by hand the same day becomes the real one, keeping its stop and setup.
     *
     * @param charges what each order was charged, by order number.
     */
    fun apply(entries: List<JournalEntry>, fills: List<KiteFill>, charges: Map<String, Double>): Result {
        val list = entries.toMutableList()
        var opened = 0
        var closed = 0
        var skipped = 0
        fun newId(at: Long): Long { var id = at; while (list.any { it.id == id }) id++; return id }

        // One order often fills in several pieces; the journal wants one trade.
        val orders = fills.groupBy { it.orderId }.values.map { parts ->
            val shares = parts.sumOf { it.quantity }
            parts.minBy { it.atMillis }.copy(quantity = shares, price = parts.sumOf { it.quantity * it.price } / shares)
        }.sortedBy { it.atMillis }

        for (f in orders) {
            val perShare = charges[f.orderId]?.let { it / f.quantity }
            var left = f.quantity
            while (left > 0) {
                val e = list.filter { it.open && it.symbol == f.symbol && it.long != f.buy && fit(it, f) != null }
                    .minWithOrNull(compareBy({ fit(it, f) }, { it.openedAtMillis })) ?: break
                val take = minOf(left, e.quantity)
                val share = take.toDouble() / e.quantity
                val done = e.copy(quantity = take, exit = f.price, closedAtMillis = f.atMillis, charges = add(e.charges?.times(share), perShare?.times(take)))
                val at = list.indexOf(e)
                if (take == e.quantity) list[at] = done else {
                    list[at] = e.copy(quantity = e.quantity - take, charges = e.charges?.times(1 - share))
                    list += done.copy(id = newId(f.atMillis))
                }
                closed++
                left -= take
            }
            if (left == 0) continue
            // Shares can only be sold short within the day, so this sells something bought earlier.
            if (!f.buy && f.product !in DAY_PRODUCTS) { skipped++; continue }
            val cost = perShare?.times(left)
            val today = list.indexOfFirst {
                it.open && it.symbol == f.symbol && it.long == f.buy && PaperBook.istDay(it.openedAtMillis) == PaperBook.istDay(f.atMillis) && (it.product.isEmpty() || it.product == f.product)
            }
            if (today < 0) {
                list += JournalEntry(newId(f.atMillis), f.symbol, SETUP, f.buy, f.price, f.price, left, f.atMillis, product = f.product, charges = cost)
                opened++
            } else {
                val e = list[today]
                list[today] = if (e.product.isEmpty()) e.copy(entry = f.price, quantity = left, product = f.product, charges = cost) else {
                    val entry = (e.entry * e.quantity + f.price * left) / (e.quantity + left)
                    e.copy(entry = entry, stop = if (e.hasStop) e.stop else entry, quantity = e.quantity + left, charges = add(e.charges, cost))
                }
            }
        }
        return Result(list.sortedBy { it.openedAtMillis }, opened, closed, skipped)
    }

    /** How well a fill suits an open trade, best first: the same product, then one logged by hand, then one Zerodha has since converted. */
    private fun fit(e: JournalEntry, f: KiteFill): Int? = when {
        e.product == f.product -> 0
        e.product.isEmpty() -> 1
        // An intraday order never closes delivery shares; the reverse happens when intraday is turned into delivery.
        f.product !in DAY_PRODUCTS -> 2
        else -> null
    }

    /** Half a known cost is not the cost. */
    private fun add(a: Double?, b: Double?): Double? = if (a == null || b == null) null else a + b

    const val SETUP = "Zerodha"
    private val DAY_PRODUCTS = setOf("MIS", "CO", "BO")
}
