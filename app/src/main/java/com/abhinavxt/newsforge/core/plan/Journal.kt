package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import java.util.Locale

/** One trade, from the plan it was entered on to how it ended. */
data class JournalEntry(
    val id: Long,
    val symbol: String,
    /** The scan, pipe or setup name that triggered it; free text. */
    val setup: String,
    val long: Boolean,
    val entry: Double,
    val stop: Double,
    val quantity: Int,
    val openedAtMillis: Long,
    val exit: Double? = null,
    val closedAtMillis: Long? = null,
    val note: String = "",
    val mistakes: Set<Mistake> = emptySet(),
    /** What the checklist warned about when the trade was logged. */
    val flags: Set<PreTrade> = emptySet(),
    /** Zerodha's product (CNC, MIS) for a trade it filled; empty for one logged by hand. */
    val product: String = "",
    /** What the broker charged so far, ₹; null when unknown. */
    val charges: Double? = null,
) {
    /** An imported trade has no stop until the reader gives it one; it is kept equal to the entry until then. */
    val hasStop: Boolean get() = riskPerShare >= 1e-9

    val open: Boolean get() = exit == null

    private val riskPerShare: Double get() = kotlin.math.abs(entry - stop)

    /** Profit per share in the trade's direction. */
    fun pointsAt(price: Double): Double = if (long) price - entry else entry - price

    /** Where [price] stands in R; null without a stop. */
    fun rAt(price: Double): Double? = if (hasStop) pointsAt(price) / riskPerShare else null

    /** The result in R: one R is what the stop would have cost. */
    val rMultiple: Double?
        get() {
            return rAt(exit ?: return null)
        }

    /** After the broker's charges, when they are known. */
    val profitRupees: Double? get() = exit?.let { pointsAt(it) * quantity - (charges ?: 0.0) }
}

/** How one setup has done across the closed trades logged with it. */
data class SetupStats(
    val setup: String,
    val trades: Int,
    val winRate: Double,
    val averageR: Double,
    val totalRupees: Double,
)

/**
 * A trade journal small enough to keep in preferences: one line per trade.
 *
 * Its point is the per-setup table. After a month it says which of the reader's scans
 * actually pay them, in R and in rupees, which no backtest on someone else's fills can.
 */
object Journal {

    const val MAX_ENTRIES = 500

    fun stats(entries: List<JournalEntry>): List<SetupStats> =
        entries.filter { !it.open && it.rMultiple != null }
            .groupBy { it.setup.ifBlank { "Untagged" } }
            .map { (setup, trades) ->
                val rs = trades.mapNotNull { it.rMultiple }
                SetupStats(
                    setup = setup,
                    trades = trades.size,
                    winRate = rs.count { it > 0 }.toDouble() / rs.size,
                    averageR = rs.average(),
                    totalRupees = trades.sumOf { it.profitRupees ?: 0.0 },
                )
            }
            .sortedByDescending { it.trades }

    fun encode(entries: List<JournalEntry>): String =
        entries.takeLast(MAX_ENTRIES).joinToString("\n") { e ->
            listOf(
                e.id, clean(e.symbol), clean(e.setup), if (e.long) "L" else "S", e.entry, e.stop, e.quantity,
                e.openedAtMillis, e.exit ?: "", e.closedAtMillis ?: "", clean(e.note), Mistake.encode(e.mistakes), PreTrade.encode(e.flags), clean(e.product), e.charges ?: "",
            ).joinToString("|")
        }

    fun decode(raw: String?): List<JournalEntry> = raw.orEmpty().lineSequence().mapNotNull { line ->
        val f = line.split('|')
        if (f.size < 11) return@mapNotNull null
        JournalEntry(
            id = f[0].toLongOrNull() ?: return@mapNotNull null,
            symbol = SymbolRenames.current(f[1].uppercase(Locale.US)),
            setup = f[2],
            long = f[3] != "S",
            entry = f[4].toDoubleOrNull() ?: return@mapNotNull null,
            stop = f[5].toDoubleOrNull() ?: return@mapNotNull null,
            quantity = f[6].toIntOrNull() ?: return@mapNotNull null,
            openedAtMillis = f[7].toLongOrNull() ?: 0L,
            exit = f[8].toDoubleOrNull(),
            closedAtMillis = f[9].toLongOrNull(),
            note = f[10],
            mistakes = Mistake.decode(f.getOrNull(11)),
            flags = PreTrade.decode(f.getOrNull(12)),
            product = f.getOrNull(13).orEmpty(),
            charges = f.getOrNull(14)?.toDoubleOrNull(),
        )
    }.toList()

    private fun clean(text: String): String = text.replace('|', '/').replace('\n', ' ').trim()
}
