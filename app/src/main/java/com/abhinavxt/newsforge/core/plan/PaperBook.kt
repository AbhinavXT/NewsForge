package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/** A paper position: opened at the live price, closed by hand or when its stop or target trades. */
data class PaperTrade(
    val id: Long,
    val symbol: String,
    val long: Boolean,
    val quantity: Int,
    val entry: Double,
    val stop: Double?,
    val target: Double?,
    val openedAtMillis: Long,
    val setup: String = "",
    val exit: Double? = null,
    val closedAtMillis: Long? = null,
    val exitReason: String? = null,
) {
    val open: Boolean get() = exit == null
    fun pnlAt(price: Double): Double = (if (long) price - entry else entry - price) * quantity
    val realised: Double? get() = exit?.let { pnlAt(it) }
    val cost: Double get() = entry * quantity
    val rMultiple: Double?
        get() {
            val out = exit ?: return null
            val risk = stop?.let { abs(entry - it) }?.takeIf { it > 1e-9 } ?: return null
            return (if (long) out - entry else entry - out) / risk
        }
}

data class PaperStats(
    val startCash: Double,
    val cash: Double,
    val openValue: Double,
    val equity: Double,
    val realised: Double,
    val unrealised: Double,
    val closed: Int,
    val winRate: Double?,
    val averageR: Double?,
    val maxDrawdown: Double,
    /** Equity after each closed trade, oldest first, starting from [startCash]. */
    val curve: List<Double>,
) {
    val returnPercent: Double get() = (equity / startCash - 1) * 100
}

/**
 * The paper book: virtual cash, positions marked to the live price, and stops and targets
 * that close themselves.
 *
 * An exit is checked against the last price on the day a trade was opened, since the day's
 * high and low may have come before the entry; on later days against the day's range too,
 * so a stop touched while the app slept still counts. When both stop and target sit inside
 * one day's range, the stop is assumed first, and a stop the market opened beyond fills at
 * the open: a paper book that flatters itself teaches the
 * wrong lesson.
 */
object PaperBook {
    const val DEFAULT_CASH = 1_000_000.0

    fun stats(startCash: Double, trades: List<PaperTrade>, prices: Map<String, Double>): PaperStats {
        val closed = trades.filter { !it.open }.sortedBy { it.closedAtMillis }
        val realised = closed.sumOf { it.realised ?: 0.0 }
        val open = trades.filter { it.open }
        val openCost = open.sumOf { it.cost }
        val unrealised = open.sumOf { t -> prices[t.symbol]?.let { t.pnlAt(it) } ?: 0.0 }
        val cash = startCash + realised - openCost
        val curve = closed.runningFold(startCash) { eq, t -> eq + (t.realised ?: 0.0) }
        var peak = startCash
        var dd = 0.0
        for (v in curve) {
            peak = maxOf(peak, v)
            dd = maxOf(dd, (peak - v) / peak * 100)
        }
        val rs = closed.mapNotNull { it.rMultiple }
        return PaperStats(
            startCash = startCash,
            cash = cash,
            openValue = openCost + unrealised,
            equity = cash + openCost + unrealised,
            realised = realised,
            unrealised = unrealised,
            closed = closed.size,
            winRate = if (closed.isEmpty()) null else closed.count { (it.realised ?: 0.0) > 0 }.toDouble() / closed.size,
            averageR = rs.takeIf { it.isNotEmpty() }?.average(),
            maxDrawdown = dd,
            curve = curve,
        )
    }

    /** Open trades whose stop or target has traded; each with its exit price and reason. */
    fun exits(trades: List<PaperTrade>, quotes: Map<String, DeskPayload>, nowMillis: Long): List<PaperTrade> =
        trades.filter { it.open }.mapNotNull { t ->
            val q = quotes[t.symbol] ?: return@mapNotNull null
            val ltp = q.ltp?.takeIf { it > 0 } ?: return@mapNotNull null
            val stamp = q.timestampMillis ?: nowMillis
            if (stamp < t.openedAtMillis) return@mapNotNull null
            val sameDay = istDay(stamp) == istDay(t.openedAtMillis)
            val low = if (sameDay) ltp else minOf(ltp, q.dayLow ?: ltp)
            val high = if (sameDay) ltp else maxOf(ltp, q.dayHigh ?: ltp)
            val stopHit = t.stop?.let { if (t.long) low <= it else high >= it } == true
            val targetHit = t.target?.let { if (t.long) high >= it else low <= it } == true
            when {
                stopHit -> t.copy(exit = if (sameDay) ltp else stopFill(t, q), closedAtMillis = nowMillis, exitReason = "Stop")
                targetHit -> t.copy(exit = if (sameDay) ltp else t.target, closedAtMillis = nowMillis, exitReason = "Target")
                else -> null
            }
        }

    /** A stop's fill on a later day: the stop, or the open when the price gapped past it. */
    private fun stopFill(t: PaperTrade, q: DeskPayload): Double? {
        val stop = t.stop ?: return null
        val open = q.dayOpen?.takeIf { it > 0 } ?: return stop
        return if (t.long) minOf(stop, open) else maxOf(stop, open)
    }

    /** Shares that risk [riskRupees] between entry and stop, capped by [cash]. */
    fun sizeFor(entry: Double, stop: Double?, riskRupees: Double, cash: Double): Int {
        if (entry <= 0) return 0
        val byCash = (cash / entry).toInt()
        val perShare = stop?.let { abs(entry - it) }?.takeIf { it > 0 } ?: return byCash.coerceAtLeast(0)
        return minOf((riskRupees / perShare).toInt(), byCash).coerceAtLeast(0)
    }

    fun encode(startCash: Double, trades: List<PaperTrade>): String = buildString {
        append("cash=").append(startCash).append('\n')
        for (t in trades) {
            append(
                listOf(
                    t.id, t.symbol, if (t.long) "L" else "S", t.quantity, t.entry, t.stop ?: "", t.target ?: "", t.openedAtMillis,
                    t.setup.replace('|', '/').replace('\n', ' '), t.exit ?: "", t.closedAtMillis ?: "", t.exitReason.orEmpty(),
                ).joinToString("|"),
            ).append('\n')
        }
    }

    fun decode(raw: String?): Pair<Double, List<PaperTrade>> {
        var cash = DEFAULT_CASH
        val trades = ArrayList<PaperTrade>()
        for (line in raw.orEmpty().lineSequence()) {
            if (line.startsWith("cash=")) {
                cash = line.removePrefix("cash=").toDoubleOrNull() ?: cash
                continue
            }
            val p = line.split('|')
            if (p.size < 12) continue
            trades += PaperTrade(
                id = p[0].toLongOrNull() ?: continue,
                symbol = p[1].ifBlank { continue },
                long = p[2] == "L",
                quantity = p[3].toIntOrNull() ?: continue,
                entry = p[4].toDoubleOrNull() ?: continue,
                stop = p[5].toDoubleOrNull(),
                target = p[6].toDoubleOrNull(),
                openedAtMillis = p[7].toLongOrNull() ?: 0L,
                setup = p[8],
                exit = p[9].toDoubleOrNull(),
                closedAtMillis = p[10].toLongOrNull(),
                exitReason = p[11].ifBlank { null },
            )
        }
        return cash to trades
    }

    /** Big amounts the Indian way, short enough for a stat tile: ₹10.00 L, ₹1.25 Cr. */
    fun compact(v: Double): String {
        val a = abs(v)
        val sign = if (v < 0) "−" else ""
        return when {
            a >= 1e7 -> sign + String.format(Locale.US, "₹%.2f Cr", a / 1e7)
            a >= 1e5 -> sign + String.format(Locale.US, "₹%.2f L", a / 1e5)
            else -> rupees(v)
        }
    }

    fun rupees(v: Double): String = (if (v < 0) "−₹" else "₹") + String.format(Locale.US, "%,.0f", abs(v))

    private val IST: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")
    private fun istDay(millis: Long): Long = (millis + IST.getOffset(millis)) / 86_400_000L
}
